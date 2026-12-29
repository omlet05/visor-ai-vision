package com.visorapps.aivision.domain

import com.macedonga.visor.kit.protocol.InputAction
import com.macedonga.visor.kit.protocol.InputSource
import com.macedonga.visor.kit.protocol.Link
import com.macedonga.visor.kit.protocol.Scope
import com.macedonga.visor.kit.protocol.ThermalLevel
import com.visorapps.aivision.astra.SceneSensitivity
import com.visorapps.aivision.astra.TargetLanguage
import com.visorapps.aivision.astra.VisualMemoryEntry
import com.visorapps.aivision.live.GeminiLiveConfig
import com.visorapps.aivision.live.GeminiLivePersona
import com.visorapps.aivision.live.GeminiLiveState
import com.visorapps.aivision.live.GeminiLiveStats
import com.visorapps.aivision.live.GeminiLiveTranscript
import com.visorapps.aivision.live.GeminiLiveVoice
import java.util.Locale

enum class PhotoAnalysisMode {
    DESCRIBE_SCENE,
    READ_TEXT,
    TRANSLATE_TEXT,
}

enum class AppLanguage(
    val wireName: String,
    val languageTag: String,
) {
    SYSTEM("system", ""),
    FRENCH("fr", "fr"),
    ENGLISH("en", "en");

    fun resolveLocale(): Locale = when (this) {
        SYSTEM -> Locale.getDefault()
        FRENCH -> Locale.FRANCE
        ENGLISH -> Locale.US
    }

    fun isFrench(): Boolean = when (this) {
        FRENCH -> true
        ENGLISH -> false
        SYSTEM -> Locale.getDefault().language.equals("fr", ignoreCase = true)
    }

    fun englishName(): String = if (isFrench()) "French" else "English"

    companion object {
        fun fromWireName(raw: String?): AppLanguage =
            entries.firstOrNull { it.wireName.equals(raw?.trim(), ignoreCase = true) } ?: SYSTEM
    }
}

enum class SpeechOutputRoute(val wireName: String) {
    /** Route unsolicited TTS over Bluetooth A2DP (USAGE_MEDIA) whenever connected, with VDK fallback. */
    AUTO_BLUETOOTH_FIRST("auto_bluetooth_first"),

    /** Try Visor VDK glasses voice first, falling back to Android USAGE_MEDIA TTS on failure. */
    GLASSES_VDK_FIRST("glasses_vdk_first");

    companion object {
        fun fromWireName(name: String?): SpeechOutputRoute =
            entries.firstOrNull { it.wireName.equals(name?.trim(), ignoreCase = true) } ?: AUTO_BLUETOOTH_FIRST
    }
}

/**
 * Audio channel used while the glasses camera is live-streaming (Gemini Live & Astra Local Live),
 * since Meta glasses firmware mutes Bluetooth A2DP media during `LIVESTREAM` while keeping
 * Bluetooth HFP/SCO call audio and internal DSP voice active.
 */
enum class LiveAudioChannel(val wireName: String) {
    /** Bluetooth HFP/SCO call channel (bypasses Meta LIVESTREAM A2DP mute; auto-falls back to phone speaker). */
    BLUETOOTH_HFP_CALL("bluetooth_hfp"),

    /** Glasses built-in internal DSP TTS via Visor VDK (auto-falls back to phone speaker on failure). */
    GLASSES_VDK_TTS("glasses_vdk_tts"),

    /** Standard Bluetooth A2DP media channel (USAGE_MEDIA). */
    BLUETOOTH_MEDIA_A2DP("bluetooth_a2dp"),

    /** Explicitly force built-in phone speaker (TYPE_BUILTIN_SPEAKER) even while BT glasses are connected. */
    PHONE_SPEAKER("phone_speaker");

    companion object {
        fun fromWireName(name: String?): LiveAudioChannel =
            entries.firstOrNull { it.wireName.equals(name?.trim(), ignoreCase = true) }
                ?: BLUETOOTH_HFP_CALL
    }
}

