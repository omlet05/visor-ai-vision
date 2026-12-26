package com.visorapps.aivision.engine

import android.content.Context
import android.util.Log
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.ModelInfo
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.ThinkingConfig
import com.visorapps.aivision.R
import com.visorapps.aivision.domain.ChatMessage
import com.visorapps.aivision.domain.ChatRequest
import com.visorapps.aivision.domain.ChatRole
import com.visorapps.aivision.domain.ImageUtils
import com.visorapps.aivision.domain.LiteRtState
import com.visorapps.aivision.domain.NoBackendAvailableException
import com.visorapps.aivision.domain.PreferredBackend
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * In-process LiteRT-LM inference engine.
 * Runs 100% locally inside the app / ForegroundService even while the phone screen is OFF and LOCKED.
 * Automatically falls back from GPU to CPU if GPU delegate initialization fails.
 */
class LiteRtLmEngine(context: Context) : AutoCloseable {

    private val appContext = context.applicationContext
    private val cacheDir = File(appContext.cacheDir, "litertlm_cache")

    private val mutex = Mutex()

    private data class LoadedEngine(
        val engine: Engine,
        val fileName: String,
        val activeBackend: String,
        val supportsVision: Boolean,
        val maxContextTokens: Int?,
    )

    @Volatile
    private var loaded: LoadedEngine? = null

    private val _state = MutableStateFlow<LiteRtState>(LiteRtState.Idle)
    val state: StateFlow<LiteRtState> = _state.asStateFlow()

    val isReady: Boolean
        get() = loaded != null && _state.value is LiteRtState.Ready

    val loadedModelName: String?
        get() = loaded?.fileName

    /** Reads `.litertlm` metadata without initializing weights. */
    fun probeModelMetadata(modelFile: File): Pair<Boolean?, Int?> = runCatching {
        ModelInfo.from(modelFile.absolutePath).use { info ->
            val vision = info.inputModalities().vision
            val ctx = info.maxContextTokens().takeIf { it > 0 }
            vision to ctx
        }
    }.getOrElse { null to null }

    suspend fun loadModel(modelFile: File, preferredBackend: PreferredBackend): Result<Unit> =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                if (!modelFile.exists() || !modelFile.isFile || modelFile.length() <= 0L) {
                    val msg = "Model file not found: ${modelFile.name}"
                    _state.value = LiteRtState.Error(modelFile.name, msg)
                    return@withLock Result.failure(IllegalArgumentException(msg))
                }

                unloadLocked()

                val (probedVision, maxContextTokens) = probeModelMetadata(modelFile)
                val enableVision = probedVision == true
                if (!cacheDir.exists()) cacheDir.mkdirs()

                val attempts: List<Pair<String, EngineConfig>> = when (preferredBackend) {
                    PreferredBackend.GPU -> buildList {
                        add(
                            "GPU" to EngineConfig(
                                modelPath = modelFile.absolutePath,
                                backend = Backend.GPU(),
                                visionBackend = if (enableVision) Backend.GPU() else null,
                                cacheDir = cacheDir.absolutePath,
                            ),
                        )
                        if (enableVision) {
                            add(
                                "GPU+CPU vision" to EngineConfig(
                                    modelPath = modelFile.absolutePath,
                                    backend = Backend.GPU(),
                                    visionBackend = Backend.CPU(),
                                    cacheDir = cacheDir.absolutePath,
                                ),
                            )
                        }
                        add(
                            "CPU (fallback)" to EngineConfig(
                                modelPath = modelFile.absolutePath,
                                backend = Backend.CPU(),
                                visionBackend = if (enableVision) Backend.CPU() else null,
                                cacheDir = cacheDir.absolutePath,
                            ),
                        )
                    }
                    PreferredBackend.CPU -> listOf(
                        "CPU" to EngineConfig(
                            modelPath = modelFile.absolutePath,
                            backend = Backend.CPU(),
                            visionBackend = if (enableVision) Backend.CPU() else null,
                            cacheDir = cacheDir.absolutePath,
                        ),
                    )
                }

                var lastError: Throwable? = null
                for ((backendLabel, config) in attempts) {
                    _state.value = LiteRtState.Loading(modelFile.name, backendLabel)
                    var candidate: Engine? = null
                    try {
                        candidate = Engine(config)
                        candidate.initialize()
                        val ready = LoadedEngine(
                            engine = candidate,
                            fileName = modelFile.name,
                            activeBackend = backendLabel,
                            supportsVision = enableVision,
                            maxContextTokens = maxContextTokens,
                        )
                        loaded = ready
                        _state.value = LiteRtState.Ready(
                            modelFileName = ready.fileName,
                            activeBackend = ready.activeBackend,
                            supportsVision = ready.supportsVision,
                            maxContextTokens = ready.maxContextTokens,
                        )
                        Log.i(TAG, "Loaded ${ready.fileName} on ${ready.activeBackend} (vision=${ready.supportsVision})")
                        return@withLock Result.success(Unit)
                    } catch (e: CancellationException) {
                        runCatching { candidate?.close() }
                        _state.value = LiteRtState.Idle
                        throw e
                    } catch (e: Throwable) {
                        Log.w(TAG, "LiteRT-LM init failed on $backendLabel: ${e.message}")
                        runCatching { candidate?.close() }
                        lastError = e
                    }
                }

