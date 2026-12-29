package com.visorapps.aivision.vision

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import com.visorapps.aivision.R
import com.visorapps.aivision.astra.LiveTranslator
import com.visorapps.aivision.astra.TargetLanguage
import com.visorapps.aivision.astra.VisualMemoryStore
import com.visorapps.aivision.astra.chunkIntoSpokenSentences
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
        val alreadySpokenViaStreaming: Boolean = false,
    ) : HdVisionOutcome
}

data class LiveFrameOutcome(
    val text: String? = null,
    val source: AnalysisSource = AnalysisSource.OCR_LIVE,
    val backendLabel: String? = null,
    val vlmFallbackTriggered: Boolean = false,
    val alreadySpokenViaStreaming: Boolean = false,
)

/**
 * Unified Vision analyzer executing Built-in Hybrid VLM **directly in-process** via [HybridRouter]
 * (zero HTTP/JSON/base64 overhead!) with streaming sentence delivery, offline ML Kit OCR,
 * live sign translation, and automatic episodic [VisualMemoryStore] recording.
 */
class VisionAnalyzer(
    context: Context,
    private val settingsStore: AppSettingsStore,
    private val hybridRouter: HybridRouter,
    private val ocrEngine: OnDeviceOcrEngine,
    private val externalVlmClient: ExternalVlmClient,
    private val visualMemoryStore: VisualMemoryStore,
    private val liveTranslator: LiveTranslator,
) {
    private val appContext = context.applicationContext

    suspend fun analyzeHdPhoto(
        bitmap: Bitmap,
        mode: PhotoAnalysisMode,
        fromLivePhoto: Boolean,
        isVoiceTriggered: Boolean,
        targetLanguageOverride: TargetLanguage? = null,
        onStageChanged: (ActiveOperation) -> Unit,
        onStreamSentence: (suspend (String) -> Unit)? = null,
    ): HdVisionOutcome = when (mode) {
        PhotoAnalysisMode.READ_TEXT -> analyzeHdReadText(bitmap, fromLivePhoto, isVoiceTriggered, onStageChanged)
        PhotoAnalysisMode.TRANSLATE_TEXT -> translatePhoto(
            bitmap = bitmap,
            targetLanguage = targetLanguageOverride ?: settingsStore.current.targetLanguage,
            fromLivePhoto = fromLivePhoto,
            onStageChanged = onStageChanged,
        )
        PhotoAnalysisMode.DESCRIBE_SCENE -> analyzeHdScene(
            bitmap = bitmap,
            fromLivePhoto = fromLivePhoto,
            isVoiceTriggered = isVoiceTriggered,
            onStageChanged = onStageChanged,
            onStreamSentence = onStreamSentence,
        )
    }

    suspend fun translatePhoto(
        bitmap: Bitmap,
        targetLanguage: TargetLanguage,
        fromLivePhoto: Boolean,
        onStageChanged: (ActiveOperation) -> Unit,
    ): HdVisionOutcome {
        val settings = settingsStore.current
        onStageChanged(ActiveOperation.ANALYZING_OCR)
        val ocr = ocrEngine.recognizeBitmap(bitmap)

        var sourceText = ocr.text
        if (sourceText.isBlank() && settings.hdOcrVlmFallback) {
            onStageChanged(ActiveOperation.ANALYZING_VLM)
            val jpeg = withContext(Dispatchers.Default) {
                ImageUtils.compressToJpeg(bitmap, maxDimension = HD_VLM_MAX_DIM, quality = HD_JPEG_QUALITY)
            }
            val vlmRead = runVlm(
                jpegBytes = jpeg,
                mode = VlmPromptMode.READ_TEXT,
                ocrContext = null,
                useExternal = settings.useExternalVlmOverride,
                timeoutMs = HD_VLM_TIMEOUT_MS,
            )
            if (vlmRead is InternalVlmCall.Success) {
                sourceText = vlmRead.text
            }
        }

        if (sourceText.isBlank()) {
            return HdVisionOutcome.Spoken(
                text = appContext.getString(R.string.spoken_no_text_detected),
                source = AnalysisSource.OCR_PHOTO,
                backendLabel = OnDeviceOcrEngine.BACKEND_LABEL,
            )
        }

        onStageChanged(ActiveOperation.TRANSLATING)
        val translated = liveTranslator.translateOcrText(sourceText, targetLanguage, hybridRouter)
        val source = if (fromLivePhoto) AnalysisSource.LIVE_PHOTO else AnalysisSource.TRANSLATE_PHOTO

        return if (translated != null) {
            visualMemoryStore.record(
                description = translated.translatedText,
                ocrText = sourceText,
                mode = "TRANSLATE_PHOTO",
                backendLabel = translated.backendLabel,
            )
            HdVisionOutcome.Spoken(
                text = translated.translatedText,
                source = source,
                backendLabel = translated.backendLabel,
            )
        } else {
            // Text was already in target language or no LLM backend ready — still speak detected text cleanly.
            visualMemoryStore.record(
                description = sourceText,
                ocrText = sourceText,
                mode = "OCR_PHOTO",
                backendLabel = OnDeviceOcrEngine.BACKEND_LABEL,
            )
            HdVisionOutcome.Spoken(
                text = sourceText,
                source = AnalysisSource.OCR_PHOTO,
                backendLabel = OnDeviceOcrEngine.BACKEND_LABEL,
            )
        }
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
            visualMemoryStore.record(
                description = ocr.text,
                ocrText = ocr.text,
                mode = "OCR_PHOTO",
                backendLabel = OnDeviceOcrEngine.BACKEND_LABEL,
            )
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
                visualMemoryStore.record(
                    description = vlm.text,
                    ocrText = vlm.text,
                    mode = "VLM_OCR",
                    backendLabel = vlm.backendLabel,
                )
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
        onStreamSentence: (suspend (String) -> Unit)?,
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
        val photoSource = if (fromLivePhoto) AnalysisSource.LIVE_PHOTO else AnalysisSource.VLM_PHOTO

        // Streaming sentence-by-sentence path for low time-to-first-word when using Built-in Hybrid AI!
        val canStream = onStreamSentence != null &&
            settings.streamingSentenceSpeech &&
            !settings.useExternalVlmOverride &&
            !isVoiceTriggered

        if (canStream) {
            val streamOutcome = runInProcessStreamingVlm(
                jpegBytes = jpeg,
                mode = VlmPromptMode.DESCRIBE_SCENE,
                ocrContext = ocr.text.takeIf { it.isNotBlank() },
                timeoutMs = timeoutMs,
                onSentence = onStreamSentence,
            )
            when (streamOutcome) {
                is StreamingVlmCall.Success -> {
                    visualMemoryStore.record(
                        description = streamOutcome.fullText,
                        ocrText = ocr.text.takeIf { it.isNotBlank() },
                        mode = "HD_PHOTO",
                        backendLabel = streamOutcome.backendLabel,
                    )
                    return HdVisionOutcome.Spoken(
                        text = streamOutcome.fullText,
                        source = photoSource,
                        backendLabel = streamOutcome.backendLabel,
                        alreadySpokenViaStreaming = true,
                    )
                }
                is StreamingVlmCall.Unavailable -> {
                    return buildSceneFallback(ocr, streamOutcome.reason, isUnavailable = true)
                }
                is StreamingVlmCall.Error -> {
                    return buildSceneFallback(ocr, streamOutcome.reason, isUnavailable = false)
                }
            }
        }

        val vlm = runVlm(
            jpegBytes = jpeg,
            mode = VlmPromptMode.DESCRIBE_SCENE,
            ocrContext = ocr.text.takeIf { it.isNotBlank() },
            useExternal = settings.useExternalVlmOverride,
            timeoutMs = timeoutMs,
        )

        return when (vlm) {
            is InternalVlmCall.Success -> {
                visualMemoryStore.record(
                    description = vlm.text,
                    ocrText = ocr.text.takeIf { it.isNotBlank() },
                    mode = "HD_PHOTO",
                    backendLabel = vlm.backendLabel,
                )
                HdVisionOutcome.Spoken(
                    text = vlm.text,
                    source = photoSource,
                    backendLabel = vlm.backendLabel,
                )
            }
            is InternalVlmCall.Unavailable -> buildSceneFallback(ocr, vlm.reason, isUnavailable = true)
            is InternalVlmCall.Error -> buildSceneFallback(ocr, vlm.reason, isUnavailable = false)
        }
    }

    private fun buildSceneFallback(
        ocr: OcrResult,
        reason: String,
        isUnavailable: Boolean,
    ): HdVisionOutcome {
        if (ocr.hasText) {
            visualMemoryStore.record(
                description = ocr.text,
                ocrText = ocr.text,
                mode = "OCR_PHOTO",
                backendLabel = OnDeviceOcrEngine.BACKEND_LABEL,
            )
            val resId = if (isUnavailable) {
                R.string.spoken_vlm_unavailable_ocr_fallback
            } else {
                R.string.spoken_vlm_error_ocr_fallback
            }
            return HdVisionOutcome.Spoken(
                text = appContext.getString(resId, ocr.text),
                source = AnalysisSource.OCR_PHOTO,
                backendLabel = OnDeviceOcrEngine.BACKEND_LABEL,
            )
        }
        val msg = if (isUnavailable) {
            reason.takeIf { it.isNotBlank() } ?: appContext.getString(R.string.spoken_vlm_unavailable_no_text)
        } else {
            appContext.getString(R.string.spoken_vlm_error_no_text, reason)
        }
        return HdVisionOutcome.Spoken(
            text = msg,
            source = AnalysisSource.SYSTEM,
            backendLabel = "System",
            isError = true,
        )
    }

    suspend fun analyzeLiveFrame(
        frame: CapturedYuvFrame,
        modeOverride: LiveAnalysisMode? = null,
    ): LiveFrameOutcome {
        val settings = settingsStore.current
        val effectiveMode = modeOverride ?: settings.liveMode
        return when (effectiveMode) {
            LiveAnalysisMode.OCR -> {
                val ocr = ocrEngine.recognizeNv21(frame.nv21, frame.width, frame.height)
                if (ocr.hasText) {
                    visualMemoryStore.record(
                        description = ocr.text,
                        ocrText = ocr.text,
                        mode = "LIVE_OCR",
                        backendLabel = OnDeviceOcrEngine.BACKEND_LABEL,
                    )
                    LiveFrameOutcome(
                        text = ocr.text,
                        source = AnalysisSource.OCR_LIVE,
                        backendLabel = OnDeviceOcrEngine.BACKEND_LABEL,
                    )
                } else {
                    LiveFrameOutcome()
                }
            }

            LiveAnalysisMode.LIVE_TRANSLATE_CAMERA -> {
                val ocr = ocrEngine.recognizeNv21(frame.nv21, frame.width, frame.height)
                if (!ocr.hasText) {
                    return LiveFrameOutcome()
                }
                val translated = liveTranslator.translateOcrText(
                    rawText = ocr.text,
                    target = settings.targetLanguage,
                    hybridRouter = hybridRouter,
                )
                if (translated != null) {
                    visualMemoryStore.record(
                        description = translated.translatedText,
                        ocrText = ocr.text,
                        mode = "LIVE_TRANSLATE",
                        backendLabel = translated.backendLabel,
                    )
                    LiveFrameOutcome(
                        text = translated.translatedText,
                        source = AnalysisSource.TRANSLATE_LIVE,
                        backendLabel = translated.backendLabel,
                    )
                } else {
                    LiveFrameOutcome()
                }
            }

            LiveAnalysisMode.HYBRID_VLM,
            LiveAnalysisMode.EXTERNAL_VLM,
            LiveAnalysisMode.GEMINI_LIVE,
            -> {
                val useExternal = effectiveMode == LiveAnalysisMode.EXTERNAL_VLM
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
                    is InternalVlmCall.Success -> {
                        val cleaned = vlm.text.takeIf { it.isNotBlank() }
                        if (cleaned != null) {
                            visualMemoryStore.record(
                                description = cleaned,
                                mode = "LIVE_VLM",
                                backendLabel = vlm.backendLabel,
                            )
                        }
                        LiveFrameOutcome(
                            text = cleaned,
                            source = AnalysisSource.VLM_LIVE,
                            backendLabel = vlm.backendLabel,
                            vlmFallbackTriggered = false,
                        )
                    }
                    is InternalVlmCall.Unavailable,
                    is InternalVlmCall.Error,
                    -> {
                        val ocr = ocrEngine.recognizeNv21(frame.nv21, frame.width, frame.height)
                        if (ocr.hasText) {
                            visualMemoryStore.record(
                                description = ocr.text,
                                ocrText = ocr.text,
                                mode = "LIVE_OCR",
                                backendLabel = OnDeviceOcrEngine.BACKEND_LABEL,
                            )
                        }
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

    private suspend fun runInProcessStreamingVlm(
        jpegBytes: ByteArray,
        mode: VlmPromptMode,
        ocrContext: String?,
        timeoutMs: Long,
        onSentence: suspend (String) -> Unit,
    ): StreamingVlmCall {
        val isFrench = settingsStore.current.appLanguage.isFrench()
        val request = ChatRequest(
            messages = listOf(
                ChatMessage(
                    role = ChatRole.USER,
                    text = VisionPrompts.userPrompt(mode, ocrContext, isFrench),
                ),
            ),
            systemPrompt = VisionPrompts.systemPrompt(mode, isFrench),
            images = listOf(jpegBytes),
            stream = true,
            maxTokens = VisionPrompts.maxTokensFor(mode),
            temperature = 0.2f,
        )

        val collected = StringBuilder()
        var spokeAny = false
        return try {
            val completed = withTimeoutOrNull(timeoutMs) {
                hybridRouter.streamCompletion(request)
                    .chunkIntoSpokenSentences()
                    .collect { sentence ->
                        val clean = sentence.trim()
                        if (clean.isNotEmpty()) {
                            if (collected.isNotEmpty()) collected.append(' ')
                            collected.append(clean)
                            spokeAny = true
                            onSentence(clean)
                        }
                    }
                true
            }
            val backend = hybridRouter.lastStats.value?.backendLabel ?: "Hybrid AI"
            val finalText = collected.toString().trim()
            if (finalText.isNotEmpty()) {
                StreamingVlmCall.Success(fullText = finalText, backendLabel = backend)
            } else if (completed == null) {
                StreamingVlmCall.Unavailable(appContext.getString(R.string.spoken_local_ai_timeout))
            } else {
                StreamingVlmCall.Error("Empty response")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: NoBackendAvailableException) {
            if (spokeAny && collected.isNotBlank()) {
                StreamingVlmCall.Success(
                    fullText = collected.toString().trim(),
                    backendLabel = hybridRouter.lastStats.value?.backendLabel ?: "Hybrid AI",
                )
            } else {
                StreamingVlmCall.Unavailable(
                    e.message?.takeIf { it.isNotBlank() }
                        ?: appContext.getString(R.string.spoken_vlm_unavailable_no_text),
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "Streaming Hybrid VLM failed: ${e.javaClass.simpleName}")
            if (spokeAny && collected.isNotBlank()) {
                StreamingVlmCall.Success(
                    fullText = collected.toString().trim(),
                    backendLabel = hybridRouter.lastStats.value?.backendLabel ?: "Hybrid AI",
                )
            } else {
                StreamingVlmCall.Error(e.message?.take(120) ?: e.javaClass.simpleName)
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
        val settings = settingsStore.current
        val isFrench = settings.appLanguage.isFrench()
        if (useExternal) {
            val result = externalVlmClient.analyze(
                jpegBytes = jpegBytes,
                mode = mode,
                baseUrl = settings.externalVlmBaseUrl,
                model = settings.externalVlmModel,
                apiKey = settingsStore.loadExternalApiKey(),
                ocrContext = ocrContext,
                readTimeoutMs = timeoutMs.toInt(),
                isFrench = isFrench,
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

    private sealed interface StreamingVlmCall {
        data class Success(val fullText: String, val backendLabel: String) : StreamingVlmCall
        data class Unavailable(val reason: String) : StreamingVlmCall
        data class Error(val reason: String) : StreamingVlmCall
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
