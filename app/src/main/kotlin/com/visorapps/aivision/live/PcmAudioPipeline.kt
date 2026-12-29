package com.visorapps.aivision.live

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.util.Log
import com.visorapps.aivision.R
import com.visorapps.aivision.domain.LiveAudioChannel
import com.visorapps.aivision.speech.CommunicationAudioRouter
import com.visorapps.aivision.speech.SpeechOut
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.Condition
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Thread-safe stereo/multi-channel downmixer and stateful rational linear-interpolation resampler
 * converting [com.macedonga.visor.kit.LiveAudioDecoder] PCM output (`samples`, `sampleRate`, `channels`)
 * to 16 kHz mono 16-bit little-endian PCM bytes for Gemini Live (`audio/pcm;rate=16000`).
 *
 * Maintains fractional phase and boundary sample state across chunks so continuous streams
 * (48 kHz stereo, 48 kHz mono, 24 kHz, 16 kHz, etc.) resample without clicks or timing drift.
 */
class PcmResampler(
    private val targetSampleRate: Int = TARGET_SAMPLE_RATE,
) {
    init {
        require(targetSampleRate > 0) { "targetSampleRate must be positive" }
    }

    private val lock = Any()

    private var currentSourceRate: Int = 0
    private var stepFrom: Long = 0L
    private var stepTo: Long = 0L
    private var hasPrev: Boolean = false
    private var prevSample: Short = 0
    private var phaseNum: Long = 0L
    private var hasRawHistory: Boolean = false
    private var prevRaw2: Short = 0
    private var prevRaw1: Short = 0

    /**
     * Downmixes interleaved [samples] ([channels] channels at [sampleRate] Hz) to mono,
     * resamples to [targetSampleRate] Hz, and encodes as 16-bit little-endian PCM bytes.
     */
    fun resampleToPcm16kBytes(
        samples: ShortArray,
        sampleRate: Int,
        channels: Int,
    ): ByteArray {
        val monoResampled = resampleToMonoShorts(samples, sampleRate, channels)
        if (monoResampled.isEmpty()) return ByteArray(0)
        return shortsToLe16Bytes(monoResampled)
    }

    /**
     * Downmixes interleaved [samples] to mono and resamples to [targetSampleRate] Hz.
     */
    fun resampleToMonoShorts(
        samples: ShortArray,
        sampleRate: Int,
        channels: Int,
    ): ShortArray {
        if (samples.isEmpty() || sampleRate <= 0 || channels <= 0) return ShortArray(0)
        val mono = downmixToMono(samples, channels)
        if (mono.isEmpty()) return ShortArray(0)

        return synchronized(lock) {
            if (sampleRate != currentSourceRate) {
                currentSourceRate = sampleRate
                val divisor = gcd(sampleRate, targetSampleRate)
                stepFrom = (sampleRate / divisor).toLong()
                stepTo = (targetSampleRate / divisor).toLong()
                hasPrev = false
                prevSample = 0
                phaseNum = 0L
                hasRawHistory = false
                prevRaw2 = 0
                prevRaw1 = 0
            }

            if (sampleRate == targetSampleRate) {
                return@synchronized mono
            }

            val source = if (sampleRate > targetSampleRate) {
                applyAntiAliasingFilterLocked(mono)
            } else {
                mono
            }

            if (!hasPrev) {
                prevSample = source[0]
                hasPrev = true
                phaseNum = 0L
            }

            val limit = (source.size - 1).toLong() * stepTo
            val count = if (phaseNum < limit) {
                ((limit - phaseNum + stepFrom - 1L) / stepFrom).toInt()
            } else {
                0
            }
            val out = ShortArray(count)
            var outIndex = 0
            while (phaseNum < limit) {
                val j = Math.floorDiv(phaseNum, stepTo).toInt()
                val rem = Math.floorMod(phaseNum, stepTo)
                val a = if (j < 0) prevSample.toLong() else source[j].toLong()
                val b = source[j + 1].toLong()
                val interpolated = a + (b - a) * rem / stepTo
                out[outIndex++] = interpolated
                    .coerceIn(Short.MIN_VALUE.toLong(), Short.MAX_VALUE.toLong())
                    .toInt()
                    .toShort()
                phaseNum += stepFrom
            }
            prevSample = source[source.size - 1]
            phaseNum -= source.size.toLong() * stepTo
            out
        }
    }

    /**
     * Resets interpolation state (e.g., on session reconnect or teardown).
     */
    fun reset() {
        synchronized(lock) {
            currentSourceRate = 0
            stepFrom = 0L
            stepTo = 0L
            hasPrev = false
            prevSample = 0
            phaseNum = 0L
            hasRawHistory = false
            prevRaw2 = 0
            prevRaw1 = 0
        }
    }

    /**
     * Lightweight symmetric 5-tap binomial low-pass anti-aliasing filter (`[1, 4, 6, 4, 1] / 16`)
     * applied before decimation so high-frequency noise does not alias into 16 kHz speech.
     * Preserves DC and linear ramps exactly while deeply attenuating near-Nyquist energy.
     */
    private fun applyAntiAliasingFilterLocked(mono: ShortArray): ShortArray {
        val n = mono.size
        val filtered = ShortArray(n)
        val first = mono[0].toInt()
        val last = mono[n - 1].toInt()
        val h2 = if (hasRawHistory) prevRaw2.toInt() else first
        val h1 = if (hasRawHistory) prevRaw1.toInt() else first

        for (i in 0 until n) {
            val sM2 = when {
                i >= 2 -> mono[i - 2].toInt()
                i == 1 -> h1
                else -> h2
            }
            val sM1 = if (i >= 1) mono[i - 1].toInt() else h1
            val s0 = mono[i].toInt()
            val sP1 = if (i + 1 < n) mono[i + 1].toInt() else last
            val sP2 = if (i + 2 < n) mono[i + 2].toInt() else last

            val acc = sM2 + (sM1 shl 2) + (s0 * 6) + (sP1 shl 2) + sP2
            val rounded = if (acc >= 0) (acc + 8) / 16 else (acc - 8) / 16
            filtered[i] = rounded
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                .toShort()
        }

        if (n >= 2) {
            prevRaw2 = mono[n - 2]
            prevRaw1 = mono[n - 1]
        } else {
            prevRaw2 = if (hasRawHistory) prevRaw1 else mono[0]
            prevRaw1 = mono[0]
        }
        hasRawHistory = true
        return filtered
    }

    private fun downmixToMono(samples: ShortArray, channels: Int): ShortArray = when (channels) {
        1 -> samples
        2 -> {
            val frames = samples.size / 2
            if (frames == 0) {
                ShortArray(0)
            } else {
                ShortArray(frames) { i ->
                    val left = samples[2 * i].toInt()
                    val right = samples[2 * i + 1].toInt()
                    ((left + right) / 2).toShort()
                }
            }
        }
        else -> {
            val frames = samples.size / channels
            if (frames == 0) {
                ShortArray(0)
            } else {
                ShortArray(frames) { frame ->
                    var sum = 0
                    val base = frame * channels
                    for (ch in 0 until channels) {
                        sum += samples[base + ch].toInt()
                    }
                    (sum / channels)
                        .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                        .toShort()
                }
            }
        }
    }

    companion object {
        const val TARGET_SAMPLE_RATE: Int = 16_000

        /**
         * Encodes 16-bit PCM [samples] into little-endian byte order.
         */
        fun shortsToLe16Bytes(samples: ShortArray): ByteArray {
            val out = ByteArray(samples.size * 2)
            for (i in samples.indices) {
                val value = samples[i].toInt()
                out[2 * i] = (value and 0xFF).toByte()
                out[2 * i + 1] = ((value ushr 8) and 0xFF).toByte()
            }
            return out
        }

        private fun gcd(a: Int, b: Int): Int {
            var x = a
            var y = b
            while (y != 0) {
                val t = x % y
                x = y
                y = t
            }
            return if (x > 0) x else 1
        }
    }
}

