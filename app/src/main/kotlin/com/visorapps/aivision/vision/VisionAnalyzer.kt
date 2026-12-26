package com.visorapps.aivision.vision

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import com.visorapps.aivision.R
import com.visorapps.aivision.domain.ActiveOperation
import com.visorapps.aivision.domain.AnalysisSource
import com.visorapps.aivision.domain.AppSettingsStore
import com.visorapps.aivision.domain.ChatMessage
import com.visorapps.aivision.domain.ChatRequest
import com.visorapps.aivision.domain.ChatRole
import com.visorapps.aivision.domain.ImageUtils
import com.visorapps.aivision.domain.LiveAnalysisMode
import com.visorapps.aivision.domain.NoBackendAvailableException
import com.visorapps.aivision.domain.PhotoAnalysisMode
import com.visorapps.aivision.engine.HybridRouter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

sealed interface HdVisionOutcome {
    data class Spoken(
        val text: String,
        val source: AnalysisSource,
        val backendLabel: String,
        val isError: Boolean = false,
    ) : HdVisionOutcome
}

data class LiveFrameOutcome(
    val text: String? = null,
    val source: AnalysisSource = AnalysisSource.OCR_LIVE,
    val backendLabel: String? = null,
    val vlmFallbackTriggered: Boolean = false,
)

/**
 * Unified Vision analyzer executing Built-in Hybrid VLM **directly in-process** via [HybridRouter]
 * (zero HTTP/JSON/base64 overhead!) with seamless fallback to 100% offline ML Kit OCR,
 * plus optional routing to an external OpenAI-compatible VLM server when configured.
 */
