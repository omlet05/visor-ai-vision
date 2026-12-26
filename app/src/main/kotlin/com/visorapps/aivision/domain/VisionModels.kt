package com.visorapps.aivision.domain

import com.macedonga.visor.kit.protocol.InputAction
import com.macedonga.visor.kit.protocol.InputSource
import com.macedonga.visor.kit.protocol.Link
import com.macedonga.visor.kit.protocol.Scope

enum class PhotoAnalysisMode {
    DESCRIBE_SCENE,
    READ_TEXT,
}

enum class LiveAnalysisMode {
    /** 100% on-device offline ML Kit OCR. */
    OCR,

    /** Direct in-process Hybrid VLM (AICore -> LiteRT-LM) with automatic offline OCR fallback. */
    HYBRID_VLM,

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
    LIVE_STARTING,
    LIVE_RUNNING,
}

enum class AnalysisSource {
    OCR_PHOTO,
    VLM_PHOTO,
    OCR_LIVE,
    VLM_LIVE,
    LIVE_PHOTO,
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
    val liveMode: LiveAnalysisMode = LiveAnalysisMode.OCR,
    val liveIntervalSeconds: Float = DEFAULT_LIVE_INTERVAL_SECONDS,
    val hdOcrVlmFallback: Boolean = true,
    val phoneTtsFallback: Boolean = true,
    val alwaysSpeakOnPhone: Boolean = false,
    val hapticFeedback: Boolean = true,
    val glassesGesturesEnabled: Boolean = true,
    val photoGesture: GestureTrigger = GestureTrigger.TOUCHPAD_TRIPLE_TAP,
    val liveGesture: GestureTrigger = GestureTrigger.TOUCHPAD_PALM_HOLD,
    val defaultPhotoMode: PhotoAnalysisMode = PhotoAnalysisMode.DESCRIBE_SCENE,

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
    val isServiceRunning: Boolean = false,
    val activeOperation: ActiveOperation = ActiveOperation.IDLE,
    val isLiveRunning: Boolean = false,
    val liveFrameCount: Int = 0,
    val liveAnalysisCount: Int = 0,
    val lastAnnouncement: String = "",
    val lastAnnouncementSource: AnalysisSource? = null,
    val lastAnnouncementBackend: String? = null,
    val lastAnnouncementTimeMs: Long? = null,
    val announcementSeq: Long = 0L,
    val history: List<VisionHistoryEntry> = emptyList(),
) {
    val missingScopes: Set<Scope>
        get() = REQUIRED_SCOPES - grantedScopes

    val isBusyCapture: Boolean
        get() = activeOperation == ActiveOperation.CAPTURING_PHOTO ||
            activeOperation == ActiveOperation.ANALYZING_OCR ||
            activeOperation == ActiveOperation.ANALYZING_VLM

    companion object {
        val REQUIRED_SCOPES: Set<Scope> = linkedSetOf(
            Scope.CAMERA,
            Scope.INPUTS,
            Scope.VOICE,
            Scope.STATE,
        )
    }
}
