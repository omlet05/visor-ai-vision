package com.visorapps.aivision.astra

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log
import java.util.EnumMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin

enum class Earcon {
    CAPTURE,
    LIVE_START,
    LIVE_STOP,
    THINKING,
    TRANSLATE,
    ALERT,
    BARGE_IN,
}

/**
 * Low-latency, zero-asset earcon player inspired by Android XR sonification guidelines.
 *
 * Synthesizes soft harmonic 16-bit PCM cues (105–230 ms, ~0.22 master amplitude) with smooth
 * raised-cosine (Hann) attack/release envelopes so there are zero audio clicks or pops,
 * and plays them via pre-loaded [AudioTrack.MODE_STATIC] clips using
 * [AudioAttributes.USAGE_MEDIA] and [AudioAttributes.CONTENT_TYPE_SONIFICATION] so cues route
 * reliably to Bluetooth A2DP smart glasses.
 */
class EarconPlayer(
    initiallyEnabled: Boolean = true,
    masterAmplitude: Float = DEFAULT_AMPLITUDE,
) : AutoCloseable {

    private val lock = Any()
    private val enabledFlag = AtomicBoolean(initiallyEnabled)
    private val closed = AtomicBoolean(false)
    private val baseAmplitude: Double = masterAmplitude.coerceIn(MIN_AMPLITUDE, MAX_AMPLITUDE).toDouble()

    private val tracks = EnumMap<Earcon, AudioTrack>(Earcon::class.java)
    private var lastPlayedTrack: AudioTrack? = null

    var isEnabled: Boolean
        get() = enabledFlag.get()
        set(value) {
            enabledFlag.set(value)
        }

    /**
     * Optionally pre-synthesizes and pre-loads all earcon clips into static [AudioTrack] buffers
     * on a background thread so the very first [play] call has sub-millisecond latency.
     * Synthesizes PCM and builds each [AudioTrack] outside [lock] so [play] never stalls.
     */
    fun preloadAll() {
        if (closed.get()) return
        for (earcon in Earcon.entries) {
            if (closed.get()) return
            val alreadyInitialized = synchronized(lock) {
                if (closed.get()) return
                val existing = tracks[earcon]
                existing != null && existing.state == AudioTrack.STATE_INITIALIZED
            }
            if (alreadyInitialized) continue

            val built = createTrack(earcon) ?: continue
            var duplicateToRelease: AudioTrack? = null
            synchronized(lock) {
                val existing = tracks[earcon]
                if (closed.get() || (existing != null && existing.state == AudioTrack.STATE_INITIALIZED)) {
                    duplicateToRelease = built
                } else {
                    if (existing != null) {
                        duplicateToRelease = existing
                    }
                    tracks[earcon] = built
                }
            }
            duplicateToRelease?.let { runCatching { it.release() } }
        }
    }

    /**
     * Plays [earcon] with low latency. Safe to call from any thread; no-op when disabled,
     * closed, or if audio hardware initialization fails. Never throws.
     */
    fun play(earcon: Earcon) {
        if (!enabledFlag.get() || closed.get()) return

        for (attempt in 0..1) {
            if (!enabledFlag.get() || closed.get()) return

            val track = obtainOrCreateTrack(earcon) ?: return
            var evictedTrack: AudioTrack? = null

            val played = synchronized(lock) {
                if (!enabledFlag.get() || closed.get()) return
                if (tracks[earcon] !== track) {
                    // Another thread replaced or released this track; retry once.
                    false
                } else {
                    // Stop any different earcon still ringing so cues stay crisp and uncluttered.
                    val previous = lastPlayedTrack
                    if (previous != null && previous !== track) {
                        runCatching {
                            if (previous.playState == AudioTrack.PLAYSTATE_PLAYING) {
                                previous.stop()
                            }
                        }
                    }

                    val ok = runCatching {
                        if (track.playState != AudioTrack.PLAYSTATE_STOPPED) {
                            track.stop()
                        }
                        val reloadStatus = track.reloadStaticData()
                        if (reloadStatus == AudioTrack.ERROR_DEAD_OBJECT) {
                            false
                        } else {
                            val headStatus = if (reloadStatus != AudioTrack.SUCCESS) {
                                track.setPlaybackHeadPosition(0)
                            } else {
                                AudioTrack.SUCCESS
                            }
                            if (headStatus == AudioTrack.ERROR_DEAD_OBJECT ||
                                (reloadStatus != AudioTrack.SUCCESS && headStatus != AudioTrack.SUCCESS)
                            ) {
                                false
                            } else {
                                track.play()
                                lastPlayedTrack = track
                                true
                            }
                        }
                    }.getOrElse { e ->
                        Log.w(TAG, "Earcon playback skipped (${earcon.name}): ${e.javaClass.simpleName}")
                        false
                    }

                    if (!ok) {
                        tracks.remove(earcon)
                        if (lastPlayedTrack === track) lastPlayedTrack = null
                        evictedTrack = track
                    }
                    ok
                }
            }

            evictedTrack?.let { runCatching { it.release() } }
            if (played) return
        }
    }

    /**
     * Releases all cached native [AudioTrack] buffers without permanently closing this player,
     * allowing a subsequent service restart to re-synthesize tracks lazily on demand.
     */
    fun releaseTracks() {
        val toRelease = synchronized(lock) {
            val copy = tracks.values.toList()
            tracks.clear()
            lastPlayedTrack = null
            copy
        }
        for (track in toRelease) {
            runCatching {
                if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                    track.stop()
                }
                track.release()
            }
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        releaseTracks()
    }

    private fun obtainOrCreateTrack(earcon: Earcon): AudioTrack? {
        var staleToRelease: AudioTrack? = null
        val cached = synchronized(lock) {
            if (closed.get()) return null
            val existing = tracks[earcon]
            when {
                existing == null -> null
                existing.state == AudioTrack.STATE_INITIALIZED -> existing
                else -> {
                    tracks.remove(earcon)
                    if (lastPlayedTrack === existing) lastPlayedTrack = null
                    staleToRelease = existing
                    null
                }
            }
        }
        staleToRelease?.let { runCatching { it.release() } }
        if (cached != null) return cached

        // Synthesize PCM and construct static AudioTrack OUTSIDE lock to avoid blocking other calls.
        val created = createTrack(earcon) ?: return null
        var discardToRelease: AudioTrack? = null
        val winner = synchronized(lock) {
            if (closed.get()) {
                discardToRelease = created
                null
            } else {
                val raced = tracks[earcon]
                if (raced != null && raced.state == AudioTrack.STATE_INITIALIZED) {
                    discardToRelease = created
                    raced
                } else {
                    if (raced != null) discardToRelease = raced
                    tracks[earcon] = created
                    created
                }
            }
        }
        discardToRelease?.let { runCatching { it.release() } }
        return winner
    }

    private fun createTrack(earcon: Earcon): AudioTrack? = runCatching {
        val pcm = synthesize(earcon)
        val bufferBytes = pcm.size * Short.SIZE_BYTES
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(SAMPLE_RATE_HZ)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .build()

        val track = AudioTrack.Builder()
            .setAudioAttributes(attributes)
            .setAudioFormat(format)
            .setBufferSizeInBytes(bufferBytes)
            .setTransferMode(AudioTrack.MODE_STATIC)
            .build()

        if (track.state != AudioTrack.STATE_INITIALIZED) {
            track.release()
            return null
        }

        val written = track.write(pcm, 0, pcm.size)
        if (written <= 0) {
            track.release()
            return null
        }

        track
    }.getOrElse { e ->
        Log.w(TAG, "Earcon init unavailable (${earcon.name}): ${e.javaClass.simpleName}")
        null
    }

    private fun synthesize(earcon: Earcon): ShortArray = when (earcon) {
        // Crisp single soft chime (110 ms, G5) acknowledging photo capture.
        Earcon.CAPTURE -> renderSegments(
            totalDurationMs = 110,
            segments = listOf(
                ToneSegment(
                    startMs = 0,
                    durationMs = 110,
                    startFreqHz = 783.99,
                    endFreqHz = 783.99,
                    relativeGain = 1.0,
                    attackMs = 8.0,
                    releaseMs = 45.0,
                    decayRate = 14.0,
                    secondHarmonic = 0.12,
                ),
            ),
        )

        // Uplifting rising perfect-fifth two-note chime (210 ms, C5 -> G5).
        Earcon.LIVE_START -> renderSegments(
            totalDurationMs = 210,
            segments = listOf(
                ToneSegment(
                    startMs = 0,
                    durationMs = 105,
                    startFreqHz = 523.25,
                    endFreqHz = 523.25,
                    relativeGain = 0.90,
                    attackMs = 12.0,
                    releaseMs = 35.0,
                    decayRate = 6.0,
                    secondHarmonic = 0.14,
                ),
                ToneSegment(
                    startMs = 95,
                    durationMs = 115,
                    startFreqHz = 783.99,
                    endFreqHz = 783.99,
                    relativeGain = 1.0,
                    attackMs = 12.0,
                    releaseMs = 45.0,
                    decayRate = 7.0,
                    secondHarmonic = 0.14,
                ),
            ),
        )

        // Calm descending resolution (210 ms, G5 -> C5), acoustic inverse of LIVE_START.
        Earcon.LIVE_STOP -> renderSegments(
            totalDurationMs = 210,
            segments = listOf(
                ToneSegment(
                    startMs = 0,
                    durationMs = 105,
                    startFreqHz = 783.99,
                    endFreqHz = 783.99,
                    relativeGain = 0.92,
                    attackMs = 12.0,
                    releaseMs = 35.0,
                    decayRate = 6.5,
                    secondHarmonic = 0.12,
                ),
                ToneSegment(
                    startMs = 95,
                    durationMs = 115,
                    startFreqHz = 523.25,
                    endFreqHz = 523.25,
                    relativeGain = 0.88,
                    attackMs = 12.0,
                    releaseMs = 50.0,
                    decayRate = 7.5,
                    secondHarmonic = 0.10,
                ),
            ),
        )

        // Subtle warm low-mid soft pulse (180 ms, D4 + soft A4 fifth) while AI is processing.
        Earcon.THINKING -> renderSegments(
            totalDurationMs = 180,
            segments = listOf(
                ToneSegment(
                    startMs = 0,
                    durationMs = 180,
                    startFreqHz = 293.66,
                    endFreqHz = 293.66,
                    relativeGain = 0.72,
                    attackMs = 35.0,
                    releaseMs = 65.0,
                    decayRate = 3.0,
                    secondHarmonic = 0.08,
                ),
                ToneSegment(
                    startMs = 0,
                    durationMs = 180,
                    startFreqHz = 440.0,
                    endFreqHz = 440.0,
                    relativeGain = 0.30,
                    attackMs = 40.0,
                    releaseMs = 70.0,
                    decayRate = 4.0,
                    secondHarmonic = 0.0,
                ),
            ),
        )

        // Bright major-third sparkle (200 ms, E5 -> G#5) signaling translation output.
        Earcon.TRANSLATE -> renderSegments(
            totalDurationMs = 200,
            segments = listOf(
                ToneSegment(
                    startMs = 0,
                    durationMs = 95,
                    startFreqHz = 659.25,
                    endFreqHz = 659.25,
                    relativeGain = 0.88,
                    attackMs = 10.0,
                    releaseMs = 30.0,
                    decayRate = 8.0,
                    secondHarmonic = 0.14,
                ),
                ToneSegment(
                    startMs = 88,
                    durationMs = 112,
                    startFreqHz = 830.61,
                    endFreqHz = 830.61,
                    relativeGain = 0.96,
                    attackMs = 10.0,
                    releaseMs = 45.0,
                    decayRate = 8.0,
                    secondHarmonic = 0.12,
                ),
            ),
        )

        // Clear, non-startling double caution pulse (230 ms, A5 x2).
        Earcon.ALERT -> renderSegments(
            totalDurationMs = 230,
            segments = listOf(
                ToneSegment(
                    startMs = 0,
                    durationMs = 85,
                    startFreqHz = 880.0,
                    endFreqHz = 880.0,
                    relativeGain = 1.12,
                    attackMs = 10.0,
                    releaseMs = 24.0,
                    decayRate = 4.0,
                    secondHarmonic = 0.10,
                ),
                ToneSegment(
                    startMs = 130,
                    durationMs = 100,
                    startFreqHz = 880.0,
                    endFreqHz = 880.0,
                    relativeGain = 1.12,
                    attackMs = 10.0,
                    releaseMs = 34.0,
                    decayRate = 4.5,
                    secondHarmonic = 0.10,
                ),
            ),
        )

        // Crisp downward soft glide (105 ms, F5 -> D5) acknowledging user barge-in.
        Earcon.BARGE_IN -> renderSegments(
            totalDurationMs = 105,
            segments = listOf(
                ToneSegment(
                    startMs = 0,
                    durationMs = 105,
                    startFreqHz = 698.46,
                    endFreqHz = 587.33,
                    relativeGain = 0.92,
                    attackMs = 10.0,
                    releaseMs = 42.0,
                    decayRate = 10.0,
                    secondHarmonic = 0.10,
                ),
            ),
        )
    }

    private fun renderSegments(
        totalDurationMs: Int,
        segments: List<ToneSegment>,
    ): ShortArray {
        val totalSamples = ((totalDurationMs * SAMPLE_RATE_HZ) / 1_000).coerceAtLeast(1)
        val mix = DoubleArray(totalSamples)

        for (seg in segments) {
            val startSample = ((seg.startMs * SAMPLE_RATE_HZ) / 1_000).coerceIn(0, totalSamples - 1)
            val segSamples = ((seg.durationMs * SAMPLE_RATE_HZ) / 1_000).coerceAtLeast(1)
            val endSample = (startSample + segSamples).coerceAtMost(totalSamples)
            val actualCount = endSample - startSample
            if (actualCount <= 1) continue

            val attackSamples = ((seg.attackMs * SAMPLE_RATE_HZ) / 1_000.0).coerceAtLeast(1.0)
            val releaseSamples = ((seg.releaseMs * SAMPLE_RATE_HZ) / 1_000.0).coerceAtLeast(1.0)
            val invActualMinusOne = 1.0 / (actualCount - 1).toDouble()
            val fundamentalWeight = 1.0 - seg.secondHarmonic - THIRD_HARMONIC_WEIGHT

            var phase = 0.0
            for (i in 0 until actualCount) {
                val progress = i * invActualMinusOne
                val freq = seg.startFreqHz + (seg.endFreqHz - seg.startFreqHz) * progress
                phase += TWO_PI * freq / SAMPLE_RATE_HZ

                // Smooth raised-cosine (Hann half-window) fade-in & fade-out + gentle natural decay.
                val fadeIn = if (i < attackSamples) {
                    0.5 * (1.0 - cos(PI * i / attackSamples))
                } else {
                    1.0
                }
                val fromEnd = (actualCount - 1 - i).toDouble()
                val fadeOut = if (fromEnd < releaseSamples) {
                    0.5 * (1.0 - cos(PI * fromEnd / releaseSamples))
                } else {
                    1.0
                }
                val tSec = i.toDouble() / SAMPLE_RATE_HZ
                val decay = exp(-seg.decayRate * tSec)
                val envelope = fadeIn * fadeOut * decay

                val wave = fundamentalWeight * sin(phase) +
                    seg.secondHarmonic * sin(2.0 * phase) +
                    THIRD_HARMONIC_WEIGHT * sin(3.0 * phase)

                mix[startSample + i] += wave * envelope * seg.relativeGain * baseAmplitude
            }
        }

        val pcm = ShortArray(totalSamples)
        for (i in 0 until totalSamples) {
            val clamped = mix[i].coerceIn(-0.98, 0.98)
            pcm[i] = (clamped * Short.MAX_VALUE)
                .roundToInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                .toShort()
        }
        return pcm
    }

    private data class ToneSegment(
        val startMs: Int,
        val durationMs: Int,
        val startFreqHz: Double,
        val endFreqHz: Double,
        val relativeGain: Double,
        val attackMs: Double,
        val releaseMs: Double,
        val decayRate: Double,
        val secondHarmonic: Double,
    )

    companion object {
        private const val TAG = "EarconPlayer"
        private const val SAMPLE_RATE_HZ: Int = 44_100
        private const val TWO_PI: Double = 2.0 * PI
        private const val THIRD_HARMONIC_WEIGHT: Double = 0.03

        const val DEFAULT_AMPLITUDE: Float = 0.22f
        private const val MIN_AMPLITUDE: Float = 0.02f
        private const val MAX_AMPLITUDE: Float = 0.50f
    }
}
