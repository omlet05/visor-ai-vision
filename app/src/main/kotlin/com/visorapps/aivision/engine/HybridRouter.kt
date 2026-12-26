package com.visorapps.aivision.engine

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.visorapps.aivision.R
import com.visorapps.aivision.domain.AiCoreFailureException
import com.visorapps.aivision.domain.AiCoreState
import com.visorapps.aivision.domain.AppSettingsStore
import com.visorapps.aivision.domain.ChatRequest
import com.visorapps.aivision.domain.CompletionResult
import com.visorapps.aivision.domain.InferenceStats
import com.visorapps.aivision.domain.NoBackendAvailableException
import com.visorapps.aivision.domain.RoutingPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow

/**
 * Policy-driven hybrid router bridging Android AICore (Gemini Nano) and in-process LiteRT-LM.
 * Shared directly in-process by VisionAnalyzer, Voice AI replies, Quick Test, and the Ktor
 * OpenAI-compatible HTTP server (`127.0.0.1:8765/v1`).
 */
class HybridRouter(
    context: Context,
    private val settingsStore: AppSettingsStore,
    private val aiCoreEngine: AiCoreEngine,
    private val liteRtLmEngine: LiteRtLmEngine,
) {
    private val appContext = context.applicationContext

    private val _lastStats = MutableStateFlow<InferenceStats?>(null)
    val lastStats: StateFlow<InferenceStats?> = _lastStats.asStateFlow()

    private val _isScreenLocked = MutableStateFlow(!aiCoreEngine.isScreenUnlockedAndInteractive())
    val isScreenLocked: StateFlow<Boolean> = _isScreenLocked.asStateFlow()

    fun refreshScreenState(): Boolean {
        val locked = !aiCoreEngine.isScreenUnlockedAndInteractive()
        _isScreenLocked.value = locked
        return locked
    }

    fun effectivePolicyFor(requestedModel: String?): RoutingPolicy = when (requestedModel?.trim()?.lowercase()) {
        MODEL_ID_AICORE -> RoutingPolicy.AICORE_ONLY
        MODEL_ID_LITERTLM -> RoutingPolicy.LOCAL_ONLY
        else -> settingsStore.current.routingPolicy
    }

    /** Streams text deltas according to the active [RoutingPolicy] and optional per-request model override. */
    fun streamCompletion(request: ChatRequest): Flow<String> = flow {
        val policy = effectivePolicyFor(request.requestedModel)
        when (policy) {
            RoutingPolicy.LOCAL_ONLY -> runLiteRt(request, fallbackReason = null, onCompleted = null)
            RoutingPolicy.AICORE_ONLY -> runAiCoreStrict(request, onCompleted = null)
            RoutingPolicy.AUTO_AICORE_THEN_LOCAL -> runAutoHybrid(request, onCompleted = null)
        }
    }

    /** Non-streaming completion helper for OpenAI `stream=false` callers. */
    suspend fun complete(request: ChatRequest): String = completeWithMetadata(request).text

    /**
     * Non-streaming in-process completion returning both text and exact backend telemetry
     * (used by [com.visorapps.aivision.vision.VisionAnalyzer] and VDK voice replies).
     */
    suspend fun completeWithMetadata(request: ChatRequest): CompletionResult {
        val sb = StringBuilder()
        var recordedStats: InferenceStats? = null
        val nonStreaming = request.copy(stream = false)
        val policy = effectivePolicyFor(nonStreaming.requestedModel)

        val collector = FlowCollector<String> { chunk -> sb.append(chunk) }
        val onDone: (InferenceStats) -> Unit = { stats -> recordedStats = stats }

        when (policy) {
            RoutingPolicy.LOCAL_ONLY -> collector.runLiteRt(nonStreaming, fallbackReason = null, onCompleted = onDone)
            RoutingPolicy.AICORE_ONLY -> collector.runAiCoreStrict(nonStreaming, onCompleted = onDone)
            RoutingPolicy.AUTO_AICORE_THEN_LOCAL -> collector.runAutoHybrid(nonStreaming, onCompleted = onDone)
        }

        val stats = recordedStats
        return CompletionResult(
            text = sb.toString(),
            backendLabel = stats?.backendLabel ?: "Hybrid AI",
            latencyMs = stats?.latencyMs ?: 0L,
            fallbackReason = stats?.fallbackReason,
        )
    }

    private suspend fun FlowCollector<String>.runAiCoreStrict(
        request: ChatRequest,
        onCompleted: ((InferenceStats) -> Unit)?,
    ) {
        val started = SystemClock.elapsedRealtime()
        var chars = 0
        try {
            aiCoreEngine.generateStream(request).collect { chunk ->
                chars += chunk.length
                emit(chunk)
            }
            val stats = recordStats(
                backendLabel = aiCoreBackendLabel(),
                startedElapsedMs = started,
                outputChars = chars,
                fallbackReason = null,
            )
            onCompleted?.invoke(stats)
        } catch (e: CancellationException) {
            throw e
        } catch (e: AiCoreFailureException) {
            throw NoBackendAvailableException(
                e.message ?: appContext.getString(R.string.error_aicore_unavailable),
                cause = e,
            )
        }
    }

    private suspend fun FlowCollector<String>.runLiteRt(
        request: ChatRequest,
        fallbackReason: String?,
        onCompleted: ((InferenceStats) -> Unit)?,
    ) {
        val started = SystemClock.elapsedRealtime()
        var chars = 0
        liteRtLmEngine.generateStream(request).collect { chunk ->
            chars += chunk.length
            emit(chunk)
        }
        val modelName = liteRtLmEngine.loadedModelName ?: "local"
        val stats = recordStats(
            backendLabel = "LiteRT-LM ($modelName)",
            startedElapsedMs = started,
            outputChars = chars,
            fallbackReason = fallbackReason,
        )
        onCompleted?.invoke(stats)
    }

    private suspend fun FlowCollector<String>.runAutoHybrid(
        request: ChatRequest,
        onCompleted: ((InferenceStats) -> Unit)?,
    ) {
        val locked = refreshScreenState()
        if (locked) {
            val reason = appContext.getString(R.string.reason_screen_locked)
            Log.i(TAG, "Fast fallback: $reason")
            fallbackToLiteRtOrThrow(
                request = request,
                fallbackReason = reason,
                primaryFailureMessage = appContext.getString(R.string.error_aicore_locked),
                onCompleted = onCompleted,
            )
            return
        }

        var aiCoreStatus = aiCoreEngine.state.value
        if (aiCoreStatus is AiCoreState.Checking) {
            aiCoreStatus = aiCoreEngine.checkStatus()
        }

        when (aiCoreStatus) {
            is AiCoreState.Ready -> {
                val started = SystemClock.elapsedRealtime()
                var chars = 0
                var emittedAny = false
                try {
                    aiCoreEngine.generateStream(request).collect { chunk ->
                        emittedAny = true
                        chars += chunk.length
                        emit(chunk)
                    }
                    val stats = recordStats(
                        backendLabel = aiCoreBackendLabel(),
                        startedElapsedMs = started,
                        outputChars = chars,
                        fallbackReason = null,
                    )
                    onCompleted?.invoke(stats)
                    return
                } catch (e: CancellationException) {
                    throw e
                } catch (e: AiCoreFailureException) {
                    if (emittedAny) throw e
                    val reason = mapFallbackReason(e.kind)
                    Log.i(TAG, "AICore fallback (${e.kind}): $reason")
                    fallbackToLiteRtOrThrow(
                        request = request,
                        fallbackReason = reason,
                        primaryFailureMessage = e.message,
                        onCompleted = onCompleted,
                    )
                }
            }
            is AiCoreState.Downloading -> {
                val reason = appContext.getString(R.string.reason_aicore_downloading)
                Log.i(TAG, "Fallback: $reason")
                fallbackToLiteRtOrThrow(
                    request = request,
                    fallbackReason = reason,
                    primaryFailureMessage = appContext.getString(R.string.aicore_status_downloading),
                    onCompleted = onCompleted,
                )
            }
            else -> {
                val reason = appContext.getString(R.string.reason_aicore_unavailable)
                Log.i(TAG, "Fallback: $reason")
                fallbackToLiteRtOrThrow(
                    request = request,
                    fallbackReason = reason,
                    primaryFailureMessage = appContext.getString(R.string.error_aicore_unavailable),
                    onCompleted = onCompleted,
                )
            }
        }
    }

    private suspend fun FlowCollector<String>.fallbackToLiteRtOrThrow(
        request: ChatRequest,
        fallbackReason: String,
        primaryFailureMessage: String?,
        onCompleted: ((InferenceStats) -> Unit)?,
    ) {
        if (!liteRtLmEngine.isReady) {
            val detail = primaryFailureMessage?.takeIf { it.isNotBlank() }
            val fallbackHint = appContext.getString(R.string.error_no_backend_ready)
            val fullMsg = if (detail != null) "$detail $fallbackHint" else fallbackHint
            throw NoBackendAvailableException(fullMsg, R.string.error_no_backend_ready)
        }
        runLiteRt(request, fallbackReason = fallbackReason, onCompleted = onCompleted)
    }

    private fun mapFallbackReason(kind: AiCoreFailureException.Kind): String = when (kind) {
        AiCoreFailureException.Kind.SCREEN_LOCKED -> appContext.getString(R.string.reason_screen_locked)
        AiCoreFailureException.Kind.BACKGROUND_USE_BLOCKED -> appContext.getString(R.string.reason_aicore_background_blocked)
        AiCoreFailureException.Kind.IMAGE_UNSUPPORTED -> appContext.getString(R.string.reason_aicore_image_unsupported)
        AiCoreFailureException.Kind.DOWNLOADING -> appContext.getString(R.string.reason_aicore_downloading)
        AiCoreFailureException.Kind.UNAVAILABLE,
        AiCoreFailureException.Kind.NOT_DOWNLOADED -> appContext.getString(R.string.reason_aicore_unavailable)
        AiCoreFailureException.Kind.OTHER -> appContext.getString(R.string.reason_aicore_error)
    }

    private fun aiCoreBackendLabel(): String {
        val modelName = (aiCoreEngine.state.value as? AiCoreState.Ready)?.modelName ?: "Gemini Nano"
        return "AICore ($modelName)"
    }

    private fun recordStats(
        backendLabel: String,
        startedElapsedMs: Long,
        outputChars: Int,
        fallbackReason: String?,
    ): InferenceStats {
        val latencyMs = (SystemClock.elapsedRealtime() - startedElapsedMs).coerceAtLeast(1L)
        val cps = (outputChars.toDouble() * 1000.0) / latencyMs.toDouble()
        val stats = InferenceStats(
            backendLabel = backendLabel,
            latencyMs = latencyMs,
            outputChars = outputChars,
            charsPerSecond = cps,
            fallbackReason = fallbackReason,
        )
        _lastStats.value = stats
        return stats
    }

    companion object {
        private const val TAG = "HybridRouter"

        const val MODEL_ID_HYBRID = "visor-hybrid"
        const val MODEL_ID_AICORE = "aicore-gemini-nano"
        const val MODEL_ID_LITERTLM = "litertlm-local"
    }
}
