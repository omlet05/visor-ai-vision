package com.visorapps.aivision.speech

import android.content.Context
import android.media.AudioAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.speech.tts.TextToSpeech
import com.macedonga.visor.kit.KitException
import com.macedonga.visor.kit.Visor
import com.macedonga.visor.kit.protocol.SpeakRequest
import com.macedonga.visor.kit.protocol.VoiceRequest
import com.visorapps.aivision.domain.AppSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Coordinates spoken announcements and tactile haptic cues for blind & low-vision wearers.
 *
 * - Primary output: glasses voice via [Visor.voice.speak] / [Visor.voice.reply], automatically
 *   chunked at sentence boundaries to respect [SpeakRequest.MAX_LENGTH] (500 chars).
 * - Streaming mode ([speakStreaming]): flushes on the first sentence and queues subsequent
 *   sentences smoothly for minimal time-to-first-word latency.
 * - Fallback / optional dual output: Android [TextToSpeech] with accessibility audio attributes.
 * - Tactile feedback via [VibratorManager].
 */
class SpeechOut(context: Context) : AutoCloseable {

    private val appContext = context.applicationContext
    private val speakMutex = Mutex()
    private val ttsReady = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)
    private val stopGeneration = AtomicInteger(0)

    @Volatile
    private var tts: TextToSpeech? = null

    private val vibrator: Vibrator? by lazy {
        appContext.getSystemService(VibratorManager::class.java)?.defaultVibrator
    }

    init {
        initTts()
    }

    private fun initTts() {
        runCatching {
            var engine: TextToSpeech? = null
            engine = TextToSpeech(appContext) { status ->
                if (status == TextToSpeech.SUCCESS && !closed.get()) {
                    engine?.let { readyEngine ->
                        readyEngine.setAudioAttributes(
                            AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                                .build(),
                        )
                        val locale = Locale.getDefault()
                        val langResult = readyEngine.setLanguage(locale)
                        if (langResult == TextToSpeech.LANG_MISSING_DATA ||
                            langResult == TextToSpeech.LANG_NOT_SUPPORTED
                        ) {
                            readyEngine.setLanguage(Locale.US)
                        }
                        ttsReady.set(true)
                    }
                }
            }
            tts = engine
        }
    }

    /**
     * Immediately silences any active Android phone TTS playback and invalidates any in-flight
     * multi-chunk speech loops (e.g., before starting Gemini Live).
     */
    fun stop() {
        stopGeneration.incrementAndGet()
        runCatching { tts?.stop() }
    }

    suspend fun speak(
        visor: Visor?,
        text: String,
        settings: AppSettings,
        interruptPhoneTts: Boolean = true,
    ): Boolean {
        val gen = stopGeneration.get()
        return speakMutex.withLock {
            speakUnlocked(visor, text, settings, interruptPhoneTts, expectedGen = gen)
        }
    }

    /** Queues [text] behind any currently playing phone TTS utterance without cutting it off. */
    suspend fun speakQueued(
        visor: Visor?,
        text: String,
        settings: AppSettings,
    ): Boolean = speak(visor, text, settings, interruptPhoneTts = false)

    /**
     * Speaks a stream of complete sentences with minimal time-to-first-word latency:
     * the first sentence flushes any stale phone TTS utterance, while subsequent sentences
     * queue smoothly behind one another. Returns the full concatenated spoken text.
     */
    suspend fun speakStreaming(
        visor: Visor?,
        sentences: Flow<String>,
        settings: AppSettings,
        flushFirst: Boolean = true,
        onSentence: (suspend (String) -> Unit)? = null,
    ): String {
        val streamGen = stopGeneration.get()
        val full = StringBuilder()
        var isFirst = true
        sentences.collect { rawSentence ->
            if (stopGeneration.get() != streamGen || closed.get()) return@collect
            val sentence = rawSentence.trim()
            if (sentence.isEmpty()) return@collect
            if (full.isNotEmpty()) full.append(' ')
            full.append(sentence)
            val shouldFlush = isFirst && flushFirst
            isFirst = false
            onSentence?.invoke(sentence)
            speakMutex.withLock {
                speakUnlocked(visor, sentence, settings, interruptPhoneTts = shouldFlush, expectedGen = streamGen)
            }
        }
        return full.toString().trim()
    }

    private suspend fun speakUnlocked(
        visor: Visor?,
        text: String,
        settings: AppSettings,
        interruptPhoneTts: Boolean,
        expectedGen: Int,
    ): Boolean {
        if (closed.get() || stopGeneration.get() != expectedGen) return false
        val clean = text.trim()
        if (clean.isEmpty()) return false
        val chunks = splitIntoChunks(clean, MAX_CHUNK_LENGTH)
        var glassesSpoke = false

        if (visor != null) {
            glassesSpoke = try {
                for (index in chunks.indices) {
                    if (closed.get() || stopGeneration.get() != expectedGen) return false
                    visor.voice.speak(chunks[index])
                    if (index < chunks.lastIndex) {
                        delay(CHUNK_PACING_MS)
                    }
                }
                true
            } catch (e: CancellationException) {
                throw e
            } catch (_: KitException) {
                false
            } catch (_: Exception) {
                false
            }
        }

        if (closed.get() || stopGeneration.get() != expectedGen) return glassesSpoke

        val shouldSpeakOnPhone = settings.alwaysSpeakOnPhone || (!glassesSpoke && settings.phoneTtsFallback)
        if (shouldSpeakOnPhone) {
            speakOnPhone(chunks, interrupt = interruptPhoneTts, expectedGen = expectedGen)
        }
        return glassesSpoke || shouldSpeakOnPhone
    }

    suspend fun replyToVoiceRequest(
        visor: Visor?,
        request: VoiceRequest,
        text: String,
        settings: AppSettings,
    ): Boolean {
        val expectedGen = stopGeneration.get()
        return speakMutex.withLock {
            if (closed.get() || stopGeneration.get() != expectedGen) return@withLock false
            val clean = text.trim()
            if (clean.isEmpty()) return@withLock false
            val chunks = splitIntoChunks(clean, MAX_CHUNK_LENGTH)
            var replied = false

            if (visor != null) {
                replied = try {
                    if (closed.get() || stopGeneration.get() != expectedGen) return@withLock false
                    visor.voice.reply(request, chunks.first())
                    for (i in 1 until chunks.size) {
                        delay(CHUNK_PACING_MS)
                        if (closed.get() || stopGeneration.get() != expectedGen) return@withLock true
                        try {
                            visor.voice.speak(chunks[i])
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            break
                        }
                    }
                    true
                } catch (e: CancellationException) {
                    throw e
                } catch (_: KitException) {
                    false
                } catch (_: Exception) {
                    false
                }
            }

            if (closed.get() || stopGeneration.get() != expectedGen) return@withLock replied

            if (!replied) {
                val glassesFallback = if (visor != null) {
                    try {
                        for (idx in chunks.indices) {
                            if (closed.get() || stopGeneration.get() != expectedGen) return@withLock false
                            visor.voice.speak(chunks[idx])
                            if (idx < chunks.lastIndex) delay(CHUNK_PACING_MS)
                        }
                        true
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        false
                    }
                } else {
                    false
                }
                if (closed.get() || stopGeneration.get() != expectedGen) return@withLock glassesFallback
                val shouldSpeakOnPhone = settings.alwaysSpeakOnPhone || (!glassesFallback && settings.phoneTtsFallback)
                if (shouldSpeakOnPhone) {
                    speakOnPhone(chunks, interrupt = true, expectedGen = expectedGen)
                }
                return@withLock glassesFallback || shouldSpeakOnPhone
            } else if (settings.alwaysSpeakOnPhone) {
                speakOnPhone(chunks, interrupt = true, expectedGen = expectedGen)
            }

            true
        }
    }

    private fun speakOnPhone(chunks: List<String>, interrupt: Boolean, expectedGen: Int) {
        val engine = tts ?: return
        if (!ttsReady.get() || closed.get() || stopGeneration.get() != expectedGen) return
        runCatching {
            chunks.forEachIndexed { idx, chunk ->
                if (closed.get() || stopGeneration.get() != expectedGen) return
                val queueMode = if (idx == 0 && interrupt) {
                    TextToSpeech.QUEUE_FLUSH
                } else {
                    TextToSpeech.QUEUE_ADD
                }
                engine.speak(chunk, queueMode, null, "vav_${UUID.randomUUID()}")
            }
        }
    }

    fun cueCaptureStart(enabled: Boolean) {
        if (!enabled) return
        vibrateEffect(VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK))
    }

    fun cueSuccess(enabled: Boolean) {
        if (!enabled) return
        vibrateEffect(VibrationEffect.createPredefined(VibrationEffect.EFFECT_DOUBLE_CLICK))
    }

    fun cueLiveStarted(enabled: Boolean) {
        if (!enabled) return
        vibrateEffect(VibrationEffect.createWaveform(longArrayOf(0, 45, 60, 80), intArrayOf(0, 140, 0, 220), -1))
    }

    fun cueLiveStopped(enabled: Boolean) {
        if (!enabled) return
        vibrateEffect(VibrationEffect.createWaveform(longArrayOf(0, 70), intArrayOf(0, 160), -1))
    }

    fun cueError(enabled: Boolean) {
        if (!enabled) return
        vibrateEffect(VibrationEffect.createWaveform(longArrayOf(0, 80, 70, 80), intArrayOf(0, 220, 0, 220), -1))
    }

    private fun vibrateEffect(effect: VibrationEffect) {
        val vib = vibrator ?: return
        if (!vib.hasVibrator()) return
        runCatching { vib.vibrate(effect) }
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            ttsReady.set(false)
            runCatching {
                tts?.stop()
                tts?.shutdown()
            }
            tts = null
        }
    }

    companion object {
        const val MAX_CHUNK_LENGTH: Int = SpeakRequest.MAX_LENGTH
        private const val CHUNK_PACING_MS = 220L

        fun splitIntoChunks(text: String, maxLength: Int = MAX_CHUNK_LENGTH): List<String> {
            val clean = text.trim()
            if (clean.isEmpty()) return emptyList()
            if (clean.length <= maxLength) return listOf(clean)

            val result = mutableListOf<String>()
            var remaining = clean
            while (remaining.length > maxLength) {
                val window = remaining.substring(0, maxLength)
                val splitAt = findBestSplitPoint(window, maxLength)
                val chunk = remaining.substring(0, splitAt).trim()
                if (chunk.isNotEmpty()) {
                    result.add(chunk)
                }
                remaining = remaining.substring(splitAt).trimStart()
            }
            if (remaining.isNotEmpty()) {
                result.add(remaining)
            }
            return result
        }

        private fun findBestSplitPoint(window: String, maxLength: Int): Int {
            val minAcceptable = maxLength / 3
            for (i in window.length - 1 downTo minAcceptable) {
                val ch = window[i]
                if ((ch == '.' || ch == '!' || ch == '?' || ch == '\n') &&
                    (i == window.length - 1 || window[i + 1].isWhitespace())
                ) {
                    return i + 1
                }
            }
            for (i in window.length - 1 downTo minAcceptable) {
                val ch = window[i]
                if ((ch == ';' || ch == ',' || ch == ':') &&
                    (i == window.length - 1 || window[i + 1].isWhitespace())
                ) {
                    return i + 1
                }
            }
            val lastSpace = window.lastIndexOf(' ')
            if (lastSpace > 0) return lastSpace
            return maxLength
        }
    }
}
