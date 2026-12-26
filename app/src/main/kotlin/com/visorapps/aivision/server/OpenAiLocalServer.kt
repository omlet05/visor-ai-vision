package com.visorapps.aivision.server

import android.util.Log
import com.visorapps.aivision.domain.AiCoreState
import com.visorapps.aivision.domain.AppSettings
import com.visorapps.aivision.domain.AppSettingsStore
import com.visorapps.aivision.domain.ChatRequest
import com.visorapps.aivision.domain.LiteRtState
import com.visorapps.aivision.domain.NoBackendAvailableException
import com.visorapps.aivision.domain.ServerState
import com.visorapps.aivision.engine.AiCoreEngine
import com.visorapps.aivision.engine.HybridRouter
import com.visorapps.aivision.engine.LiteRtLmEngine
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.cio.CIO
import io.ktor.server.cio.CIOApplicationEngine
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.receiveText
import io.ktor.server.response.header
import io.ktor.server.response.respondText
import io.ktor.server.response.respondTextWriter
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import java.util.UUID

/**
 * Local OpenAI-compatible HTTP server built on Ktor CIO.
 * Always binds strictly to `127.0.0.1` (loopback only) — never exposed on Wi-Fi or LAN.
 */
class OpenAiLocalServer(
    private val settingsStore: AppSettingsStore,
    private val aiCoreEngine: AiCoreEngine,
    private val liteRtLmEngine: LiteRtLmEngine,
    private val hybridRouter: HybridRouter,
) : AutoCloseable {

    private val lifecycleMutex = Mutex()
    private var server: EmbeddedServer<CIOApplicationEngine, CIOApplicationEngine.Configuration>? = null

    private val _state = MutableStateFlow<ServerState>(ServerState.Stopped)
    val state: StateFlow<ServerState> = _state.asStateFlow()

    val isRunning: Boolean
        get() = _state.value is ServerState.Running

    suspend fun start(port: Int = settingsStore.current.serverPort): Result<Unit> = withContext(Dispatchers.IO) {
        lifecycleMutex.withLock {
            val current = _state.value
            if (current is ServerState.Running && current.port == port && server != null) {
                return@withLock Result.success(Unit)
            }
            stopLocked()
            _state.value = ServerState.Starting(port)
            try {
                val created = embeddedServer(
                    factory = CIO,
                    port = port,
                    host = LOOPBACK_HOST,
                ) {
                    routing {
                        get("/health") { handleHealth(call, port) }
                        get("/v1/health") { handleHealth(call, port) }
                        get("/models") { handleModels(call) }
                        get("/v1/models") { handleModels(call) }
                        post("/chat/completions") { handleChatCompletions(call) }
                        post("/v1/chat/completions") { handleChatCompletions(call) }
                    }
                }
                created.start(wait = false)
                server = created
                _state.value = ServerState.Running(LOOPBACK_HOST, port)
                Log.i(TAG, "Started OpenAI local server on http://$LOOPBACK_HOST:$port/v1")
                Result.success(Unit)
            } catch (e: CancellationException) {
                _state.value = ServerState.Stopped
                throw e
            } catch (e: Throwable) {
                val msg = e.message?.takeIf { it.isNotBlank() } ?: "Failed to bind $LOOPBACK_HOST:$port"
                Log.e(TAG, "Failed to start server on $LOOPBACK_HOST:$port: ${e.javaClass.simpleName}")
                _state.value = ServerState.Error(msg)
                Result.failure(e)
            }
        }
    }

    suspend fun stop() = withContext(Dispatchers.IO) {
        lifecycleMutex.withLock {
            stopLocked()
        }
    }

    private fun stopLocked() {
        val existing = server
        server = null
        if (existing != null) {
            runCatching { existing.stop(gracePeriodMillis = 300L, timeoutMillis = 1_500L) }
        }
        _state.value = ServerState.Stopped
    }

    private suspend fun handleModels(call: ApplicationCall) {
        val response = ModelsListResponse(
            data = listOf(
                ModelDescriptor(id = HybridRouter.MODEL_ID_HYBRID, ownedBy = "visor-ai-vision"),
                ModelDescriptor(id = HybridRouter.MODEL_ID_AICORE, ownedBy = "google-aicore"),
                ModelDescriptor(id = HybridRouter.MODEL_ID_LITERTLM, ownedBy = "litert-lm"),
            ),
        )
        call.respondText(
            text = OpenAiJson.encodeToString(response),
            contentType = ContentType.Application.Json,
            status = HttpStatusCode.OK,
        )
    }

    private suspend fun handleHealth(call: ApplicationCall, port: Int) {
        val locked = hybridRouter.refreshScreenState()
        val aiCoreStatusLabel = when (val s = aiCoreEngine.state.value) {
            AiCoreState.Checking -> "checking"
            is AiCoreState.Ready -> "ready:${s.modelName}"
            AiCoreState.Downloadable -> "downloadable"
            is AiCoreState.Downloading -> "downloading:${s.progressPercent ?: 0}%"
            AiCoreState.Unsupported -> "unsupported"
            is AiCoreState.Unavailable -> "unavailable"
        }
        val (liteRtLabel, liteRtModel, liteRtVision) = when (val s = liteRtLmEngine.state.value) {
            LiteRtState.Idle -> Triple("idle", null, false)
            is LiteRtState.Loading -> Triple("loading", s.modelFileName, false)
            is LiteRtState.Ready -> Triple("ready:${s.activeBackend}", s.modelFileName, s.supportsVision)
            is LiteRtState.Error -> Triple("error", s.modelFileName, false)
        }
        val stats = hybridRouter.lastStats.value
        val health = HealthResponse(
            serverRunning = true,
            host = LOOPBACK_HOST,
            port = port,
            screenLocked = locked,
            routingPolicy = settingsStore.current.routingPolicy.wireName,
            aiCoreStatus = aiCoreStatusLabel,
            liteRtStatus = liteRtLabel,
            liteRtModel = liteRtModel,
            liteRtVision = liteRtVision,
            lastBackend = stats?.backendLabel,
            lastFallbackReason = stats?.fallbackReason,
            lastLatencyMs = stats?.latencyMs,
        )
        call.respondText(
            text = OpenAiJson.encodeToString(health),
            contentType = ContentType.Application.Json,
            status = HttpStatusCode.OK,
        )
    }

    private suspend fun handleChatCompletions(call: ApplicationCall) {
        val rawBody = try {
            call.receiveText()
        } catch (_: Exception) {
            respondOpenAiError(call, HttpStatusCode.BadRequest, "Failed to read request body", "invalid_request_error")
            return
        }

        val dto = try {
            OpenAiJson.decodeFromString<ChatCompletionRequestDto>(rawBody)
        } catch (_: SerializationException) {
            respondOpenAiError(call, HttpStatusCode.BadRequest, "Invalid JSON payload", "invalid_request_error")
            return
        } catch (_: IllegalArgumentException) {
            respondOpenAiError(call, HttpStatusCode.BadRequest, "Malformed request payload", "invalid_request_error")
            return
        }

        val domainRequest = dto.toDomainRequest()
        val responseModelId = dto.model?.takeIf { it.isNotBlank() } ?: HybridRouter.MODEL_ID_HYBRID
        val completionId = "chatcmpl-${UUID.randomUUID().toString().replace("-", "").take(24)}"
        val createdSec = System.currentTimeMillis() / 1000L

        if (domainRequest.stream) {
            handleStreamingCompletion(call, domainRequest, completionId, createdSec, responseModelId)
        } else {
            handleNonStreamingCompletion(call, domainRequest, completionId, createdSec, responseModelId)
        }
    }

    private suspend fun handleNonStreamingCompletion(
        call: ApplicationCall,
        domainRequest: ChatRequest,
        completionId: String,
        createdSec: Long,
        modelId: String,
    ) {
        try {
            val answer = hybridRouter.complete(domainRequest)
            val promptChars = domainRequest.messages.sumOf { it.text.length } + (domainRequest.systemPrompt?.length ?: 0)
            val estPromptTokens = (promptChars / 4).coerceAtLeast(1)
            val estCompletionTokens = (answer.length / 4).coerceAtLeast(1)
            val response = ChatCompletionResponseDto(
                id = completionId,
                created = createdSec,
                model = modelId,
                choices = listOf(
                    ChatChoiceDto(
                        index = 0,
                        message = AssistantMessageDto(role = "assistant", content = answer),
                        finishReason = "stop",
                    ),
                ),
                usage = UsageDto(
                    promptTokens = estPromptTokens,
                    completionTokens = estCompletionTokens,
                    totalTokens = estPromptTokens + estCompletionTokens,
                ),
            )
            call.respondText(
                text = OpenAiJson.encodeToString(response),
                contentType = ContentType.Application.Json,
                status = HttpStatusCode.OK,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: NoBackendAvailableException) {
            respondOpenAiError(
                call = call,
                status = HttpStatusCode.ServiceUnavailable,
                message = e.message ?: "No local AI backend available",
                type = "service_unavailable",
                code = "backend_unavailable",
            )
        } catch (e: Exception) {
            Log.e(TAG, "Chat completion failed: ${e.javaClass.simpleName}")
            respondOpenAiError(
                call = call,
                status = HttpStatusCode.InternalServerError,
                message = e.message ?: "Local inference failed",
                type = "server_error",
            )
        }
    }

    private suspend fun handleStreamingCompletion(
        call: ApplicationCall,
        domainRequest: ChatRequest,
        completionId: String,
        createdSec: Long,
        modelId: String,
    ) = coroutineScope {
        val events = Channel<StreamEvent>(capacity = Channel.BUFFERED)
        val producer = launch {
            try {
                hybridRouter.streamCompletion(domainRequest).collect { chunk ->
                    events.send(StreamEvent.Delta(chunk))
                }
                events.send(StreamEvent.Done)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                events.send(StreamEvent.Error(t))
            } finally {
                events.close()
            }
        }

        val firstEvent = events.receiveCatching().getOrNull() ?: StreamEvent.Done
        if (firstEvent is StreamEvent.Error) {
            producer.cancel()
            val err = firstEvent.throwable
            when (err) {
                is NoBackendAvailableException -> respondOpenAiError(
                    call = call,
                    status = HttpStatusCode.ServiceUnavailable,
                    message = err.message ?: "No local AI backend available",
                    type = "service_unavailable",
                    code = "backend_unavailable",
                )
                else -> respondOpenAiError(
                    call = call,
                    status = HttpStatusCode.InternalServerError,
                    message = err.message ?: "Local streaming inference failed",
                    type = "server_error",
                )
            }
            return@coroutineScope
        }

        call.response.header(HttpHeaders.CacheControl, "no-cache")
        call.response.header("X-Accel-Buffering", "no")

        try {
            call.respondTextWriter(contentType = ContentType.Text.EventStream, status = HttpStatusCode.OK) {
                fun emitChunk(delta: ChunkDeltaDto, finishReason: String? = null) {
                    val payload = ChatCompletionChunkDto(
                        id = completionId,
                        created = createdSec,
                        model = modelId,
                        choices = listOf(ChunkChoiceDto(index = 0, delta = delta, finishReason = finishReason)),
                    )
                    write("data: ")
                    write(OpenAiJson.encodeToString(payload))
                    write("\n\n")
                    flush()
                }

                emitChunk(ChunkDeltaDto(role = "assistant", content = ""))

                if (firstEvent is StreamEvent.Delta) {
                    emitChunk(ChunkDeltaDto(content = firstEvent.text))
                    for (ev in events) {
                        when (ev) {
                            is StreamEvent.Delta -> emitChunk(ChunkDeltaDto(content = ev.text))
                            StreamEvent.Done -> break
                            is StreamEvent.Error -> {
                                Log.w(TAG, "Mid-stream inference error: ${ev.throwable.javaClass.simpleName}")
                                break
                            }
                        }
                    }
                }

                emitChunk(ChunkDeltaDto(), finishReason = "stop")
                write("data: [DONE]\n\n")
                flush()
            }
        } finally {
            producer.cancel()
            events.close()
        }
    }

    private suspend fun respondOpenAiError(
        call: ApplicationCall,
        status: HttpStatusCode,
        message: String,
        type: String,
        code: String? = null,
    ) {
        val envelope = OpenAiErrorEnvelope(
            error = OpenAiErrorBody(message = message, type = type, code = code),
        )
        call.respondText(
            text = OpenAiJson.encodeToString(envelope),
            contentType = ContentType.Application.Json,
            status = status,
        )
    }

    override fun close() {
        val existing = server
        server = null
        if (existing != null) {
            runCatching { existing.stop(gracePeriodMillis = 200L, timeoutMillis = 1_000L) }
        }
        _state.value = ServerState.Stopped
    }

    private sealed interface StreamEvent {
        data class Delta(val text: String) : StreamEvent
        data object Done : StreamEvent
        data class Error(val throwable: Throwable) : StreamEvent
    }

    companion object {
        private const val TAG = "OpenAiLocalServer"
        const val LOOPBACK_HOST = AppSettings.DEFAULT_HOST
    }
}
