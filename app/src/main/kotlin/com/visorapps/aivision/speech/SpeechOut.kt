package com.visorapps.aivision.speech

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import com.macedonga.visor.kit.KitException
import com.macedonga.visor.kit.Visor
import com.macedonga.visor.kit.protocol.SpeakRequest
import com.macedonga.visor.kit.protocol.VoiceRequest
import com.visorapps.aivision.R
import com.visorapps.aivision.domain.AppLanguage
import com.visorapps.aivision.domain.AppSettings
import com.visorapps.aivision.domain.SpeechOutputRoute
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
 * - Uses [AudioAttributes.USAGE_MEDIA] + [AudioAttributes.CONTENT_TYPE_SPEECH] with transient
 *   ducking audio focus so Android [TextToSpeech] routes directly into Bluetooth A2DP Meta smart
 *   glasses (matching Visor's own voice/media routing) in native FR/EN voices.
 * - For unsolicited announcements ([speak]), supports [SpeechOutputRoute.AUTO_BLUETOOTH_FIRST]
 *   (default: Bluetooth A2DP `USAGE_MEDIA` immediately when connected, VDK fallback otherwise)
 *   or [SpeechOutputRoute.GLASSES_VDK_FIRST] (Visor `voice.speak` first with media TTS fallback).
 * - For voice-triggered replies ([replyToVoiceRequest]), keeps Visor's native Assistant Opus
 *   `visor.voice.reply` first, falling back cleanly to the configured route on failure.
 */
class SpeechOut(context: Context) : AutoCloseable {

    private val appContext = context.applicationContext
    private val audioManager: AudioManager? = appContext.getSystemService(AudioManager::class.java)
    private val speakMutex = Mutex()
    private val audioFocusLock = Any()
    private val ttsReady = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)
    private val stopGeneration = AtomicInteger(0)

    private val activeUtterances = HashSet<String>()
    private var activeFocusRequest: AudioFocusRequest? = null

    private val mediaSpeechAttributes: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    @Volatile
    private var tts: TextToSpeech? = null
    @Volatile
    private var lastTtsLocaleTag: String? = null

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
                        readyEngine.setAudioAttributes(mediaSpeechAttributes)
                        readyEngine.setOnUtteranceProgressListener(
                            object : UtteranceProgressListener() {
                                override fun onStart(utteranceId: String?) = Unit

                                override fun onDone(utteranceId: String?) {
                                    onUtteranceFinished(utteranceId)
                                }

                                @Suppress("OVERRIDE_DEPRECATION")
                                override fun onError(utteranceId: String?) {
                                    onUtteranceFinished(utteranceId)
                                }

                                override fun onError(utteranceId: String?, errorCode: Int) {
                                    Log.w(TAG, "Android TTS utterance error (code=$errorCode)")
                                    onUtteranceFinished(utteranceId)
                                }

                                override fun onStop(utteranceId: String?, interrupted: Boolean) {
                                    onUtteranceFinished(utteranceId)
                                }
                            },
                        )
                        val locale = Locale.getDefault()
                        applyTtsLocale(readyEngine, locale)
                        ttsReady.set(true)
                    }
                }
            }
            tts = engine
        }
    }

    /** Returns the highest-priority connected Bluetooth output device (A2DP/BLE/SCO), if any. */
    fun detectConnectedBluetoothOutput(): AudioDeviceInfo? =
        detectConnectedBluetoothOutput(audioManager)

    fun isBluetoothAudioConnected(): Boolean = detectConnectedBluetoothOutput() != null

    fun activeBluetoothDeviceName(): String? =
        detectConnectedBluetoothOutput()?.productName?.toString()?.trim()?.takeIf { it.isNotEmpty() }

    fun describeActiveAudioRoute(context: Context): String {
        val btName = activeBluetoothDeviceName()
        return if (btName != null) {
            context.getString(R.string.audio_route_bluetooth, btName)
        } else {
            context.getString(R.string.audio_route_phone_speaker)
        }
    }

    /**
     * Immediately silences any active Android phone/Bluetooth TTS playback, abandons audio focus,
     * and invalidates any in-flight multi-chunk speech loops (e.g., before starting Gemini Live).
     */
    fun stop() {
        stopGeneration.incrementAndGet()
        runCatching { tts?.stop() }
        synchronized(audioFocusLock) {
            activeUtterances.clear()
            abandonSpeechAudioFocusLocked()
        }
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

    /** Queues [text] behind any currently playing TTS utterance without cutting it off. */
    suspend fun speakQueued(
        visor: Visor?,
        text: String,
        settings: AppSettings,
    ): Boolean = speak(visor, text, settings, interruptPhoneTts = false)

    /**
     * Speaks a stream of complete sentences with minimal time-to-first-word latency:
     * the first sentence flushes any stale TTS utterance, while subsequent sentences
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

        return when (settings.speechOutputRoute) {
            SpeechOutputRoute.AUTO_BLUETOOTH_FIRST -> {
                val btDevice = detectConnectedBluetoothOutput()
                if (btDevice != null) {
                    val spokeMedia = speakOnMediaTts(
                        chunks = chunks,
                        interrupt = interruptPhoneTts,
                        expectedGen = expectedGen,
                        appLanguage = settings.appLanguage,
                    )
                    if (spokeMedia) {
                        true
                    } else if (visor != null) {
                        trySpeakViaVisorVdk(visor, chunks, expectedGen)
                    } else {
                        false
                    }
                } else {
                    val vdkSpoke = if (visor != null) {
                        trySpeakViaVisorVdk(visor, chunks, expectedGen)
                    } else {
                        false
                    }
                    if (closed.get() || stopGeneration.get() != expectedGen) return vdkSpoke
                    val shouldUseLocalTts = settings.alwaysSpeakOnPhone || (!vdkSpoke && settings.phoneTtsFallback)
                    val localSpoke = if (shouldUseLocalTts) {
                        speakOnMediaTts(
                            chunks = chunks,
                            interrupt = interruptPhoneTts,
                            expectedGen = expectedGen,
                            appLanguage = settings.appLanguage,
                        )
                    } else {
                        false
                    }
                    vdkSpoke || localSpoke
                }
            }

            SpeechOutputRoute.GLASSES_VDK_FIRST -> {
                val vdkSpoke = if (visor != null) {
                    trySpeakViaVisorVdk(visor, chunks, expectedGen)
                } else {
                    false
                }
                if (closed.get() || stopGeneration.get() != expectedGen) return vdkSpoke
                val shouldUseLocalTts = settings.alwaysSpeakOnPhone || (!vdkSpoke && settings.phoneTtsFallback)
                val localSpoke = if (shouldUseLocalTts) {
                    speakOnMediaTts(
                        chunks = chunks,
                        interrupt = interruptPhoneTts,
                        expectedGen = expectedGen,
                        appLanguage = settings.appLanguage,
                    )
                } else {
                    false
                }
                vdkSpoke || localSpoke
            }
        }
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
                    if (chunks.size > 1) {
                        val remaining = chunks.drop(1)
                        delay(CHUNK_PACING_MS)
                        if (closed.get() || stopGeneration.get() != expectedGen) return@withLock true
                        if (settings.speechOutputRoute == SpeechOutputRoute.AUTO_BLUETOOTH_FIRST &&
                            detectConnectedBluetoothOutput() != null
                        ) {
                            speakOnMediaTts(
                                chunks = remaining,
                                interrupt = false,
                                expectedGen = expectedGen,
                                appLanguage = settings.appLanguage,
                            )
                        } else {
                            trySpeakViaVisorVdk(visor, remaining, expectedGen)
                        }
                    }
                    true
                } catch (e: CancellationException) {
                    throw e
                } catch (e: KitException) {
                    Log.w(TAG, "visor.voice.reply failed: code=${e.code.id}, reason=${e.reason}")
                    false
                } catch (e: Exception) {
                    Log.w(TAG, "visor.voice.reply failed: ${e.javaClass.simpleName}")
                    false
                }
            }

            if (closed.get() || stopGeneration.get() != expectedGen) return@withLock replied

            if (!replied) {
                return@withLock speakUnlocked(
                    visor = visor,
                    text = clean,
                    settings = settings,
                    interruptPhoneTts = true,
                    expectedGen = expectedGen,
                )
            } else if (settings.alwaysSpeakOnPhone) {
                speakOnMediaTts(
                    chunks = chunks,
                    interrupt = true,
                    expectedGen = expectedGen,
                    appLanguage = settings.appLanguage,
                )
            }

            true
        }
    }

    private suspend fun trySpeakViaVisorVdk(
        visor: Visor,
        chunks: List<String>,
        expectedGen: Int,
    ): Boolean = try {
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
    } catch (e: KitException) {
        Log.w(TAG, "visor.voice.speak failed: code=${e.code.id}, reason=${e.reason}")
        false
    } catch (e: Exception) {
        Log.w(TAG, "visor.voice.speak failed: ${e.javaClass.simpleName}")
        false
    }

    private fun speakOnMediaTts(
        chunks: List<String>,
        interrupt: Boolean,
        expectedGen: Int,
        appLanguage: AppLanguage,
    ): Boolean {
        val engine = tts ?: return false
        if (!ttsReady.get() || closed.get() || stopGeneration.get() != expectedGen) return false

        val desiredLocale = appLanguage.resolveLocale()
        val desiredTag = desiredLocale.toLanguageTag()
        if (desiredTag != lastTtsLocaleTag) {
            applyTtsLocale(engine, desiredLocale)
        }

        val queuedIds = ArrayList<String>(chunks.size)
        synchronized(audioFocusLock) {
            if (interrupt) {
                activeUtterances.clear()
            }
            requestSpeechAudioFocusLocked()
        }

        var anyQueued = false
        runCatching {
            chunks.forEachIndexed { idx, chunk ->
                if (closed.get() || stopGeneration.get() != expectedGen) return@forEachIndexed
                val utteranceId = "vav_${UUID.randomUUID()}"
                synchronized(audioFocusLock) {
                    activeUtterances.add(utteranceId)
                }
                val queueMode = if (idx == 0 && interrupt) {
                    TextToSpeech.QUEUE_FLUSH
                } else {
                    TextToSpeech.QUEUE_ADD
                }
                val status = engine.speak(chunk, queueMode, null, utteranceId)
                if (status == TextToSpeech.SUCCESS) {
                    queuedIds.add(utteranceId)
                    anyQueued = true
                } else {
                    Log.w(TAG, "TextToSpeech.speak returned error status=$status")
                    onUtteranceFinished(utteranceId)
                }
            }
        }.onFailure { e ->
            Log.w(TAG, "TextToSpeech.speak threw ${e.javaClass.simpleName}")
        }

        if (!anyQueued) {
            synchronized(audioFocusLock) {
                activeUtterances.removeAll(queuedIds.toSet())
                if (activeUtterances.isEmpty()) {
                    abandonSpeechAudioFocusLocked()
                }
            }
        }
        return anyQueued
    }

    private fun applyTtsLocale(engine: TextToSpeech, locale: Locale) {
        val result = engine.setLanguage(locale)
        if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
            val fallback = when {
                locale.language.equals("fr", ignoreCase = true) -> Locale.FRENCH
                locale.language.equals("en", ignoreCase = true) -> Locale.ENGLISH
                else -> Locale.US
            }
            val fallbackResult = engine.setLanguage(fallback)
            if (fallbackResult == TextToSpeech.LANG_MISSING_DATA ||
                fallbackResult == TextToSpeech.LANG_NOT_SUPPORTED
            ) {
                engine.setLanguage(Locale.US)
            }
        }
        lastTtsLocaleTag = locale.toLanguageTag()
    }

    private fun requestSpeechAudioFocusLocked() {
        val manager = audioManager ?: return
        if (activeFocusRequest != null) return
        runCatching {
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(mediaSpeechAttributes)
                .setAcceptsDelayedFocusGain(false)
                .setWillPauseWhenDucked(false)
                .build()
            val result = manager.requestAudioFocus(req)
            if (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                activeFocusRequest = req
            } else {
                Log.w(TAG, "SpeechOut AudioFocus request returned $result")
            }
        }
    }

    private fun abandonSpeechAudioFocusLocked() {
        val manager = audioManager ?: return
        val req = activeFocusRequest ?: return
        activeFocusRequest = null
        runCatching { manager.abandonAudioFocusRequest(req) }
    }

    private fun onUtteranceFinished(utteranceId: String?) {
        synchronized(audioFocusLock) {
            if (utteranceId != null) {
                activeUtterances.remove(utteranceId)
            }
            if (activeUtterances.isEmpty()) {
                abandonSpeechAudioFocusLocked()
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
            stopGeneration.incrementAndGet()
            ttsReady.set(false)
            synchronized(audioFocusLock) {
                activeUtterances.clear()
                abandonSpeechAudioFocusLocked()
            }
            runCatching {
                tts?.stop()
                tts?.shutdown()
            }
            tts = null
        }
    }

    companion object {
        private const val TAG = "SpeechOut"
        const val MAX_CHUNK_LENGTH: Int = SpeakRequest.MAX_LENGTH
        private const val CHUNK_PACING_MS = 220L

        fun detectConnectedBluetoothOutput(audioManager: AudioManager?): AudioDeviceInfo? {
            val outputs = runCatching {
                audioManager?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            }.getOrNull() ?: return null

            var bleHeadset: AudioDeviceInfo? = null
            var bleSpeaker: AudioDeviceInfo? = null
            var sco: AudioDeviceInfo? = null
            for (device in outputs) {
                val type = device.type
                if (type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP) {
                    return device
                } else if (type == AudioDeviceInfo.TYPE_BLE_HEADSET && bleHeadset == null) {
                    bleHeadset = device
                } else if (type == AudioDeviceInfo.TYPE_BLE_SPEAKER && bleSpeaker == null) {
                    bleSpeaker = device
                } else if (type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO && sco == null) {
                    sco = device
                }
            }
            return bleHeadset ?: bleSpeaker ?: sco
        }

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
