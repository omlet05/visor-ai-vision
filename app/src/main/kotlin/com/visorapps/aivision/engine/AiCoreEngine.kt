@file:OptIn(ExperimentalGenAiApi::class)

package com.visorapps.aivision.engine

import android.app.KeyguardManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import android.os.PowerManager
import android.util.Log
import com.google.mlkit.genai.common.DownloadStatus
import com.google.mlkit.genai.common.ExperimentalGenAiApi
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.common.GenAiException
import com.google.mlkit.genai.prompt.Content
import com.google.mlkit.genai.prompt.Feature
import com.google.mlkit.genai.prompt.GenerateContentRequest
import com.google.mlkit.genai.prompt.Generation
import com.google.mlkit.genai.prompt.GenerativeModel
import com.google.mlkit.genai.prompt.ImagePart
import com.google.mlkit.genai.prompt.SystemInstruction
import com.google.mlkit.genai.prompt.TextPart
import com.visorapps.aivision.R
import com.visorapps.aivision.domain.AiCoreFailureException
import com.visorapps.aivision.domain.AiCoreState
import com.visorapps.aivision.domain.ChatMessage
import com.visorapps.aivision.domain.ChatRequest
import com.visorapps.aivision.domain.ChatRole
import com.visorapps.aivision.domain.ImageUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Android AICore / Gemini Nano inference engine backed by ML Kit GenAI Prompt API.
 * Includes a zero-latency screen-lock/interactive guard so lockscreen turns fall back immediately.
 */
class AiCoreEngine(context: Context) : AutoCloseable {

    private val appContext = context.applicationContext
    private val keyguardManager = appContext.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
    private val powerManager = appContext.getSystemService(Context.POWER_SERVICE) as PowerManager

    private val clientLock = Any()
    private var model: GenerativeModel? = null
    private val inferMutex = Mutex()
    private val downloadScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var downloadJob: Job? = null

    private data class Capabilities(
        val systemPrompt: Boolean,
        val tokenLimit: Int,
    )

    @Volatile
    private var capabilities: Capabilities? = null

    private val _state = MutableStateFlow<AiCoreState>(AiCoreState.Checking)
    val state: StateFlow<AiCoreState> = _state.asStateFlow()

    private fun client(): GenerativeModel = synchronized(clientLock) {
        model ?: Generation.getClient().also { model = it }
    }