                val errMsg = lastError?.message?.takeIf { it.isNotBlank() } ?: "Failed to initialize LiteRT-LM engine"
                _state.value = LiteRtState.Error(modelFile.name, errMsg)
                Result.failure(lastError ?: IllegalStateException(errMsg))
            }
        }

    suspend fun unloadModel() = withContext(Dispatchers.IO) {
        mutex.withLock {
            unloadLocked()
        }
    }

    private fun unloadLocked() {
        val current = loaded
        loaded = null
        if (current != null) {
            runCatching { current.engine.close() }
        }
        _state.value = LiteRtState.Idle
    }

    /**
     * Streams completion deltas from the loaded LiteRT-LM model inside a fresh stateless [Conversation].
     * Supports both text-only and multimodal (`Content.ImageBytes` + `Content.Text`) turns.
     */
    fun generateStream(request: ChatRequest): Flow<String> = flow {
        mutex.withLock {
            val current = loaded ?: throw NoBackendAvailableException(
                message = appContext.getString(R.string.error_litert_not_loaded),
                reasonResId = R.string.error_litert_not_loaded,
            )

            if (request.hasAnyImages() && !current.supportsVision) {
                throw NoBackendAvailableException(
                    message = appContext.getString(R.string.error_vision_not_supported_model, current.fileName),
                )
            }

            val systemPrompt = buildSystemPrompt(request)
            val nonSystemMessages = request.messages.filter { it.role != ChatRole.SYSTEM }

            val (historyMessages, activeUserContents) = buildConversationInputs(
                messages = nonSystemMessages,
                extraRootImages = request.images,
            )

            val samplerConfig = SamplerConfig(
                topK = DEFAULT_TOP_K,
                topP = DEFAULT_TOP_P,
                temperature = (request.temperature?.toDouble() ?: DEFAULT_TEMPERATURE).coerceIn(0.0, 2.0),
            )

            val conversationConfig = ConversationConfig(
                systemInstruction = systemPrompt.takeIf { it.isNotBlank() }?.let { Contents.of(it) },
                initialMessages = historyMessages,
                samplerConfig = samplerConfig,
                maxOutputToken = request.maxTokens.coerceIn(1, 4096),
                thinkingConfig = ThinkingConfig(enableThinking = false),
            )

            var conversation: Conversation? = null
            var completedNormally = false
            try {
                conversation = current.engine.createConversation(conversationConfig)
                conversation.sendMessageAsync(activeUserContents).collect { message ->
                    val chunkText = extractText(message)
                    if (chunkText.isNotEmpty()) {
                        emit(chunkText)
                    }
                }
                completedNormally = true
            } finally {
                if (!completedNormally) {
                    runCatching { conversation?.cancelProcess() }
                }
                runCatching { conversation?.close() }
            }
        }
    }.flowOn(Dispatchers.IO)

    private fun buildSystemPrompt(request: ChatRequest): String {
        val fromMessages = request.messages
            .filter { it.role == ChatRole.SYSTEM && it.text.isNotBlank() }
            .joinToString("\n\n") { it.text.trim() }
        return listOfNotNull(
            request.systemPrompt?.trim()?.takeIf { it.isNotEmpty() },
            fromMessages.takeIf { it.isNotEmpty() },
        ).joinToString("\n\n")
    }

    private fun buildConversationInputs(
        messages: List<ChatMessage>,
        extraRootImages: List<ByteArray>,
    ): Pair<List<Message>, Contents> {
        if (messages.isEmpty()) {
            val parts = buildList<Content> {
                extraRootImages.forEach { raw ->
                    ImageUtils.normalizeToJpegBytes(raw)?.let { add(Content.ImageBytes(it)) }
                }
                add(Content.Text("Hello"))
            }
            return emptyList<Message>() to Contents.of(parts)
        }

        val lastIsUser = messages.last().role == ChatRole.USER
        val historySlice = if (lastIsUser) messages.dropLast(1) else messages
        val finalTurn = if (lastIsUser) messages.last() else ChatMessage(ChatRole.USER, "Continue.")

        val initialMessages = historySlice.map { msg ->
            val contents = toContents(msg.text, msg.images)
            when (msg.role) {
                ChatRole.ASSISTANT -> Message.model(contents)
                ChatRole.USER, ChatRole.SYSTEM -> Message.user(contents)
            }
        }

        val combinedFinalImages = buildList {
            addAll(extraRootImages)
            addAll(finalTurn.images)
        }
        val activeContents = toContents(finalTurn.text, combinedFinalImages)
        return initialMessages to activeContents
    }

    private fun toContents(text: String, images: List<ByteArray>): Contents {
        val parts = buildList<Content> {
            images.forEach { raw ->
                ImageUtils.normalizeToJpegBytes(raw)?.let { jpeg ->
                    add(Content.ImageBytes(jpeg))
                }
            }
            if (text.isNotEmpty() || isEmpty()) {
                add(Content.Text(text))
            }
        }
        return Contents.of(parts)
    }

    private fun extractText(message: Message): String =
        message.contents.contents
            .filterIsInstance<Content.Text>()
            .joinToString(separator = "") { it.text }

    override fun close() {
        val current = loaded
        loaded = null
        if (current != null) {
            runCatching { current.engine.close() }
        }
        _state.value = LiteRtState.Idle
    }

    private companion object {
        const val TAG = "LiteRtLmEngine"
        const val DEFAULT_TOP_K = 40
        const val DEFAULT_TOP_P = 0.95
        const val DEFAULT_TEMPERATURE = 0.7
    }
}
