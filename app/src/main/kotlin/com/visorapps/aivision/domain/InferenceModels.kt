package com.visorapps.aivision.domain

import androidx.annotation.StringRes

enum class ChatRole {
    SYSTEM,
    USER,
    ASSISTANT,
}

data class ChatMessage(
    val role: ChatRole,
    val text: String,
    val images: List<ByteArray> = emptyList(),
)

data class ChatRequest(
    val messages: List<ChatMessage>,
    val systemPrompt: String? = null,
    val images: List<ByteArray> = emptyList(),
    val stream: Boolean = false,
    val maxTokens: Int = 512,
    val temperature: Float? = null,
    val requestedModel: String? = null,
) {
    fun hasAnyImages(): Boolean =
        images.isNotEmpty() || messages.any { it.images.isNotEmpty() }
}

data class CompletionResult(
    val text: String,
    val backendLabel: String,
    val latencyMs: Long,
    val fallbackReason: String? = null,
)

enum class RoutingPolicy(val wireName: String) {
    AUTO_AICORE_THEN_LOCAL("auto"),
    LOCAL_ONLY("local_only"),
    AICORE_ONLY("aicore_only");

    companion object {
        fun fromWireName(name: String?): RoutingPolicy =
            entries.firstOrNull { it.wireName == name } ?: AUTO_AICORE_THEN_LOCAL
    }
}

enum class PreferredBackend(val wireName: String) {
    GPU("gpu"),
    CPU("cpu");

    companion object {
        fun fromWireName(name: String?): PreferredBackend =
            entries.firstOrNull { it.wireName == name } ?: GPU
    }
}

data class InferenceStats(
    val backendLabel: String,
    val latencyMs: Long,
    val outputChars: Int,
    val charsPerSecond: Double,
    val fallbackReason: String? = null,
    val timestampMs: Long = System.currentTimeMillis(),
)

sealed interface AiCoreState {
    data object Checking : AiCoreState
    data class Ready(val modelName: String) : AiCoreState
    data object Downloadable : AiCoreState
    data class Downloading(val downloadedBytes: Long, val totalBytes: Long?) : AiCoreState {
        val progressPercent: Int?
            get() = totalBytes?.takeIf { it > 0L }?.let {
                ((downloadedBytes * 100L) / it).toInt().coerceIn(0, 100)
            }
    }
    data object Unsupported : AiCoreState
    data class Unavailable(val reason: String) : AiCoreState
}

sealed interface LiteRtState {
    data object Idle : LiteRtState
    data class Loading(val modelFileName: String, val backendLabel: String) : LiteRtState
    data class Ready(
        val modelFileName: String,
        val activeBackend: String,
        val supportsVision: Boolean,
        val maxContextTokens: Int?,
    ) : LiteRtState
    data class Error(val modelFileName: String?, val message: String) : LiteRtState
}

sealed interface ServerState {
    data object Stopped : ServerState
    data class Starting(val port: Int) : ServerState
    data class Running(val host: String, val port: Int) : ServerState {
        val baseUrl: String get() = "http://$host:$port/v1"
    }
    data class Error(val message: String) : ServerState
}

data class ModelFileEntry(
    val fileName: String,
    val sizeBytes: Long,
    val supportsVision: Boolean?,
    val maxContextTokens: Int?,
)

data class ModelPreset(
    val id: String,
    val displayName: String,
    val fileName: String,
    val url: String,
    val approximateSizeLabel: String,
    val supportsVision: Boolean,
    val requiresHfToken: Boolean,
)

sealed interface TransferState {
    data object Idle : TransferState
    data class Importing(
        val fileName: String,
        val bytesCopied: Long,
        val totalBytes: Long?,
    ) : TransferState
    data class Downloading(
        val fileName: String,
        val bytesDownloaded: Long,
        val totalBytes: Long?,
    ) : TransferState
    data class Error(val message: String) : TransferState
}

/** Raised when inference cannot run on any configured backend. */
class NoBackendAvailableException(
    message: String,
    @param:StringRes val reasonResId: Int? = null,
    cause: Throwable? = null,
) : IllegalStateException(message, cause)

/** Classified failure from AICore so HybridRouter decides whether fallback applies. */
class AiCoreFailureException(
    val kind: Kind,
    message: String,
    cause: Throwable? = null,
) : IllegalStateException(message, cause) {
    enum class Kind {
        SCREEN_LOCKED,
        BACKGROUND_USE_BLOCKED,
        UNAVAILABLE,
        NOT_DOWNLOADED,
        DOWNLOADING,
        IMAGE_UNSUPPORTED,
        OTHER,
    }
}