class VisionAnalyzer(
    context: Context,
    private val settingsStore: AppSettingsStore,
    private val hybridRouter: HybridRouter,
    private val ocrEngine: OnDeviceOcrEngine,
    private val externalVlmClient: ExternalVlmClient,
) {
    private val appContext = context.applicationContext

    suspend fun analyzeHdPhoto(
        bitmap: Bitmap,
        mode: PhotoAnalysisMode,
        fromLivePhoto: Boolean,
        isVoiceTriggered: Boolean,
        onStageChanged: (ActiveOperation) -> Unit,
    ): HdVisionOutcome = when (mode) {
        PhotoAnalysisMode.READ_TEXT -> analyzeHdReadText(bitmap, fromLivePhoto, isVoiceTriggered, onStageChanged)
        PhotoAnalysisMode.DESCRIBE_SCENE -> analyzeHdScene(bitmap, fromLivePhoto, isVoiceTriggered, onStageChanged)
    }

    private suspend fun analyzeHdReadText(
        bitmap: Bitmap,
        fromLivePhoto: Boolean,
        isVoiceTriggered: Boolean,
        onStageChanged: (ActiveOperation) -> Unit,
    ): HdVisionOutcome {
        val settings = settingsStore.current
        onStageChanged(ActiveOperation.ANALYZING_OCR)

        val ocr = ocrEngine.recognizeBitmap(bitmap)
        if (ocr.hasText) {
            val source = if (fromLivePhoto) AnalysisSource.LIVE_PHOTO else AnalysisSource.OCR_PHOTO
            return HdVisionOutcome.Spoken(
                text = ocr.text,
                source = source,
                backendLabel = OnDeviceOcrEngine.BACKEND_LABEL,
            )
        }

        if (settings.hdOcrVlmFallback) {
            onStageChanged(ActiveOperation.ANALYZING_VLM)
            val jpeg = withContext(Dispatchers.Default) {
                ImageUtils.compressToJpeg(bitmap, maxDimension = HD_VLM_MAX_DIM, quality = HD_JPEG_QUALITY)
            }
            val timeoutMs = if (isVoiceTriggered) VOICE_VLM_TIMEOUT_MS else HD_VLM_TIMEOUT_MS
            val vlm = runVlm(
                jpegBytes = jpeg,
                mode = VlmPromptMode.READ_TEXT,
                ocrContext = null,
                useExternal = settings.useExternalVlmOverride,
                timeoutMs = timeoutMs,
            )
            if (vlm is InternalVlmCall.Success && vlm.text.isNotBlank()) {
                val source = if (fromLivePhoto) AnalysisSource.LIVE_PHOTO else AnalysisSource.VLM_PHOTO
                return HdVisionOutcome.Spoken(
                    text = vlm.text,
                    source = source,
                    backendLabel = vlm.backendLabel,
                )
            }
        }

        return HdVisionOutcome.Spoken(
            text = appContext.getString(R.string.spoken_no_text_detected),
            source = AnalysisSource.OCR_PHOTO,
            backendLabel = OnDeviceOcrEngine.BACKEND_LABEL,
        )
    }

    private suspend fun analyzeHdScene(
        bitmap: Bitmap,
        fromLivePhoto: Boolean,
        isVoiceTriggered: Boolean,
        onStageChanged: (ActiveOperation) -> Unit,
    ): HdVisionOutcome {
        val settings = settingsStore.current

        // Fast offline OCR first (<150ms): enriches VLM prompt AND provides instant offline fallback.
        onStageChanged(ActiveOperation.ANALYZING_OCR)
        val ocr = ocrEngine.recognizeBitmap(bitmap)

        onStageChanged(ActiveOperation.ANALYZING_VLM)
        val jpeg = withContext(Dispatchers.Default) {
            ImageUtils.compressToJpeg(bitmap, maxDimension = HD_VLM_MAX_DIM, quality = HD_JPEG_QUALITY)
        }
        val timeoutMs = if (isVoiceTriggered) VOICE_VLM_TIMEOUT_MS else HD_VLM_TIMEOUT_MS
        val vlm = runVlm(
            jpegBytes = jpeg,
            mode = VlmPromptMode.DESCRIBE_SCENE,
            ocrContext = ocr.text.takeIf { it.isNotBlank() },
            useExternal = settings.useExternalVlmOverride,
            timeoutMs = timeoutMs,
        )

        val photoSource = if (fromLivePhoto) AnalysisSource.LIVE_PHOTO else AnalysisSource.VLM_PHOTO
        return when (vlm) {
            is InternalVlmCall.Success -> HdVisionOutcome.Spoken(
                text = vlm.text,
                source = photoSource,
                backendLabel = vlm.backendLabel,
            )
            is InternalVlmCall.Unavailable -> {
                if (ocr.hasText) {
                    HdVisionOutcome.Spoken(
                        text = appContext.getString(R.string.spoken_vlm_unavailable_ocr_fallback, ocr.text),
                        source = AnalysisSource.OCR_PHOTO,
                        backendLabel = OnDeviceOcrEngine.BACKEND_LABEL,
                    )
                } else {
                    HdVisionOutcome.Spoken(
                        text = vlm.reason.takeIf { it.isNotBlank() }
                            ?: appContext.getString(R.string.spoken_vlm_unavailable_no_text),
                        source = AnalysisSource.SYSTEM,
                        backendLabel = "System",
                        isError = true,
                    )
                }
            }
            is InternalVlmCall.Error -> {
                if (ocr.hasText) {
                    HdVisionOutcome.Spoken(
                        text = appContext.getString(R.string.spoken_vlm_error_ocr_fallback, ocr.text),
                        source = AnalysisSource.OCR_PHOTO,
                        backendLabel = OnDeviceOcrEngine.BACKEND_LABEL,
                    )
                } else {
                    HdVisionOutcome.Spoken(
                        text = appContext.getString(R.string.spoken_vlm_error_no_text, vlm.reason),
                        source = AnalysisSource.SYSTEM,
                        backendLabel = "System",
                        isError = true,
                    )
                }
            }
        }
    }

    suspend fun analyzeLiveFrame(frame: CapturedYuvFrame): LiveFrameOutcome {
        val settings = settingsStore.current
        return when (settings.liveMode) {
            LiveAnalysisMode.OCR -> {
                val ocr = ocrEngine.recognizeNv21(frame.nv21, frame.width, frame.height)
                if (ocr.hasText) {
                    LiveFrameOutcome(
                        text = ocr.text,
                        source = AnalysisSource.OCR_LIVE,
                        backendLabel = OnDeviceOcrEngine.BACKEND_LABEL,
                    )
                } else {
                    LiveFrameOutcome()
                }
            }

            LiveAnalysisMode.HYBRID_VLM,
            LiveAnalysisMode.EXTERNAL_VLM,
            -> {
                val useExternal = settings.liveMode == LiveAnalysisMode.EXTERNAL_VLM
                val jpeg = withContext(Dispatchers.Default) {
                    YuvFrameConverter.toJpeg(
                        frame = frame,
                        maxDimension = LIVE_VLM_MAX_DIM,
                        quality = LIVE_JPEG_QUALITY,
                    )
                }
                val vlm = runVlm(
                    jpegBytes = jpeg,
                    mode = VlmPromptMode.LIVE_GUIDANCE,
                    ocrContext = null,
                    useExternal = useExternal,
                    timeoutMs = LIVE_VLM_TIMEOUT_MS,
                )
                when (vlm) {
                    is InternalVlmCall.Success -> LiveFrameOutcome(
                        text = vlm.text.takeIf { it.isNotBlank() },
                        source = AnalysisSource.VLM_LIVE,
                        backendLabel = vlm.backendLabel,
                        vlmFallbackTriggered = false,
                    )
                    is InternalVlmCall.Unavailable,
                    is InternalVlmCall.Error,
                    -> {
                        // Seamless offline ML Kit OCR fallback so wearer still gets instant guidance.
                        val ocr = ocrEngine.recognizeNv21(frame.nv21, frame.width, frame.height)
                        LiveFrameOutcome(
                            text = ocr.text.takeIf { it.isNotBlank() },
                            source = AnalysisSource.OCR_LIVE,
                            backendLabel = if (ocr.hasText) OnDeviceOcrEngine.BACKEND_LABEL else null,
                            vlmFallbackTriggered = true,
                        )
                    }
                }
            }
        }
    }

    private suspend fun runVlm(
        jpegBytes: ByteArray,
        mode: VlmPromptMode,
        ocrContext: String?,
        useExternal: Boolean,
        timeoutMs: Long,
    ): InternalVlmCall {
        if (useExternal) {
            val settings = settingsStore.current
            val result = externalVlmClient.analyze(
                jpegBytes = jpegBytes,
                mode = mode,
                baseUrl = settings.externalVlmBaseUrl,
                model = settings.externalVlmModel,
                apiKey = settingsStore.loadExternalApiKey(),
                ocrContext = ocrContext,
                readTimeoutMs = timeoutMs.toInt(),
            )
            return when (result) {
                is ExternalVlmResult.Success -> InternalVlmCall.Success(
                    text = result.text,
                    backendLabel = "External VLM (${settings.externalVlmModel})",
                )
                is ExternalVlmResult.Unreachable -> InternalVlmCall.Unavailable(
                    appContext.getString(R.string.spoken_vlm_unavailable_no_text),
                )
                is ExternalVlmResult.HttpError -> InternalVlmCall.Error(result.reason)
                is ExternalVlmResult.ParseError -> InternalVlmCall.Error(result.reason)
            }
        }

        // Direct in-process Hybrid VLM call (AICore when unlocked -> LiteRT-LM fallback, zero HTTP overhead!)
        val isFrench = VisionPrompts.isFrenchLocale()
        val request = ChatRequest(
            messages = listOf(
                ChatMessage(
                    role = ChatRole.USER,
                    text = VisionPrompts.userPrompt(mode, ocrContext, isFrench),
                ),
            ),
            systemPrompt = VisionPrompts.systemPrompt(mode, isFrench),
            images = listOf(jpegBytes),
            stream = false,
            maxTokens = VisionPrompts.maxTokensFor(mode),
            temperature = 0.2f,
        )

        return try {
            val result = withTimeoutOrNull(timeoutMs) {
                hybridRouter.completeWithMetadata(request)
            }
            if (result == null) {
                InternalVlmCall.Unavailable(appContext.getString(R.string.spoken_local_ai_timeout))
            } else {
                val cleaned = VisionPrompts.cleanForSpeech(result.text)
                if (cleaned.isBlank()) {
                    InternalVlmCall.Error("Empty response")
                } else {
                    InternalVlmCall.Success(
                        text = cleaned,
                        backendLabel = result.backendLabel,
                    )
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: NoBackendAvailableException) {
            InternalVlmCall.Unavailable(
                e.message?.takeIf { it.isNotBlank() }
                    ?: appContext.getString(R.string.spoken_vlm_unavailable_no_text),
            )
        } catch (e: Exception) {
            Log.w(TAG, "In-process Hybrid VLM failed: ${e.javaClass.simpleName}")
            InternalVlmCall.Error(e.message?.take(120) ?: e.javaClass.simpleName)
        }
    }

    private sealed interface InternalVlmCall {
        data class Success(val text: String, val backendLabel: String) : InternalVlmCall
        data class Unavailable(val reason: String) : InternalVlmCall
        data class Error(val reason: String) : InternalVlmCall
    }

    private companion object {
        const val TAG = "VisionAnalyzer"
        const val HD_VLM_MAX_DIM = 1024
        const val HD_JPEG_QUALITY = 82
        const val LIVE_VLM_MAX_DIM = 640
        const val LIVE_JPEG_QUALITY = 75

        const val HD_VLM_TIMEOUT_MS = 28_000L
        const val VOICE_VLM_TIMEOUT_MS = 14_000L
        const val LIVE_VLM_TIMEOUT_MS = 9_000L
    }
}