enum class LiveAnalysisMode {
    /** 100% on-device offline ML Kit OCR. */
    OCR,

    /** Direct in-process Hybrid VLM (AICore -> LiteRT-LM) with automatic offline OCR fallback. */
    HYBRID_VLM,

    /** Offline ML Kit OCR + Hybrid local translation of foreign signs/menus. */
    LIVE_TRANSLATE_CAMERA,

    /** Full-duplex cloud Gemini Live (Astra) bidirectional audio + 1 FPS vision. */
    GEMINI_LIVE,

    /** Optional external OpenAI-compatible VLM server with automatic offline OCR fallback. */
    EXTERNAL_VLM,
}

enum class GestureTrigger(
    val source: InputSource,
    val action: InputAction,
) {
    TOUCHPAD_TRIPLE_TAP(InputSource.TOUCHPAD, InputAction.TRIPLE_TAP),
    TOUCHPAD_DOUBLE_TAP(InputSource.TOUCHPAD, InputAction.DOUBLE_TAP),
    ACTION_BUTTON_PRESS(InputSource.ACTION_BUTTON, InputAction.PRESS),
    TOUCHPAD_PALM_HOLD(InputSource.TOUCHPAD, InputAction.PALM_HOLD),
    TOUCHPAD_TAP_HOLD(InputSource.TOUCHPAD, InputAction.TAP_HOLD),
    ACTION_BUTTON_DOUBLE_PRESS(InputSource.ACTION_BUTTON, InputAction.DOUBLE_PRESS);

    companion object {
        val photoOptions: List<GestureTrigger> = listOf(
            TOUCHPAD_TRIPLE_TAP,
            TOUCHPAD_DOUBLE_TAP,
            ACTION_BUTTON_PRESS,
        )

        val liveOptions: List<GestureTrigger> = listOf(
            TOUCHPAD_PALM_HOLD,
            TOUCHPAD_TAP_HOLD,
            ACTION_BUTTON_DOUBLE_PRESS,
        )

        fun fromNameOrDefault(name: String?, default: GestureTrigger): GestureTrigger =
            entries.firstOrNull { it.name == name } ?: default
    }
}

/**
 * Configurable action triggered by Visor 4.3.0+ Touch & Hold Android broadcast
 * (`com.macedonga.visor.event.TAP_AND_HOLD`, configured in Visor as "Send an intent").
 */
enum class HoldIntentAction(val wireName: String) {
    DESCRIBE_SCENE("describe_scene"),
    READ_TEXT("read_text"),
    TRANSLATE_PHOTO("translate_photo"),
    TOGGLE_LIVE("toggle_live"),
    TOGGLE_GEMINI_LIVE("toggle_gemini_live"),
    OFF("off");

    companion object {
        fun fromWireName(raw: String?): HoldIntentAction =
            entries.firstOrNull { it.wireName.equals(raw?.trim(), ignoreCase = true) }
                ?: DESCRIBE_SCENE
    }
}

enum class VisorConnectionState {
    MISSING,
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    ERROR,
}

enum class ActiveOperation {
    IDLE,
    CAPTURING_PHOTO,
    ANALYZING_OCR,
    ANALYZING_VLM,
    TRANSLATING,
    LIVE_STARTING,
    LIVE_RUNNING,
    GEMINI_LIVE_RUNNING,
}

enum class AnalysisSource {
    OCR_PHOTO,
    VLM_PHOTO,
    TRANSLATE_PHOTO,
    OCR_LIVE,
    VLM_LIVE,
    TRANSLATE_LIVE,
    TRANSLATE_VOICE,
    LIVE_PHOTO,
    MEMORY_RECALL,
    GEMINI_LIVE,
    VOICE_AI,
    SYSTEM,
}

/**
 * Privacy-safe snapshot of glasses status (never stores or logs device serial numbers).
 */