    fun isAiCoreInstalled(): Boolean = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            appContext.packageManager.getPackageInfo(
                AICORE_PACKAGE,
                PackageManager.PackageInfoFlags.of(0),
            )
        } else {
            @Suppress("DEPRECATION")
            appContext.packageManager.getPackageInfo(AICORE_PACKAGE, 0)
        }
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    } catch (_: Exception) {
        true
    }

    /** Fast zero-IPC pre-check: AICore requires an unlocked, interactive foreground context. */
    fun isScreenUnlockedAndInteractive(): Boolean =
        !keyguardManager.isKeyguardLocked && powerManager.isInteractive

    suspend fun checkStatus(): AiCoreState = withContext(Dispatchers.IO) {
        if (!isAiCoreInstalled()) {
            capabilities = null
            return@withContext AiCoreState.Unsupported.also { _state.value = it }
        }
        if (synchronized(clientLock) { downloadJob?.isActive == true }) {
            return@withContext _state.value
        }
        if (_state.value !is AiCoreState.Ready && _state.value !is AiCoreState.Downloadable) {
            _state.value = AiCoreState.Checking
        }
        queryAvailability()
    }

    private suspend fun queryAvailability(): AiCoreState {
        val next = try {
            val m = client()
            when (m.checkStatus()) {
                FeatureStatus.AVAILABLE -> {
                    val name = runCatching { m.getBaseModelName().trim() }
                        .getOrNull()
                        .orEmpty()
                        .ifEmpty { DEFAULT_NAME }
                    AiCoreState.Ready(name)
                }
                FeatureStatus.DOWNLOADABLE -> AiCoreState.Downloadable
                FeatureStatus.DOWNLOADING ->
                    (_state.value as? AiCoreState.Downloading) ?: AiCoreState.Downloading(0L, null)
                FeatureStatus.UNAVAILABLE -> AiCoreState.Unsupported
                else -> AiCoreState.Unsupported
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: GenAiException) {
            if (e.isUnsupportedDevice) AiCoreState.Unsupported
            else AiCoreState.Unavailable(friendlyError(e))
        } catch (e: Exception) {
            Log.w(TAG, "AICore status check failed: ${e.javaClass.simpleName}")
            AiCoreState.Unsupported
        }
        if (next !is AiCoreState.Ready) capabilities = null
        _state.value = next
        return next
    }

    fun startDownload(): Job {
        if (!isAiCoreInstalled()) {
            _state.value = AiCoreState.Unsupported
            return downloadScope.launch {}
        }
        return synchronized(clientLock) {
            downloadJob?.takeIf { it.isActive }
                ?: downloadScope.launch { runDownload() }.also { downloadJob = it }
        }
    }

    private suspend fun runDownload() {
        try {
            var totalBytes: Long? = null
            var failed = false
            _state.value = AiCoreState.Downloading(0L, null)
            client().download().collect { event ->
                when (event) {
                    is DownloadStatus.DownloadStarted -> {
                        totalBytes = event.bytesToDownload.takeIf { it > 0L }
                        _state.value = AiCoreState.Downloading(0L, totalBytes)
                    }
                    is DownloadStatus.DownloadProgress -> {
                        _state.value = AiCoreState.Downloading(
                            downloadedBytes = event.totalBytesDownloaded.coerceAtLeast(0L),
                            totalBytes = totalBytes,
                        )
                    }
                    is DownloadStatus.DownloadCompleted -> Unit
                    is DownloadStatus.DownloadFailed -> {
                        failed = true
                        _state.value = if (event.e.isUnsupportedDevice) {
                            AiCoreState.Unsupported
                        } else {
                            AiCoreState.Unavailable(friendlyError(event.e))
                        }
                    }
                }
            }
            if (!failed) {
                capabilities = null
                queryAvailability()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: GenAiException) {
            _state.value = if (e.isUnsupportedDevice) {
                AiCoreState.Unsupported
            } else {
                AiCoreState.Unavailable(friendlyError(e))
            }
        } catch (e: Exception) {
            _state.value = AiCoreState.Unavailable(
                e.message?.takeIf { it.isNotBlank() } ?: "Download failed",
            )
        }
    }

    /**
     * Generates text from Gemini Nano as a cold [Flow] of text deltas.
     * Throws typed [AiCoreFailureException] so [HybridRouter] can transparently fall back.
     */
    fun generateStream(request: ChatRequest): Flow<String> = flow {
        if (!isScreenUnlockedAndInteractive()) {
            throw AiCoreFailureException(
                kind = AiCoreFailureException.Kind.SCREEN_LOCKED,
                message = appContext.getString(R.string.error_aicore_locked),
            )
        }
        if (!isAiCoreInstalled()) {
            _state.value = AiCoreState.Unsupported
            throw AiCoreFailureException(
                kind = AiCoreFailureException.Kind.UNAVAILABLE,
                message = appContext.getString(R.string.error_aicore_unavailable),
            )
        }

        inferMutex.withLock {
            val m = client()
            val featureStatus = try {
                m.checkStatus()
            } catch (e: CancellationException) {
                throw e
            } catch (e: GenAiException) {
                if (e.isUnsupportedDevice) _state.value = AiCoreState.Unsupported
                throw classifyException(e, hasImages = request.hasAnyImages())
            } catch (e: Exception) {
                throw AiCoreFailureException(
                    kind = AiCoreFailureException.Kind.OTHER,
                    message = e.message ?: "AICore error",
                    cause = e,
                )
            }

            when (featureStatus) {
                FeatureStatus.AVAILABLE -> {
                    if (_state.value !is AiCoreState.Ready) {
                        val name = runCatching { m.getBaseModelName().trim() }
                            .getOrNull()
                            .orEmpty()
                            .ifEmpty { DEFAULT_NAME }
                        _state.value = AiCoreState.Ready(name)
                    }
                }
                FeatureStatus.DOWNLOADABLE -> {
                    _state.value = AiCoreState.Downloadable
                    throw AiCoreFailureException(
                        kind = AiCoreFailureException.Kind.NOT_DOWNLOADED,
                        message = appContext.getString(R.string.error_aicore_not_downloaded),
                    )
                }
                FeatureStatus.DOWNLOADING -> {
                    if (_state.value !is AiCoreState.Downloading) {
                        _state.value = AiCoreState.Downloading(0L, null)
                    }
                    throw AiCoreFailureException(
                        kind = AiCoreFailureException.Kind.DOWNLOADING,
                        message = appContext.getString(R.string.aicore_status_downloading),
                    )
                }
                else -> {
                    _state.value = AiCoreState.Unsupported
                    throw AiCoreFailureException(
                        kind = AiCoreFailureException.Kind.UNAVAILABLE,
                        message = appContext.getString(R.string.error_aicore_unavailable),
                    )
                }
            }

            val caps = capabilities ?: probeCapabilities(m).also { capabilities = it }
            executeRequest(m, caps, request) { chunk -> emit(chunk) }
        }
    }.flowOn(Dispatchers.IO)

    private suspend fun probeCapabilities(m: GenerativeModel): Capabilities {
        val features = runCatching { m.getAvailableFeatures() }.getOrDefault(emptyList())
        val systemPrompt = Feature.SYSTEM_PROMPT in features
        val tokenLimit = runCatching { m.getTokenLimit() }.getOrDefault(0)
        return Capabilities(systemPrompt = systemPrompt, tokenLimit = tokenLimit)
    }

    private suspend fun executeRequest(
        m: GenerativeModel,
        caps: Capabilities,
        request: ChatRequest,
        onChunk: suspend (String) -> Unit,
    ) {
        val decodedBitmaps = ArrayList<Bitmap>()
        try {
            val combinedSystem = buildSystemPrompt(request)
            val nonSystemMessages = request.messages.filter { it.role != ChatRole.SYSTEM }
            val extraRootImages = request.images.mapNotNull { bytes ->
                ImageUtils.decodeRescaledBitmap(bytes)?.also(decodedBitmaps::add)
            }

            val perMessageBitmaps: List<Pair<ChatMessage, List<Bitmap>>> = nonSystemMessages.map { msg ->
                val bmps = msg.images.mapNotNull { bytes ->
                    ImageUtils.decodeRescaledBitmap(bytes)?.also(decodedBitmaps::add)
                }
                msg to bmps
            }

            var trimmedHistory = perMessageBitmaps
            val hasImages = extraRootImages.isNotEmpty() || perMessageBitmaps.any { it.second.isNotEmpty() }

            fun buildGenAiRequest(): GenerateContentRequest {
                val contents = buildContents(
                    turns = trimmedHistory,
                    extraImages = extraRootImages,
                    systemText = combinedSystem,
                    inlineSystem = !caps.systemPrompt,
                )
                return GenerateContentRequest.Builder(contents).apply {
                    if (caps.systemPrompt && combinedSystem.isNotBlank()) {
                        systemInstruction = SystemInstruction(combinedSystem)
                    }
                    maxOutputTokens = request.maxTokens.coerceIn(1, 2048)
                    request.temperature?.let { temperature = it.coerceIn(0f, 1f) }
                    enableThinking = false
                }.build()
            }

            while (caps.tokenLimit > 0 && trimmedHistory.size > 1) {
                val tokenCount = try {
                    m.countTokens(buildGenAiRequest()).totalTokens
                } catch (e: CancellationException) {
                    throw e
                } catch (e: GenAiException) {
                    if (e.isTooLarge) {
                        trimmedHistory = trimmedHistory.drop(1)
                        continue
                    }
                    break
                } catch (_: Exception) {
                    break
                }
                if (tokenCount <= caps.tokenLimit) break
                trimmedHistory = trimmedHistory.drop(1)
            }

            while (true) {
                var emittedAny = false
                try {
                    val genRequest = buildGenAiRequest()
                    if (request.stream) {
                        m.generateContentStream(genRequest).collect { chunk ->
                            val text = chunk.candidates.firstOrNull()?.text.orEmpty()
                            if (text.isNotEmpty()) {
                                emittedAny = true
                                onChunk(text)
                            }
                        }
                    } else {
                        val response = m.generateContent(genRequest)
                        val text = response.candidates.firstOrNull()?.text.orEmpty()
                        if (text.isNotEmpty()) {
                            emittedAny = true
                            onChunk(text)
                        }
                    }
                    return
                } catch (e: CancellationException) {
                    throw e
                } catch (e: GenAiException) {
                    if (!emittedAny && e.isTooLarge && trimmedHistory.size > 1) {
                        trimmedHistory = trimmedHistory.drop(1)
                        continue
                    }
                    if (e.isUnsupportedDevice && !hasImages) {
                        _state.value = AiCoreState.Unsupported
                    }
                    throw classifyException(e, hasImages = hasImages)
                }
            }
        } finally {
            decodedBitmaps.forEach { bmp ->
                if (!bmp.isRecycled) bmp.recycle()
            }
        }
    }

    private fun buildSystemPrompt(request: ChatRequest): String {
        val fromMessages = request.messages
            .filter { it.role == ChatRole.SYSTEM && it.text.isNotBlank() }
            .joinToString("\n\n") { it.text.trim() }
        return listOfNotNull(
            request.systemPrompt?.trim()?.takeIf { it.isNotEmpty() },
            fromMessages.takeIf { it.isNotEmpty() },
        ).joinToString("\n\n")
    }

    private fun buildContents(
        turns: List<Pair<ChatMessage, List<Bitmap>>>,
        extraImages: List<Bitmap>,
        systemText: String,
        inlineSystem: Boolean,
    ): List<Content> = buildList {
        var systemPrefix = if (inlineSystem && systemText.isNotBlank()) {
            "Instructions: $systemText\n\n"
        } else {
            ""
        }

        if (turns.isEmpty()) {
            val single = Content.Builder().role(Content.Role.USER)
            extraImages.forEach { single.addPart(ImagePart(it)) }
            single.addPart(TextPart(systemPrefix.ifBlank { "Hello" }))
            add(single.build())
            return@buildList
        }

        turns.forEachIndexed { index, (msg, bitmaps) ->
            val role = when (msg.role) {
                ChatRole.ASSISTANT -> Content.Role.MODEL
                ChatRole.USER, ChatRole.SYSTEM -> Content.Role.USER
            }
            val builder = Content.Builder().role(role)
            if (index == turns.lastIndex && role == Content.Role.USER) {
                extraImages.forEach { builder.addPart(ImagePart(it)) }
            }
            bitmaps.forEach { builder.addPart(ImagePart(it)) }

            val textPayload = if (role == Content.Role.USER && systemPrefix.isNotEmpty()) {
                val combined = systemPrefix + msg.text
                systemPrefix = ""
                combined
            } else {
                msg.text
            }
            if (textPayload.isNotEmpty() || (bitmaps.isEmpty() && extraImages.isEmpty())) {
                builder.addPart(TextPart(textPayload))
            }
            add(builder.build())
        }
    }

    private fun classifyException(e: GenAiException, hasImages: Boolean): Exception {
        if (e.errorCode == GenAiException.ErrorCode.CANCELLED) {
            return CancellationException("AICore request cancelled", e)
        }
        val msgLower = e.message.orEmpty().lowercase()
        val kind = when {
            e.errorCode == GenAiException.ErrorCode.BACKGROUND_USE_BLOCKED ||
                "background" in msgLower ||
                "foreground" in msgLower -> AiCoreFailureException.Kind.BACKGROUND_USE_BLOCKED
            e.errorCode == GenAiException.ErrorCode.INVALID_INPUT_IMAGE ||
                (hasImages && e.errorCode == GenAiException.ErrorCode.NOT_SUPPORTED) ->
                AiCoreFailureException.Kind.IMAGE_UNSUPPORTED
            e.isUnsupportedDevice -> AiCoreFailureException.Kind.UNAVAILABLE
            else -> AiCoreFailureException.Kind.OTHER
        }
        return AiCoreFailureException(kind = kind, message = friendlyError(e), cause = e)
    }

    override fun close() {
        capabilities = null
        val (job, m) = synchronized(clientLock) {
            downloadJob.also { downloadJob = null } to model.also { model = null }
        }
        job?.cancel()
        downloadScope.cancel()
        runCatching { m?.close() }
    }

    private companion object {
        const val TAG = "AiCoreEngine"
        const val AICORE_PACKAGE = "com.google.android.aicore"
        const val DEFAULT_NAME = "Gemini Nano"

        val GenAiException.isUnsupportedDevice: Boolean
            get() = errorCode == GenAiException.ErrorCode.NOT_AVAILABLE ||
                errorCode == GenAiException.ErrorCode.FEATURE_NOT_FOUND ||
                errorCode == GenAiException.ErrorCode.AICORE_INCOMPATIBLE ||
                errorCode == GenAiException.ErrorCode.NOT_SUPPORTED

        val GenAiException.isTooLarge: Boolean
            get() = errorCode == GenAiException.ErrorCode.REQUEST_TOO_LARGE ||
                errorCode == GenAiException.ErrorCode.MAX_TURNS_EXCEEDED

        fun friendlyError(e: GenAiException): String = when (e.errorCode) {
            GenAiException.ErrorCode.NOT_AVAILABLE,
            GenAiException.ErrorCode.FEATURE_NOT_FOUND,
            GenAiException.ErrorCode.AICORE_INCOMPATIBLE -> "AICore is not available on this device."
            GenAiException.ErrorCode.NOT_SUPPORTED -> "This request is not supported by Gemini Nano on this device."
            GenAiException.ErrorCode.BUSY -> "Gemini Nano is busy. Try again shortly."
            GenAiException.ErrorCode.REQUEST_TOO_LARGE,
            GenAiException.ErrorCode.MAX_TURNS_EXCEEDED -> "Prompt exceeds Gemini Nano context window."
            GenAiException.ErrorCode.PER_APP_BATTERY_USE_QUOTA_EXCEEDED -> "Gemini Nano battery quota reached."
            GenAiException.ErrorCode.BACKGROUND_USE_BLOCKED -> "Android blocked AICore in the background."
            GenAiException.ErrorCode.NOT_ENOUGH_DISK_SPACE -> "Not enough free storage to download Gemini Nano."
            GenAiException.ErrorCode.NEEDS_SYSTEM_UPDATE -> "Update AICore or Android in system settings."
            GenAiException.ErrorCode.INVALID_INPUT_IMAGE -> "Gemini Nano could not read the image."
            else -> e.message?.takeIf { it.isNotBlank() } ?: "Gemini Nano error (${e.errorCode})."
        }
    }
}