/**
 * Low-latency streaming 24 kHz 16-bit mono PCM audio playout backed by a dedicated writer thread
 * and Android [AudioTrack] (`USAGE_MEDIA`, `CONTENT_TYPE_SPEECH`, `MODE_STREAM`).
 *
 * Designed for instant barge-in: [interrupt] atomically bumps a generation counter, clears queued
 * PCM chunks, and pauses + flushes the underlying [AudioTrack] without waiting for a blocking write,
 * silencing playback in under 15 ms.
 */
class LiveAudioPlayout(
    private val context: Context? = null,
    private val liveAudioChannel: LiveAudioChannel = LiveAudioChannel.BLUETOOTH_HFP_CALL,
    private val commRouter: CommunicationAudioRouter? = null,
    private val onActiveRouteChanged: ((String) -> Unit)? = null,
    onPlaybackStateChanged: ((Boolean) -> Unit)? = null,
) : AutoCloseable {

    private data class QueuedChunk(
        val generation: Int,
        val pcmBytes: ByteArray,
    )

    // Lock hierarchy: trackControlLock is ALWAYS acquired before queueLock when both are needed.
    private val trackControlLock = Any()
    private val queueLock = ReentrantLock()
    private val queueNotEmpty: Condition = queueLock.newCondition()

    private val audioManager: AudioManager? =
        context?.applicationContext?.getSystemService(AudioManager::class.java)
    private var activeFocusRequest: AudioFocusRequest? = null
    private var activeCommLease: CommunicationAudioRouter.RouteLease? = null
    private var effectiveAudioUsage: Int = AudioAttributes.USAGE_MEDIA
    private var loggedRoutedDevice: Boolean = false

    private val queue = ArrayDeque<QueuedChunk>()
    private var queuedBytes: Int = 0

    private val generation = AtomicInteger(0)
    private val closed = AtomicBoolean(false)
    private val speaking = AtomicBoolean(false)
    private val writerStarted = AtomicBoolean(false)

    @Volatile
    private var audioTrack: AudioTrack? = null
    private var lastPlayedGeneration: Int = Int.MIN_VALUE

    @Volatile
    private var writerThread: Thread? = null

    @Volatile
    private var playbackStateListener: ((Boolean) -> Unit)? = onPlaybackStateChanged

    /** True while PCM audio is actively playing or draining to the audio hardware. */
    val isSpeaking: Boolean
        get() = speaking.get()

    /** Registers or clears a listener notified whenever [isSpeaking] changes. */
    fun setPlaybackStateListener(listener: ((Boolean) -> Unit)?) {
        playbackStateListener = listener
    }

    /**
     * Enqueues 24 kHz 16-bit mono little-endian PCM bytes and immediately ensures playback starts.
     * Drops oldest buffered chunks if the queue exceeds [MAX_QUEUED_BYTES] to guarantee bounded memory.
     */
    fun enqueue(pcm24kBytes: ByteArray) {
        if (closed.get() || liveAudioChannel == LiveAudioChannel.GLASSES_VDK_TTS || pcm24kBytes.size < 2) return
        val evenLength = pcm24kBytes.size and 1.inv()
        if (evenLength == 0) return
        val payload = if (evenLength == pcm24kBytes.size) {
            pcm24kBytes
        } else {
            pcm24kBytes.copyOf(evenLength)
        }

        ensureWriterStarted()

        queueLock.withLock {
            if (closed.get()) return
            val currentGen = generation.get()
            while (queuedBytes + payload.size > MAX_QUEUED_BYTES && queue.isNotEmpty()) {
                queuedBytes -= queue.removeFirst().pcmBytes.size
            }
            queue.addLast(QueuedChunk(currentGen, payload))
            queuedBytes += payload.size
            queueNotEmpty.signalAll()
        }
    }

    /**
     * Instant barge-in: bumps the generation counter, discards all queued PCM, and pauses + flushes
     * the [AudioTrack] immediately so ongoing speech cuts off in under 15 ms.
     */
    fun interrupt() {
        synchronized(trackControlLock) {
            generation.incrementAndGet()
            queueLock.withLock {
                queue.clear()
                queuedBytes = 0
                queueNotEmpty.signalAll()
            }
            audioTrack?.let { track ->
                runCatching {
                    if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                        track.pause()
                    }
                    track.flush()
                }
            }
            updateSpeaking(false)
        }
    }

    /**
     * Idempotently stops playback, flushes buffers, terminates the writer thread, and releases the [AudioTrack].
     */
    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        playbackStateListener = null

        synchronized(trackControlLock) {
            generation.incrementAndGet()
            queueLock.withLock {
                queue.clear()
                queuedBytes = 0
                queueNotEmpty.signalAll()
            }
            audioTrack?.let { track ->
                runCatching {
                    if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                        track.pause()
                    }
                    track.flush()
                    track.stop()
                }
            }
            abandonAudioFocusLocked()
            releaseCommLeaseLocked()
            updateSpeaking(false)
        }

        val thread = writerThread
        if (thread != null && thread !== Thread.currentThread()) {
            thread.interrupt()
            runCatching { thread.join(CLOSE_JOIN_TIMEOUT_MS) }
        }
        if (thread == null || !thread.isAlive) {
            releaseTrackSafely()
        }
    }

    private fun ensureWriterStarted() {
        if (closed.get()) return
        if (writerStarted.compareAndSet(false, true)) {
            val thread = Thread(::writerLoop, "GeminiLivePlayout").apply {
                isDaemon = true
                priority = Thread.NORM_PRIORITY + 1
            }
            writerThread = thread
            thread.start()
        }
    }

    private fun writerLoop() {
        try {
            while (!closed.get()) {
                val chunk = takeNextChunk()
                if (chunk == null) {
                    pauseIdleTrackIfQueueEmpty()
                    continue
                }
                if (closed.get() || chunk.generation != generation.get()) {
                    continue
                }
                writeChunk(chunk)
            }
        } catch (_: InterruptedException) {
            // Expected during close().
        } catch (t: Throwable) {
            Log.w(TAG, "Audio playout loop stopped: ${t.message}")
        } finally {
            updateSpeaking(false)
            releaseTrackSafely()
        }
    }

    private fun pauseIdleTrackIfQueueEmpty() {
        synchronized(trackControlLock) {
            val isEmpty = queueLock.withLock { queue.isEmpty() }
            if (!isEmpty && !closed.get()) return
            // Pause gently WITHOUT flush() on normal idle drain so end-of-turn PCM in the
            // hardware buffer finishes cleanly instead of clipping the tail of Gemini's reply.
            audioTrack?.let { track ->
                runCatching {
                    if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                        track.pause()
                    }
                }
            }
            abandonAudioFocusLocked()
            updateSpeaking(false)
        }
    }

    private fun takeNextChunk(): QueuedChunk? {
        queueLock.withLock {
            while (queue.isEmpty() && !closed.get()) {
                if (speaking.get()) {
                    val remainingNanos = queueNotEmpty.awaitNanos(IDLE_DRAIN_GRACE_MS * 1_000_000L)
                    if (queue.isEmpty() && remainingNanos <= 0L) {
                        return null
                    }
                } else {
                    queueNotEmpty.await()
                }
            }
            if (closed.get() || queue.isEmpty()) return null
            val next = queue.removeFirst()
            queuedBytes -= next.pcmBytes.size
            return next
        }
    }

    private fun writeChunk(chunk: QueuedChunk) {
        val track = ensureTrackPlaying(chunk.generation) ?: return

        val data = chunk.pcmBytes
        var offset = 0
        while (offset < data.size && !closed.get() && chunk.generation == generation.get()) {
            val sliceLength = minOf(WRITE_SLICE_BYTES, data.size - offset) and 1.inv()
            if (sliceLength <= 0) break
            val written = try {
                track.write(data, offset, sliceLength, AudioTrack.WRITE_BLOCKING)
            } catch (_: IllegalStateException) {
                releaseTrackSafely()
                break
            }
            if (written < 0) {
                releaseTrackSafely()
                break
            }
            if (written == 0) {
                break
            }
            offset += written
        }
    }

    private fun ensureTrackPlaying(expectedGeneration: Int): AudioTrack? {
        var announcedRoute: String? = null
        val track = synchronized(trackControlLock) {
            if (closed.get() || expectedGeneration != generation.get()) return null
            if (liveAudioChannel == LiveAudioChannel.GLASSES_VDK_TTS) return null

            val existingOrNew = audioTrack ?: run {
                val (usage, preferredDevice, routeLabel) = resolveTrackRoutingLocked()
                effectiveAudioUsage = usage
                createAudioTrack(usage, preferredDevice)?.also { created ->
                    audioTrack = created
                    lastPlayedGeneration = Int.MIN_VALUE
                    loggedRoutedDevice = false
                    announcedRoute = routeLabel
                }
            } ?: return null

            val generationChanged = lastPlayedGeneration != expectedGeneration
            if (existingOrNew.playState != AudioTrack.PLAYSTATE_PLAYING || generationChanged) {
                try {
                    requestAudioFocusLocked(effectiveAudioUsage)
                    if (generationChanged) {
                        if (existingOrNew.playState == AudioTrack.PLAYSTATE_PLAYING) {
                            existingOrNew.pause()
                        }
                        existingOrNew.flush()
                    }
                    existingOrNew.play()
                    lastPlayedGeneration = expectedGeneration
                    if (!loggedRoutedDevice && context != null) {
                        val routed = runCatching { existingOrNew.routedDevice }.getOrNull()
                        val desc = routed?.let { "${it.productName} (type=${it.type})" } ?: "default"
                        Log.i(TAG, "AudioTrack playing (channel=$liveAudioChannel, usage=$effectiveAudioUsage) on routedDevice=$desc")
                        loggedRoutedDevice = true
                    }
                } catch (e: IllegalStateException) {
                    Log.w(TAG, "AudioTrack.play() failed: ${e.message}")
                    audioTrack = null
                    lastPlayedGeneration = Int.MIN_VALUE
                    loggedRoutedDevice = false
                    abandonAudioFocusLocked()
                    runCatching { existingOrNew.release() }
                    return null
                }
            }
            updateSpeaking(true)
            existingOrNew
        }
        announcedRoute?.let { route ->
            onActiveRouteChanged?.let { cb -> runCatching { cb(route) } }
        }
        return track
    }

    private fun resolveTrackRoutingLocked(): Triple<Int, AudioDeviceInfo?, String> = when (liveAudioChannel) {
        LiveAudioChannel.BLUETOOTH_HFP_CALL -> {
            val router = commRouter
            if (router != null) {
                val lease = activeCommLease ?: router.acquire(
                    CommunicationAudioRouter.Target.BLUETOOTH_HFP_WITH_SPEAKER_FALLBACK,
                ).also { activeCommLease = it }
                if (lease.routedToBluetooth) {
                    val label = context?.getString(R.string.live_route_hfp, lease.deviceLabel)
                        ?: "HFP: ${lease.deviceLabel}"
                    Triple(AudioAttributes.USAGE_VOICE_COMMUNICATION, lease.actualDevice, label)
                } else {
                    // BT SCO unavailable or refused: drop comm mode cleanly and play full-bandwidth
                    // media audio explicitly on Pixel's built-in speaker instead of muted A2DP.
                    releaseCommLeaseLocked()
                    val speaker = CommunicationAudioRouter.findBuiltinSpeaker(audioManager) ?: lease.actualDevice
                    val label = context?.getString(R.string.live_route_speaker_fallback)
                        ?: "Phone speaker (fallback)"
                    Triple(AudioAttributes.USAGE_MEDIA, speaker, label)
                }
            } else {
                val label = context?.getString(R.string.live_route_phone_speaker) ?: "Phone speaker"
                Triple(AudioAttributes.USAGE_MEDIA, null, label)
            }
        }

        LiveAudioChannel.PHONE_SPEAKER -> {
            releaseCommLeaseLocked()
            val speaker = CommunicationAudioRouter.findBuiltinSpeaker(audioManager)
            val label = context?.getString(R.string.live_route_phone_speaker) ?: "Phone speaker"
            Triple(AudioAttributes.USAGE_MEDIA, speaker, label)
        }

        LiveAudioChannel.BLUETOOTH_MEDIA_A2DP -> {
            releaseCommLeaseLocked()
            val btName = SpeechOut.detectConnectedBluetoothOutput(audioManager)
                ?.productName?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            val label = if (btName != null) {
                context?.getString(R.string.live_route_a2dp, btName) ?: "A2DP: $btName"
            } else {
                context?.getString(R.string.live_route_phone_speaker) ?: "Phone speaker"
            }
            Triple(AudioAttributes.USAGE_MEDIA, null, label)
        }

        LiveAudioChannel.GLASSES_VDK_TTS -> {
            releaseCommLeaseLocked()
            val label = context?.getString(R.string.live_route_vdk_tts) ?: "Glasses voice (VDK)"
            Triple(AudioAttributes.USAGE_MEDIA, null, label)
        }
    }

    private fun requestAudioFocusLocked(usage: Int) {
        val manager = audioManager ?: return
        if (activeFocusRequest != null) return
        runCatching {
            val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(usage)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                .setAcceptsDelayedFocusGain(false)
                .setWillPauseWhenDucked(false)
                .build()
            val result = manager.requestAudioFocus(request)
            if (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                activeFocusRequest = request
            } else {
                Log.w(TAG, "AudioFocus request returned $result")
            }
        }
    }

    private fun abandonAudioFocusLocked() {
        val manager = audioManager ?: return
        val req = activeFocusRequest ?: return
        activeFocusRequest = null
        runCatching { manager.abandonAudioFocusRequest(req) }
    }

    private fun releaseCommLeaseLocked() {
        val lease = activeCommLease ?: return
        activeCommLease = null
        runCatching { lease.release() }
    }

    private fun createAudioTrack(
        usage: Int,
        preferredDevice: AudioDeviceInfo?,
    ): AudioTrack? {
        val minBuffer = AudioTrack.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBuffer <= 0) {
            Log.w(TAG, "AudioTrack.getMinBufferSize failed ($minBuffer)")
            return null
        }
        val bufferSizeBytes = (maxOf(minBuffer * 2, TARGET_BUFFER_BYTES) + 1) and 1.inv()
        return try {
            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(usage)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build(),
                )
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(bufferSizeBytes)
                .build()
            if (track.state != AudioTrack.STATE_INITIALIZED) {
                runCatching { track.release() }
                null
            } else {
                if (preferredDevice != null) {
                    val ok = runCatching { track.setPreferredDevice(preferredDevice) }.getOrDefault(false)
                    if (!ok) {
                        Log.w(TAG, "AudioTrack.setPreferredDevice(${preferredDevice.productName}) returned false")
                    }
                }
                track
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to initialize AudioTrack: ${t.message}")
            null
        }
    }

    private fun releaseTrackSafely() {
        val toRelease = synchronized(trackControlLock) {
            val existing = audioTrack
            audioTrack = null
            lastPlayedGeneration = Int.MIN_VALUE
            loggedRoutedDevice = false
            abandonAudioFocusLocked()
            if (closed.get()) {
                releaseCommLeaseLocked()
            }
            existing
        } ?: return
        runCatching {
            if (toRelease.playState == AudioTrack.PLAYSTATE_PLAYING) {
                toRelease.pause()
            }
            toRelease.flush()
            toRelease.stop()
        }
        runCatching { toRelease.release() }
    }

    private fun updateSpeaking(nowSpeaking: Boolean) {
        if (speaking.compareAndSet(!nowSpeaking, nowSpeaking)) {
            playbackStateListener?.let { listener ->
                runCatching { listener(nowSpeaking) }
            }
        }
    }

    companion object {
        private const val TAG = "LiveAudioPlayout"

        const val SAMPLE_RATE: Int = 24_000

        // ~120 ms AudioTrack hardware buffer at 24 kHz 16-bit mono (48_000 bytes/sec).
        private const val TARGET_BUFFER_BYTES: Int = 5_760

        // Write in 40 ms slices (1_920 bytes) so generation changes cancel rapidly.
        private const val WRITE_SLICE_BYTES: Int = 1_920

        // Bounded queue cap: 60 seconds of 24 kHz 16-bit mono PCM (~2.88 MB) — handles fast-streamed
        // long replies without truncation while strictly preventing unbounded memory growth.
        private const val MAX_QUEUED_BYTES: Int = SAMPLE_RATE * 2 * 60

        // Generous drain grace before pausing idle AudioTrack so end-of-turn PCM is never clipped.
        private const val IDLE_DRAIN_GRACE_MS: Long = 700L

        private const val CLOSE_JOIN_TIMEOUT_MS: Long = 500L
    }
}