data class GlassesSnapshot(
    val paired: Boolean,
    val link: Link,
    val displayName: String?,
    val battery: Int?,
    val charging: Boolean?,
    val worn: Boolean?,
    val folded: Boolean? = null,
    val thermal: ThermalLevel? = null,
    val throttling: Boolean? = null,
)

data class VisionHistoryEntry(
    val id: Long,
    val text: String,
    val source: AnalysisSource,
    val backendLabel: String?,
    val timestampMs: Long,
)

data class AppSettings(
    // Local AI server & hybrid routing
    val serverPort: Int = DEFAULT_PORT,
    val routingPolicy: RoutingPolicy = RoutingPolicy.AUTO_AICORE_THEN_LOCAL,
    val preferredBackend: PreferredBackend = PreferredBackend.GPU,
    val activeModelFileName: String? = null,
    val vdkAutoConnect: Boolean = true,

    // Vision & accessibility settings
    val appLanguage: AppLanguage = AppLanguage.SYSTEM,
    val liveMode: LiveAnalysisMode = LiveAnalysisMode.OCR,
    val liveIntervalSeconds: Float = DEFAULT_LIVE_INTERVAL_SECONDS,
    val hdOcrVlmFallback: Boolean = true,
    val speechOutputRoute: SpeechOutputRoute = SpeechOutputRoute.AUTO_BLUETOOTH_FIRST,
    val liveAudioChannel: LiveAudioChannel = LiveAudioChannel.BLUETOOTH_HFP_CALL,
    val phoneTtsFallback: Boolean = true,
    val alwaysSpeakOnPhone: Boolean = false,
    val hapticFeedback: Boolean = true,
    val glassesGesturesEnabled: Boolean = true,
    val photoGesture: GestureTrigger = GestureTrigger.TOUCHPAD_TRIPLE_TAP,
    val liveGesture: GestureTrigger = GestureTrigger.TOUCHPAD_PALM_HOLD,
    val visorHoldIntentAction: HoldIntentAction = HoldIntentAction.DESCRIBE_SCENE,
    val defaultPhotoMode: PhotoAnalysisMode = PhotoAnalysisMode.DESCRIBE_SCENE,

    // Astra Local & Android XR UX settings
    val smartFrameGating: Boolean = true,
    val sceneSensitivity: SceneSensitivity = SceneSensitivity.MEDIUM,
    val earconsEnabled: Boolean = true,
    val streamingSentenceSpeech: Boolean = true,
    val autoPauseUnwornOrThermal: Boolean = true,
    val targetLanguage: TargetLanguage = TargetLanguage.defaultForLocale(),

    // Gemini Live (Astra Cloud) settings
    val geminiLiveModel: String = GeminiLiveConfig.DEFAULT_MODEL,
    val geminiLiveVoice: String = GeminiLiveVoice.PUCK.wireName,
    val geminiLivePersona: GeminiLivePersona = GeminiLivePersona.ACCESSIBILITY,
    val geminiLiveEnableVision: Boolean = true,
    val geminiLiveGoogleSearch: Boolean = false,
    val geminiLiveBargeIn: Boolean = true,
    val hasGeminiLiveApiKey: Boolean = false,

    // Optional External VLM override (OFF by default -> Built-in Hybrid AI in-process!)
    val useExternalVlmOverride: Boolean = false,
    val externalVlmBaseUrl: String = DEFAULT_EXTERNAL_VLM_URL,
    val externalVlmModel: String = DEFAULT_EXTERNAL_VLM_MODEL,
    val hasExternalApiKey: Boolean = false,
) {
    val liveIntervalMs: Long
        get() = (liveIntervalSeconds.coerceIn(MIN_LIVE_INTERVAL_SECONDS, MAX_LIVE_INTERVAL_SECONDS) * 1000f).toLong()

    companion object {
        const val DEFAULT_HOST = "127.0.0.1"
        const val DEFAULT_PORT = 8765
        const val MIN_PORT = 1024
        const val MAX_PORT = 65535

        const val DEFAULT_EXTERNAL_VLM_URL = "http://192.168.1.10:11434/v1"
        const val DEFAULT_EXTERNAL_VLM_MODEL = "llava"
        const val DEFAULT_LIVE_INTERVAL_SECONDS = 3.0f
        const val MIN_LIVE_INTERVAL_SECONDS = 1.5f
        const val MAX_LIVE_INTERVAL_SECONDS = 8.0f
    }
}

