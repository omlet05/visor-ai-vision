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
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Coordinates spoken announcements and tactile haptic cues for blind & low-vision wearers.
 *
 * - Primary output: glasses voice via [Visor.voice.speak] / [Visor.voice.reply], automatically
 *   chunked at sentence boundaries to respect [SpeakRequest.MAX_LENGTH] (500 chars).
 * - Fallback / optional dual output: Android [TextToSpeech] with accessibility audio attributes.
 * - Tactile feedback via [VibratorManager].
 */
class SpeechOut(context: Context) : AutoCloseable {

    private val appContext = context.applicationContext
    private val speakMutex = Mutex()
    private val ttsReady = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)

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

    suspend fun speak(
        visor: Visor?,
        text: String,
        settings: AppSettings,
        interruptPhoneTts: Boolean = true,
    ): Boolean = speakMutex.withLock {
        val clean = text.trim()
        if (clean.isEmpty()) return@withLock false
        val chunks = splitIntoChunks(clean, MAX_CHUNK_LENGTH)
        var glassesSpoke = false

        if (visor != null) {
            glassesSpoke = try {
                chunks.forEachIndexed { index, chunk ->
                    visor.voice.speak(chunk)
                    if (index < chunks.lastIndex) {
                        delay(CHUNK_PACING_MS)
                    }
                }
                true
            } catch (_: KitException) {
                false
            } catch (_: Exception) {
                false
            }
        }

        val shouldSpeakOnPhone = settings.alwaysSpeakOnPhone || (!glassesSpoke && settings.phoneTtsFallback)
        if (shouldSpeakOnPhone) {
            speakOnPhone(chunks, interrupt = interruptPhoneTts)
        }
        glassesSpoke || shouldSpeakOnPhone
    }

    suspend fun replyToVoiceRequest(
        visor: Visor?,
        request: VoiceRequest,
        text: String,
        settings: AppSettings,
    ): Boolean = speakMutex.withLock {
        val clean = text.trim()
        if (clean.isEmpty()) return@withLock false
        val chunks = splitIntoChunks(clean, MAX_CHUNK_LENGTH)
        var replied = false

        if (visor != null) {
            replied = try {
                visor.voice.reply(request, chunks.first())
                for (i in 1 until chunks.size) {
                    delay(CHUNK_PACING_MS)
                    runCatching { visor.voice.speak(chunks[i]) }
                }
                true
            } catch (_: KitException) {
                false
            } catch (_: Exception) {
                false
            }
        }

        if (!replied) {
            val glassesFallback = if (visor != null) {
                try {
                    chunks.forEachIndexed { idx, chunk ->
                        visor.voice.speak(chunk)
                        if (idx < chunks.lastIndex) delay(CHUNK_PACING_MS)
                    }
                    true
                } catch (_: Exception) {
                    false
                }
            } else {
                false
            }
            if (settings.alwaysSpeakOnPhone || (!glassesFallback && settings.phoneTtsFallback)) {
                speakOnPhone(chunks, interrupt = true)
            }
            return@withLock glassesFallback || settings.phoneTtsFallback
        } else if (settings.alwaysSpeakOnPhone) {
            speakOnPhone(chunks, interrupt = true)
        }

        true
    }

    private fun speakOnPhone(chunks: List<String>, interrupt: Boolean) {
        val engine = tts ?: return
        if (!ttsReady.get() || closed.get()) return
        runCatching {
            chunks.forEachIndexed { idx, chunk ->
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