data class VisionRuntimeState(
    val visorInstalled: Boolean = true,
    val visorConnection: VisorConnectionState = VisorConnectionState.DISCONNECTED,
    val visorVersion: String? = null,
    val connectionError: String? = null,
    val glasses: GlassesSnapshot? = null,
    val grantedScopes: Set<Scope> = emptySet(),
    val visorAssistantListening: Boolean = false,
    val visorAssistantListeningStart: String? = null,
    val supportsListeningTopic: Boolean = false,
    val isServiceRunning: Boolean = false,
    val activeOperation: ActiveOperation = ActiveOperation.IDLE,
    val isLiveRunning: Boolean = false,
    val liveFrameCount: Int = 0,
    val liveAnalysisCount: Int = 0,
    val smartSkippedFrames: Int = 0,
    val voiceTranslateActive: Boolean = false,
    val livePausedReason: String? = null,
    val audioOutputDeviceName: String? = null,
    val activeLiveAudioRoute: String? = null,
    val glassesCaptureAudioEnabled: Boolean? = null,
    val captureAudioFeedback: String? = null,
    val captureAudioFeedbackIsError: Boolean = false,
    val geminiLiveState: GeminiLiveState = GeminiLiveState.Idle,
    val geminiLiveTranscript: GeminiLiveTranscript? = null,
    val geminiLiveStats: GeminiLiveStats = GeminiLiveStats(),
    val memoryCount: Int = 0,
    val recentMemories: List<VisualMemoryEntry> = emptyList(),
    val lastAnnouncement: String = "",
    val lastAnnouncementSource: AnalysisSource? = null,
    val lastAnnouncementBackend: String? = null,
    val lastAnnouncementTimeMs: Long? = null,
    val announcementSeq: Long = 0L,
    val history: List<VisionHistoryEntry> = emptyList(),
) {
    val missingCoreScopes: Set<Scope>
        get() = CORE_SCOPES - grantedScopes

    val missingOptionalScopes: Set<Scope>
        get() = OPTIONAL_SCOPES - grantedScopes

    val missingScopes: Set<Scope>
        get() = REQUIRED_SCOPES - grantedScopes

    val isGeminiLiveActive: Boolean
        get() = geminiLiveState !is GeminiLiveState.Idle && geminiLiveState !is GeminiLiveState.Error

    val isBusyCapture: Boolean
        get() = activeOperation == ActiveOperation.CAPTURING_PHOTO ||
            activeOperation == ActiveOperation.ANALYZING_OCR ||
            activeOperation == ActiveOperation.ANALYZING_VLM ||
            activeOperation == ActiveOperation.TRANSLATING

    companion object {
        val CORE_SCOPES: Set<Scope> = linkedSetOf(
            Scope.CAMERA,
            Scope.INPUTS,
            Scope.VOICE,
            Scope.STATE,
        )

        val OPTIONAL_SCOPES: Set<Scope> = linkedSetOf(
            Scope.MOTION,
            Scope.ASSISTANT,
            Scope.MICROPHONE,
            Scope.SETTINGS,
            Scope.LISTENING,
        )

        val REQUIRED_SCOPES: Set<Scope> = linkedSetOf<Scope>().apply {
            addAll(CORE_SCOPES)
            addAll(OPTIONAL_SCOPES)
        }
    }
}
