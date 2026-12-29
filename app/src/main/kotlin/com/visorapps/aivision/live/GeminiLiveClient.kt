package com.visorapps.aivision.live

import android.util.Base64
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Bidirectional multimodal audio+video client implementing the 2026 Gemini Live
 * (`BidiGenerateContent` v1beta) WebSocket wire protocol for Meta smart glasses.
 *
 * - Streams glasses microphone PCM (downmixed & resampled to 16 kHz mono LE, coalesced into ~40 ms
 *   frames) and ~1 FPS JPEG camera frames over a single OkHttp WebSocket.
 * - Buffers up to 4 seconds of early microphone audio during the handshake or session resumption.
 * - Plays Gemini's 24 kHz 16-bit mono PCM responses via [LiveAudioPlayout] with sub-15 ms instant
 *   barge-in when `serverContent.interrupted` arrives.
 * - Supports `sessionResumption` (`goAway` & transient drops), `googleSearch`, and asynchronous
 *   `vision_recall_memory` tool calls without blocking the WebSocket reader thread.
 *
 * Security: [GeminiLiveConfig.apiKey] is transmitted solely via the `x-goog-api-key` header and is
 * never placed in URLs, logs, or surfaced error messages.
 */
class GeminiLiveClient(
    private val config: GeminiLiveConfig,
    private val onToolCall: (suspend (name: String, argsJson: String) -> Pair<String, Boolean>)? = null,
    private val onTurnFinished: ((GeminiLiveTranscript) -> Unit)? = null,
    private val onOutputSentence: ((String) -> Unit)? = null,
    private val onBargeIn: (() -> Unit)? = null,
    private val onUsageReported: ((promptDelta: Long, responseDelta: Long, thoughtsDelta: Long, totalDelta: Long) -> Unit)? = null,
    private val onQuotaExceeded: ((reason: String) -> Unit)? = null,
    private val onSessionFallbackNeeded: ((reason: String) -> Unit)? = null,
    private val okHttpClient: OkHttpClient = sharedOkHttpClient,
    private val playout: LiveAudioPlayout = LiveAudioPlayout(),
) : AutoCloseable {

    private class VideoFrameHolder(
        val sequence: Long,
        val jpegBytes: ByteArray,
    )

    private class TurnBuffer {
        val userText = StringBuilder()
        val assistantText = StringBuilder()
        var audioReceived: Boolean = false
        var completed: Boolean = false
    }

    private data class FunctionCallSpec(
        val id: String,
        val name: String,
        val argsJson: String,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _state = MutableStateFlow<GeminiLiveState>(GeminiLiveState.Idle)
    val state: StateFlow<GeminiLiveState> = _state.asStateFlow()

    private val _currentTranscript = MutableStateFlow<GeminiLiveTranscript?>(null)
    val currentTranscript: StateFlow<GeminiLiveTranscript?> = _currentTranscript.asStateFlow()

    private val _stats = MutableStateFlow(GeminiLiveStats())
    val stats: StateFlow<GeminiLiveStats> = _stats.asStateFlow()

    private val started = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)
    private val initialHandshakeDone = AtomicBoolean(false)
    private val fallbackTriggered = AtomicBoolean(false)
    private val quotaNotified = AtomicBoolean(false)
    private val reconnecting = AtomicBoolean(false)
    private val reconnectAttempts = AtomicInteger(0)

    // Socket coordination.
    private val socketLock = Any()
    private val socketGeneration = AtomicInteger(0)
    @Volatile
    private var ws: WebSocket? = null
    private var activeHandshakeDeferred: CompletableDeferred<Unit>? = null
    @Volatile
    private var ready: Boolean = false
    @Volatile
    private var resumptionHandle: String? = null

    // Outbound microphone audio coalescing, early buffering, and ordered wire sending.
    // Lock hierarchy when nested: audioSendLock -> socketLock, audioSendLock -> audioLock.
    private val audioSendLock = Any()
    private val audioLock = Any()
    private val resampler = PcmResampler(targetSampleRate = INPUT_SAMPLE_RATE)
    private val audioStaging = ByteArrayOutputStream(MIN_AUDIO_SEND_BYTES * 2)
    private val earlyAudio = ArrayDeque<ByteArray>()
    private var earlyAudioBytes: Int = 0

    // Outbound 1 FPS video frame tracking.
    private val frameSequence = AtomicLong(0L)
    private val lastSentFrameSequence = AtomicLong(0L)
    private val latestVideoFrame = AtomicReference<VideoFrameHolder?>(null)

    // Inbound turn transcription, PCM odd-byte carry, and per-socket usageMetadata baseline.
    private val turnLock = Any()
    private var currentTurn: TurnBuffer? = null
    private var carryByte: Int = -1
    private val outputSentenceExtractor = IncrementalSentenceExtractor()

    private val usageLock = Any()
    private var lastSocketPromptTokens: Long = 0L
    private var lastSocketResponseTokens: Long = 0L
    private var lastSocketThoughtsTokens: Long = 0L
    private var lastSocketTotalTokens: Long = 0L

    // Background jobs & active tool calls.
    private var videoJob: Job? = null
    private var reconnectJob: Job? = null
    private val toolBatchSeq = AtomicLong(0L)
    private val activeToolJobs = ConcurrentHashMap<String, Job>()

    init {
        playout.setPlaybackStateListener(::handlePlayoutSpeakingChanged)
    }

    /**
     * Opens the Gemini Live WebSocket, sends the `setup` handshake, awaits `setupComplete`
     * (up to 12 seconds), and starts the 1 FPS video sender loop when [GeminiLiveConfig.enableVision]
     * is enabled.
     *
     * On permanent connection or handshake failure, transitions [state] to [GeminiLiveState.Error],
     * notifies [onSessionFallbackNeeded] once, and throws [IllegalStateException].
     */
    suspend fun start() {
        check(!closed.get()) { "GeminiLiveClient is already closed" }
        check(started.compareAndSet(false, true)) { "GeminiLiveClient.start() has already been called" }

        if (config.apiKey.trim().isEmpty()) {
            val message = "Gemini API key is missing"
            failSessionPermanently(message)
            throw IllegalStateException(message)
        }

        _state.value = GeminiLiveState.Connecting
        val handshakeDeferred = openSocket()

        val completed = try {
            withTimeoutOrNull(HANDSHAKE_TIMEOUT_MS) {
                handshakeDeferred.await()
                true
            }
        } catch (e: CancellationException) {
            close()
            throw e
        } catch (e: Exception) {
            val reason = sanitize(e.message).ifEmpty { "Gemini Live connection failed" }
            failSessionPermanently(reason)
            if (e is IllegalStateException) throw e
            throw IllegalStateException(reason, e)
        }

        if (completed != true) {
            val message = "Gemini Live handshake timed out after ${HANDSHAKE_TIMEOUT_MS / 1_000} s"
            failSessionPermanently(message)
            throw IllegalStateException(message)
        }

        initialHandshakeDone.set(true)
        if (!closed.get() && config.enableVision) {
            videoJob = scope.launch { runVideoFrameLoop() }
        }
    }

    /**
     * Feeds decoded PCM samples from [com.macedonga.visor.kit.LiveAudioDecoder] through
     * [PcmResampler] into coalesced ~40 ms 16 kHz mono PCM frames for Gemini Live.
     * Buffers up to ~4 seconds of early audio while the session is connecting or reconnecting.
     */
    fun pushGlassesAudio(samples: ShortArray, sampleRate: Int, channels: Int) {
        if (closed.get() || samples.isEmpty()) return
        val pcm16k = resampler.resampleToPcm16kBytes(samples, sampleRate, channels)
        if (pcm16k.isEmpty()) return

        synchronized(audioSendLock) {
            val chunkToSend: ByteArray? = synchronized(audioLock) {
                if (closed.get()) return
                audioStaging.write(pcm16k)
                if (audioStaging.size() < MIN_AUDIO_SEND_BYTES) {
                    return
                }
                val chunk = audioStaging.toByteArray()
                audioStaging.reset()
                if (!ready) {
                    while (earlyAudioBytes + chunk.size > MAX_EARLY_AUDIO_BYTES && earlyAudio.isNotEmpty()) {
                        earlyAudioBytes -= earlyAudio.removeFirst().size
                    }
                    earlyAudio.addLast(chunk)
                    earlyAudioBytes += chunk.size
                    null
                } else {
                    chunk
                }
            }
            if (chunkToSend != null) {
                sendAudioChunk(chunkToSend)
            }
        }
    }

    /**
     * Updates the latest JPEG camera frame to be transmitted at ~1 FPS when
     * [GeminiLiveConfig.enableVision] is true. Only fresh frames are sent.
     */
    fun updateLatestVideoFrame(jpegBytes: ByteArray) {
        if (closed.get() || !config.enableVision || jpegBytes.isEmpty()) return
        val seq = frameSequence.incrementAndGet()
        latestVideoFrame.set(VideoFrameHolder(seq, jpegBytes))
    }

    /**
     * Sends an optional user text prompt (`clientContent` turn) during an active Live session.
     */
    fun sendTextPrompt(text: String) {
        val clean = text.trim()
        if (closed.get() || !ready || clean.isEmpty()) return
        val socket = activeWebSocket() ?: return

        val turn = JSONObject()
            .put("role", "user")
            .put("parts", JSONArray().put(JSONObject().put("text", clean)))
        val payload = JSONObject().put(
            "clientContent",
            JSONObject()
                .put("turns", JSONArray().put(turn))
                .put("turnComplete", true),
        )
        if (socket.send(payload.toString())) {
            synchronized(turnLock) {
                val nextTurn = TurnBuffer().also { currentTurn = it }
                nextTurn.userText.append(clean)
            }
            _currentTranscript.value = GeminiLiveTranscript(
                userText = clean,
                assistantText = "",
                timestampMs = System.currentTimeMillis(),
            )
        }
    }

    /**
     * Idempotently closes the WebSocket, cancels coroutines, flushes/releases audio playout,
     * and resets state to [GeminiLiveState.Idle] without triggering fallback.
     */
    override fun close() {
        fallbackTriggered.set(true)
        if (!closed.compareAndSet(false, true)) return
        tearDownResources(finalState = GeminiLiveState.Idle)
    }

    // --- Socket Lifecycle & Setup --------------------------------------------

    private fun openSocket(): CompletableDeferred<Unit> {
        val deferred = CompletableDeferred<Unit>()
        val token = socketGeneration.incrementAndGet()
        synchronized(usageLock) {
            lastSocketPromptTokens = 0L
            lastSocketResponseTokens = 0L
            lastSocketThoughtsTokens = 0L
            lastSocketTotalTokens = 0L
        }
        val (previous, previousDeferred) = synchronized(socketLock) {
            ready = false
            val oldWs = ws
            ws = null
            val oldDeferred = activeHandshakeDeferred
            activeHandshakeDeferred = if (closed.get()) null else deferred
            oldWs to oldDeferred
        }
        if (previousDeferred != null && !previousDeferred.isCompleted) {
            previousDeferred.cancel()
        }
        if (previous != null) {
            runCatching { previous.close(NORMAL_CLOSE_CODE, null) }
        }
        if (closed.get()) {
            deferred.cancel()
            return deferred
        }

        val request = Request.Builder()
            .url(GEMINI_WS_URL)
            .header(HEADER_API_KEY, config.apiKey.trim())
            .build()

        Log.d(TAG, "Opening Gemini Live WebSocket for model=${normalizedModelId()}")
        val created = okHttpClient.newWebSocket(request, SocketListener(token, deferred))
        var shouldCancel = false
        synchronized(socketLock) {
            if (closed.get() || socketGeneration.get() != token) {
                runCatching { created.cancel() }
                if (activeHandshakeDeferred === deferred) {
                    activeHandshakeDeferred = null
                }
                shouldCancel = true
            } else {
                ws = created
            }
        }
        if (shouldCancel) {
            deferred.cancel()
        }
        return deferred
    }

    private fun activeWebSocket(): WebSocket? = synchronized(socketLock) { ws }

    private fun normalizedModelId(): String {
        val raw = config.model.trim().ifEmpty { GeminiLiveConfig.DEFAULT_MODEL }
        return "models/" + raw.removePrefix("models/")
    }

    private fun sendSetup(socket: WebSocket) {
        val modelId = normalizedModelId()
        val generationConfig = JSONObject()
            .put("responseModalities", JSONArray().put("AUDIO"))

        val voiceName = config.voice.trim()
        if (voiceName.isNotEmpty()) {
            generationConfig.put(
                "speechConfig",
                JSONObject().put(
                    "voiceConfig",
                    JSONObject().put(
                        "prebuiltVoiceConfig",
                        JSONObject().put("voiceName", voiceName),
                    ),
                ),
            )
        }

        // Only thinking variants accept thinkingConfig; plain gemini-3.8-live rejects it.
        if ("thinking" in modelId.lowercase()) {
            generationConfig.put("thinkingConfig", JSONObject().put("thinkingLevel", "low"))
        }

        val instructions = GeminiLivePrompts.systemInstruction(
            config = config,
            hasMemoryTool = onToolCall != null,
        )

        val sessionResumption = JSONObject().apply {
            resumptionHandle?.let { put("handle", it) }
        }

        val tools = JSONArray()
        if (config.enableGoogleSearch) {
            tools.put(JSONObject().put("googleSearch", JSONObject()))
        }
        if (onToolCall != null) {
            tools.put(
                JSONObject().put(
                    "functionDeclarations",
                    JSONArray().put(buildRecallMemoryDeclaration()),
                ),
            )
        }

        val setup = JSONObject()
            .put("model", modelId)
            .put("generationConfig", generationConfig)
            .put(
                "systemInstruction",
                JSONObject().put("parts", JSONArray().put(JSONObject().put("text", instructions))),
            )
            .put("inputAudioTranscription", JSONObject())
            .put("outputAudioTranscription", JSONObject())
            .put("contextWindowCompression", JSONObject().put("slidingWindow", JSONObject()))
            .put("sessionResumption", sessionResumption)

        if (!config.bargeInEnabled) {
            setup.put(
                "realtimeInputConfig",
                JSONObject().put("activityHandling", "NO_INTERRUPTION"),
            )
        }

        if (tools.length() > 0) {
            setup.put("tools", tools)
        }

        socket.send(JSONObject().put("setup", setup).toString())
    }

    private fun buildRecallMemoryDeclaration(): JSONObject {
        val properties = JSONObject()
            .put(
                "query",
                JSONObject()
                    .put("type", "string")
                    .put(
                        "description",
                        "Keywords or natural question describing what the wearer wants to recall from recent visual observations.",
                    ),
            )
            .put(
                "limit",
                JSONObject()
                    .put("type", "integer")
                    .put("description", "Maximum number of recent matching observations to return (1 to 10)."),
            )
        val parameters = JSONObject()
            .put("type", "object")
            .put("properties", properties)
            .put("required", JSONArray().put("query"))
        return JSONObject()
            .put("name", TOOL_VISION_RECALL_MEMORY)
            .put(
                "description",
                "Recall recent visual observations and past turns stored in local visual memory when the wearer asks about something seen earlier.",
            )
            .put("parameters", parameters)
    }

    private inner class SocketListener(
        private val token: Int,
        private val handshakeDeferred: CompletableDeferred<Unit>,
    ) : WebSocketListener() {

        private fun isCurrent(): Boolean = !closed.get() && socketGeneration.get() == token

        override fun onOpen(webSocket: WebSocket, response: Response) {
            if (!isCurrent()) {
                runCatching { webSocket.cancel() }
                return
            }
            synchronized(socketLock) {
                if (socketGeneration.get() == token && !closed.get()) {
                    ws = webSocket
                }
            }
            sendSetup(webSocket)
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            if (!isCurrent()) return
            handleIncomingJson(token, handshakeDeferred, text)
        }

        // Gemini BidiGenerateContent delivers UTF-8 JSON inside binary WebSocket frames.
        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            if (!isCurrent()) return
            handleIncomingJson(token, handshakeDeferred, bytes.utf8())
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            val safeCode = if (code in 1000..4999 && code !in 1004..1006 && code !in 1015..2999) {
                code
            } else {
                NORMAL_CLOSE_CODE
            }
            runCatching { webSocket.close(safeCode, null) }
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            if (!isCurrent()) return
            val detail = sanitize(reason).ifEmpty { "code $code" }
            val quotaHit = isQuotaExceededError(null, null, detail)
            if (quotaHit) {
                notifyQuotaExceededOnce(detail)
            }
            if (!handshakeDeferred.isCompleted) {
                handshakeDeferred.completeExceptionally(IllegalStateException("Connection closed ($detail)"))
                return
            }
            if (reconnecting.get()) return
            if (!quotaHit && initialHandshakeDone.get() && resumptionHandle != null) {
                scheduleReconnect(initialReason = "Connection closed ($detail)", immediate = false)
            } else {
                failSessionPermanently("Connection closed ($detail)")
            }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            if (!isCurrent()) return
            val httpCode = response?.code
            val detail = when {
                httpCode != null -> "HTTP $httpCode"
                else -> sanitize(t.message).ifEmpty { t::class.simpleName ?: "Network failure" }
            }
            val quotaHit = isQuotaExceededError(httpCode, null, detail)
            if (quotaHit) {
                notifyQuotaExceededOnce(detail)
            }
            if (!handshakeDeferred.isCompleted) {
                handshakeDeferred.completeExceptionally(IllegalStateException(detail, t))
                return
            }
            if (reconnecting.get()) return
            val nonRetryable = quotaHit || (httpCode != null && httpCode in 400..499)
            if (!nonRetryable && initialHandshakeDone.get() && resumptionHandle != null) {
                scheduleReconnect(initialReason = detail, immediate = false)
            } else {
                failSessionPermanently(detail)
            }
        }
    }

    // --- Outbound Media Senders ----------------------------------------------

    private fun markReady(token: Int, handshakeDeferred: CompletableDeferred<Unit>) {
        if (closed.get() || socketGeneration.get() != token) return
        val flushedCount: Int
        synchronized(audioSendLock) {
            synchronized(socketLock) {
                if (closed.get() || socketGeneration.get() != token) return
                if (activeHandshakeDeferred === handshakeDeferred) {
                    activeHandshakeDeferred = null
                }
                reconnecting.set(false)
                reconnectJob = null
            }

            val pendingChunks = synchronized(audioLock) {
                if (closed.get() || socketGeneration.get() != token) return
                ready = true
                val copy = earlyAudio.toList()
                earlyAudio.clear()
                earlyAudioBytes = 0
                copy
            }

            reconnectAttempts.set(0)
            // Force the latest camera frame to be pushed promptly on the fresh/resumed socket.
            lastSentFrameSequence.set(0L)
            _state.value = GeminiLiveState.Listening

            for (chunk in pendingChunks) {
                if (closed.get() || !ready) break
                sendAudioChunk(chunk)
            }
            flushedCount = pendingChunks.size
        }

        handshakeDeferred.complete(Unit)
        Log.d(TAG, "Gemini Live setupComplete; flushed $flushedCount buffered audio chunks")
    }

    private fun sendAudioChunk(pcm16kBytes: ByteArray) {
        if (closed.get() || !ready || pcm16kBytes.isEmpty()) return
        val socket = activeWebSocket() ?: return
        if (socket.queueSize() > MAX_WS_QUEUE_BYTES_FOR_AUDIO) {
            return
        }
        val b64 = Base64.encodeToString(pcm16kBytes, Base64.NO_WRAP)
        val payload = JSONObject().put(
            "realtimeInput",
            JSONObject().put(
                "audio",
                JSONObject()
                    .put("mimeType", "audio/pcm;rate=$INPUT_SAMPLE_RATE")
                    .put("data", b64),
            ),
        )
        if (socket.send(payload.toString())) {
            _stats.update { it.copy(audioChunksSent = it.audioChunksSent + 1) }
        }
    }

    private suspend fun runVideoFrameLoop() {
        while (scope.isActive && !closed.get()) {
            val holder = latestVideoFrame.get()
            val socket = activeWebSocket()
            if (holder != null &&
                holder.sequence != lastSentFrameSequence.get() &&
                ready &&
                socket != null &&
                socket.queueSize() <= MAX_WS_QUEUE_BYTES_FOR_VIDEO
            ) {
                val b64 = Base64.encodeToString(holder.jpegBytes, Base64.NO_WRAP)
                val payload = JSONObject().put(
                    "realtimeInput",
                    JSONObject().put(
                        "video",
                        JSONObject()
                            .put("mimeType", "image/jpeg")
                            .put("data", b64),
                    ),
                )
                if (socket.send(payload.toString())) {
                    lastSentFrameSequence.set(holder.sequence)
                    _stats.update { it.copy(framesSent = it.framesSent + 1) }
                }
            }
            delay(VIDEO_FRAME_INTERVAL_MS)
        }
    }

    // --- Inbound Protocol Event Dispatch -------------------------------------

    private fun handleIncomingJson(
        token: Int,
        handshakeDeferred: CompletableDeferred<Unit>,
        rawText: String,
    ) {
        if (closed.get() || rawText.isBlank()) return
        if (rawText.length > MAX_INBOUND_FRAME_CHARS) {
            Log.w(TAG, "Dropped oversized Gemini Live frame (${rawText.length} chars)")
            return
        }
        val json = runCatching { JSONObject(rawText) }.getOrNull() ?: return

        if (json.has("setupComplete")) {
            markReady(token, handshakeDeferred)
            return
        }

        json.optJSONObject("error")?.let { err ->
            val errCode = err.optInt("code", -1).takeIf { it > 0 }
            val errStatus = err.optString("status").takeIf { it.isNotBlank() }
            val msg = sanitize(err.optString("message")).ifEmpty { "Gemini Live protocol error" }
            if (isQuotaExceededError(errCode, errStatus, msg)) {
                notifyQuotaExceededOnce(msg)
            }
            if (!handshakeDeferred.isCompleted) {
                handshakeDeferred.completeExceptionally(IllegalStateException(msg))
            } else {
                Log.w(TAG, "Gemini Live server error: $msg")
                failSessionPermanently(msg)
            }
            return
        }

        json.optJSONObject("usageMetadata")?.let { usage ->
            handleUsageMetadata(usage)
        }

        json.optJSONObject("sessionResumptionUpdate")?.let { upd ->
            val handle = upd.optString("newHandle")
            if (handle.isNotEmpty()) {
                resumptionHandle = handle
            }
        }

        if (json.has("goAway")) {
            Log.i(TAG, "Gemini Live received goAway; reconnecting session")
            scheduleReconnect(initialReason = "Server requested session refresh", immediate = true)
            return
        }

        json.optJSONObject("toolCallCancellation")?.optJSONArray("ids")?.let { ids ->
            for (i in 0 until ids.length()) {
                val id = ids.optString(i)
                if (id.isNotEmpty()) {
                    activeToolJobs.remove(id)?.cancel()
                }
            }
        }

        json.optJSONObject("serverContent")?.let { sc ->
            handleServerContent(sc)
        }

        json.optJSONObject("toolCall")?.optJSONArray("functionCalls")?.let { calls ->
            if (calls.length() > 0) {
                handleToolCalls(calls)
            }
        }
    }

    private fun handleUsageMetadata(usage: JSONObject) {
        val prompt = usage.optLong("promptTokenCount", 0L).coerceAtLeast(0L)
        val response = usage.optLong("responseTokenCount", -1L).let { primary ->
            if (primary >= 0L) primary else usage.optLong("candidatesTokenCount", 0L)
        }.coerceAtLeast(0L)
        val thoughts = usage.optLong("thoughtsTokenCount", 0L).coerceAtLeast(0L)
        val cached = usage.optLong("cachedContentTokenCount", 0L).coerceAtLeast(0L)
        val rawTotal = usage.optLong("totalTokenCount", -1L)
        val total = (if (rawTotal >= 0L) rawTotal else (prompt + response + thoughts)).coerceAtLeast(0L)

        val delta = synchronized(usageLock) {
            val promptDelta = if (prompt >= lastSocketPromptTokens) prompt - lastSocketPromptTokens else prompt
            val responseDelta = if (response >= lastSocketResponseTokens) response - lastSocketResponseTokens else response
            val thoughtsDelta = if (thoughts >= lastSocketThoughtsTokens) thoughts - lastSocketThoughtsTokens else thoughts
            val totalDelta = if (total >= lastSocketTotalTokens) total - lastSocketTotalTokens else total

            lastSocketPromptTokens = prompt
            lastSocketResponseTokens = response
            lastSocketThoughtsTokens = thoughts
            lastSocketTotalTokens = total

            GeminiUsageDelta(
                promptTokens = promptDelta,
                responseTokens = responseDelta,
                thoughtsTokens = thoughtsDelta,
                cachedTokens = cached,
                totalTokens = maxOf(totalDelta, promptDelta + responseDelta + thoughtsDelta),
            )
        }

        if (delta.totalTokens > 0L || delta.promptTokens > 0L || delta.responseTokens > 0L) {
            _stats.update {
                it.copy(
                    sessionPromptTokens = it.sessionPromptTokens + delta.promptTokens,
                    sessionResponseTokens = it.sessionResponseTokens + delta.responseTokens,
                    sessionTotalTokens = it.sessionTotalTokens + delta.totalTokens,
                )
            }
            onUsageReported?.let { cb ->
                runCatching {
                    cb(delta.promptTokens, delta.responseTokens, delta.thoughtsTokens, delta.totalTokens)
                }
            }
        }
    }

    private fun notifyQuotaExceededOnce(reason: String) {
        _stats.update { it.copy(quotaExceeded = true) }
        if (quotaNotified.compareAndSet(false, true)) {
            onQuotaExceeded?.let { cb -> runCatching { cb(reason) } }
        }
    }

    private fun handleServerContent(sc: JSONObject) {
        if (sc.optBoolean("interrupted")) {
            handleBargeIn()
        }

        sc.optJSONObject("inputTranscription")
            ?.optString("text")
            ?.takeIf { it.isNotEmpty() }
            ?.let(::appendUserTranscript)

        sc.optJSONObject("outputTranscription")
            ?.optString("text")
            ?.takeIf { it.isNotEmpty() }
            ?.let(::appendAssistantTranscript)

        sc.optJSONObject("modelTurn")
            ?.optJSONArray("parts")
            ?.forEachObject { part ->
                val inline = part.optJSONObject("inlineData") ?: return@forEachObject
                if (inline.optString("mimeType").startsWith("audio/pcm", ignoreCase = true)) {
                    val b64 = inline.optString("data")
                    if (b64.isNotEmpty()) {
                        val decoded = runCatching { Base64.decode(b64, Base64.DEFAULT) }.getOrNull()
                        if (decoded != null && decoded.isNotEmpty()) {
                            handleIncomingAudioChunk(decoded)
                        }
                    }
                }
            }

        if (sc.optBoolean("turnComplete")) {
            handleTurnComplete()
        }
    }

    private fun handleBargeIn() {
        // Flush hardware audio FIRST for minimal (< 15 ms) barge-in cutoff latency.
        playout.interrupt()
        synchronized(turnLock) {
            carryByte = -1
            outputSentenceExtractor.clear()
            val turn = currentTurn
            if (turn != null && (turn.audioReceived || turn.assistantText.isNotEmpty())) {
                turn.completed = true
            }
        }
        _stats.update { it.copy(bargeInCount = it.bargeInCount + 1) }
        _state.update { current ->
            if (current is GeminiLiveState.Speaking) GeminiLiveState.Listening else current
        }
        onBargeIn?.let { cb -> runCatching { cb() } }
    }

    private fun appendUserTranscript(delta: String) {
        val snapshot = synchronized(turnLock) {
            val turn = ensureActiveTurnLocked()
            turn.userText.append(delta)
            GeminiLiveTranscript(
                userText = turn.userText.toString().trim(),
                assistantText = turn.assistantText.toString().trim(),
                timestampMs = System.currentTimeMillis(),
            )
        }
        _currentTranscript.value = snapshot
    }

    private fun appendAssistantTranscript(delta: String) {
        val (snapshot, readySentences) = synchronized(turnLock) {
            val turn = ensureActiveTurnLocked()
            turn.assistantText.append(delta)
            val snap = GeminiLiveTranscript(
                userText = turn.userText.toString().trim(),
                assistantText = turn.assistantText.toString().trim(),
                timestampMs = System.currentTimeMillis(),
            )
            val emitted = if (onOutputSentence != null) {
                outputSentenceExtractor.append(delta)
            } else {
                emptyList()
            }
            snap to emitted
        }
        _currentTranscript.value = snapshot
        if (readySentences.isNotEmpty()) {
            onOutputSentence?.let { cb ->
                for (sentence in readySentences) {
                    runCatching { cb(sentence) }
                }
            }
        }
    }

    private fun handleIncomingAudioChunk(rawBytes: ByteArray) {
        if (closed.get() || rawBytes.isEmpty()) return
        val alignedBytes = synchronized(turnLock) {
            val combined = if (carryByte >= 0) {
                ByteArray(rawBytes.size + 1).also { out ->
                    out[0] = carryByte.toByte()
                    rawBytes.copyInto(out, destinationOffset = 1)
                }
            } else {
                rawBytes
            }
            val evenLength = combined.size and 1.inv()
            carryByte = if (combined.size > evenLength) {
                combined[evenLength].toInt() and 0xFF
            } else {
                -1
            }
            if (evenLength == 0) return
            ensureActiveTurnLocked().audioReceived = true
            if (evenLength == combined.size) combined else combined.copyOf(evenLength)
        }

        _stats.update { it.copy(audioChunksReceived = it.audioChunksReceived + 1) }
        _state.update { current ->
            if (current is GeminiLiveState.Listening || current is GeminiLiveState.Speaking) {
                GeminiLiveState.Speaking
            } else {
                current
            }
        }
        playout.enqueue(alignedBytes)
    }

    private fun handleTurnComplete() {
        var trailingSentence: String? = null
        val completedTranscript = synchronized(turnLock) {
            carryByte = -1
            if (onOutputSentence != null) {
                trailingSentence = outputSentenceExtractor.flush()
            }
            val turn = currentTurn ?: return
            if (turn.completed) return
            turn.completed = true
            val user = turn.userText.toString().trim()
            val assistant = turn.assistantText.toString().trim()
            if (user.isNotEmpty() || assistant.isNotEmpty()) {
                GeminiLiveTranscript(
                    userText = user,
                    assistantText = assistant,
                    timestampMs = System.currentTimeMillis(),
                )
            } else {
                null
            }
        }

        trailingSentence?.let { sentence ->
            onOutputSentence?.let { cb -> runCatching { cb(sentence) } }
        }
        if (completedTranscript != null) {
            _currentTranscript.value = completedTranscript
            onTurnFinished?.let { cb -> runCatching { cb(completedTranscript) } }
        }
        if (!playout.isSpeaking) {
            _state.update { current ->
                if (current is GeminiLiveState.Speaking) GeminiLiveState.Listening else current
            }
        }
    }

    private fun handleToolCalls(callsArray: JSONArray) {
        val callSpecs = mutableListOf<FunctionCallSpec>()
        callsArray.forEachObject { obj ->
            val name = obj.optString("name")
            if (name.isNotEmpty()) {
                val id = obj.optString("id")
                val argsJson = obj.optJSONObject("args")?.toString() ?: "{}"
                callSpecs.add(FunctionCallSpec(id = id, name = name, argsJson = argsJson))
            }
        }
        if (callSpecs.isEmpty()) return

        val batchSeq = toolBatchSeq.incrementAndGet()
        val jobKeys = callSpecs.mapIndexed { idx, spec ->
            spec.id.ifEmpty { "anon_${batchSeq}_$idx" }
        }
        val job = scope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
            val myJob = coroutineContext[Job]
            try {
                val responses = JSONArray()
                val handler = onToolCall
                for (spec in callSpecs) {
                    if (!isActive || closed.get()) return@launch
                    val (resultText, isError) = if (handler == null) {
                        "Tool handler is not configured" to true
                    } else {
                        try {
                            handler(spec.name, spec.argsJson)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            (sanitize(e.message).ifEmpty { "Tool execution failed" }) to true
                        }
                    }
                    val responseEntry = JSONObject()
                        .put("name", spec.name)
                        .put(
                            "response",
                            JSONObject().put(if (isError) "error" else "result", resultText),
                        )
                    if (spec.id.isNotEmpty()) {
                        responseEntry.put("id", spec.id)
                    }
                    responses.put(responseEntry)
                }

                if (isActive && !closed.get() && responses.length() > 0) {
                    val toolResponse = JSONObject().put(
                        "toolResponse",
                        JSONObject().put("functionResponses", responses),
                    )
                    activeWebSocket()?.send(toolResponse.toString())
                }
            } finally {
                if (myJob != null) {
                    jobKeys.forEach { key ->
                        activeToolJobs.remove(key, myJob)
                    }
                }
            }
        }

        jobKeys.forEach { key ->
            activeToolJobs[key] = job
        }
        job.start()
    }

    // --- Reconnection & Failure Handling -------------------------------------

    private fun scheduleReconnect(initialReason: String, immediate: Boolean) {
        if (closed.get()) return
        val launched = synchronized(socketLock) {
            if (closed.get() || !reconnecting.compareAndSet(false, true)) return
            val job = scope.launch(start = CoroutineStart.LAZY) {
                val currentJob = coroutineContext[Job]
                var reason = sanitize(initialReason).ifEmpty { "Connection lost" }
                var shouldBackoff = !immediate
                try {
                    while (isActive && !closed.get()) {
                        val attempt = reconnectAttempts.incrementAndGet()
                        if (attempt > MAX_RECONNECT_ATTEMPTS) {
                            failSessionPermanently("Reconnect failed after $MAX_RECONNECT_ATTEMPTS attempts ($reason)")
                            return@launch
                        }

                        _stats.update { it.copy(reconnectCount = it.reconnectCount + 1) }
                        _state.value = GeminiLiveState.Reconnecting(reason)
                        playout.interrupt()
                        synchronized(turnLock) { carryByte = -1 }

                        if (shouldBackoff) {
                            delay(RECONNECT_BASE_BACKOFF_MS * attempt)
                        }
                        shouldBackoff = true
                        if (closed.get()) return@launch

                        val deferred = openSocket()
                        val outcome: Result<Unit> = try {
                            val ok = withTimeoutOrNull(HANDSHAKE_TIMEOUT_MS) {
                                deferred.await()
                                true
                            }
                            if (ok == true) {
                                Result.success(Unit)
                            } else {
                                Result.failure(IllegalStateException("Handshake timed out"))
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Result.failure(e)
                        }

                        if (closed.get()) return@launch
                        if (outcome.isSuccess) {
                            return@launch
                        }
                        reason = sanitize(outcome.exceptionOrNull()?.message).ifEmpty { "Reconnect failed" }
                        if (isNonRetryableHttpError(reason)) {
                            failSessionPermanently(reason)
                            return@launch
                        }
                    }
                } finally {
                    synchronized(socketLock) {
                        if (reconnectJob === currentJob) {
                            reconnectJob = null
                            reconnecting.set(false)
                        }
                    }
                }
            }
            reconnectJob = job
            job
        }
        launched.start()
    }

    private fun failSessionPermanently(rawReason: String) {
        val cleanReason = sanitize(rawReason).ifEmpty { "Gemini Live session failed" }
        if (!closed.compareAndSet(false, true)) return
        Log.w(TAG, "Gemini Live falling back: $cleanReason")
        tearDownResources(finalState = GeminiLiveState.Error(cleanReason))
        if (fallbackTriggered.compareAndSet(false, true)) {
            onSessionFallbackNeeded?.let { cb ->
                runCatching { cb(cleanReason) }
            }
        }
    }

    private fun tearDownResources(finalState: GeminiLiveState) {
        val wasReady = ready
        ready = false
        socketGeneration.incrementAndGet()

        videoJob?.cancel()
        videoJob = null
        activeToolJobs.values.forEach { it.cancel() }
        activeToolJobs.clear()

        var socketToClose: WebSocket? = null
        var deferredToCancel: CompletableDeferred<Unit>? = null
        var reconnectToCancel: Job? = null
        synchronized(socketLock) {
            socketToClose = ws
            ws = null
            deferredToCancel = activeHandshakeDeferred
            activeHandshakeDeferred = null
            reconnectToCancel = reconnectJob
            reconnectJob = null
            reconnecting.set(false)
        }
        deferredToCancel?.cancel()
        reconnectToCancel?.cancel()
        if (socketToClose != null) {
            runCatching {
                if (wasReady) {
                    socketToClose.close(NORMAL_CLOSE_CODE, null)
                } else {
                    socketToClose.cancel()
                }
            }
        }

        synchronized(audioLock) {
            audioStaging.reset()
            earlyAudio.clear()
            earlyAudioBytes = 0
            resampler.reset()
        }
        synchronized(turnLock) {
            carryByte = -1
            currentTurn = null
            outputSentenceExtractor.clear()
        }
        synchronized(usageLock) {
            lastSocketPromptTokens = 0L
            lastSocketResponseTokens = 0L
            lastSocketThoughtsTokens = 0L
            lastSocketTotalTokens = 0L
        }

        playout.setPlaybackStateListener(null)
        runCatching { playout.close() }
        _state.value = finalState
        scope.cancel()
    }

    // --- Helpers -------------------------------------------------------------

    private fun handlePlayoutSpeakingChanged(isSpeaking: Boolean) {
        if (closed.get()) return
        _state.update { current ->
            when {
                isSpeaking && current is GeminiLiveState.Listening -> GeminiLiveState.Speaking
                !isSpeaking && current is GeminiLiveState.Speaking -> GeminiLiveState.Listening
                else -> current
            }
        }
    }

    private fun ensureActiveTurnLocked(): TurnBuffer {
        val existing = currentTurn
        if (existing != null && !existing.completed) return existing
        return TurnBuffer().also { currentTurn = it }
    }

    private fun sanitize(raw: String?): String {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return ""
        val key = config.apiKey.trim()
        return if (key.isNotEmpty() && key in text) {
            text.replace(key, "[REDACTED]")
        } else {
            text
        }
    }

    private fun isNonRetryableHttpError(reason: String): Boolean {
        val match = HTTP_STATUS_REGEX.find(reason) ?: return false
        val code = match.groupValues[1].toIntOrNull() ?: return false
        return code in 400..499
    }

    private inline fun JSONArray.forEachObject(action: (JSONObject) -> Unit) {
        for (i in 0 until length()) {
            optJSONObject(i)?.let(action)
        }
    }

    companion object {
        private const val TAG = "GeminiLiveClient"

        const val GEMINI_WS_URL: String =
            "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"

        const val TOOL_VISION_RECALL_MEMORY: String = "vision_recall_memory"
        const val INPUT_SAMPLE_RATE: Int = 16_000
        const val OUTPUT_SAMPLE_RATE: Int = 24_000

        private const val HEADER_API_KEY = "x-goog-api-key"
        private const val NORMAL_CLOSE_CODE = 1000
        private const val HANDSHAKE_TIMEOUT_MS = 12_000L
        private const val VIDEO_FRAME_INTERVAL_MS = 1_000L

        // Coalesce outbound microphone audio to ~40 ms chunks (16 kHz / 25 * 2 bytes = 1_280 B).
        private const val MIN_AUDIO_SEND_BYTES = INPUT_SAMPLE_RATE / 25 * 2

        // Hold up to ~4 seconds of 16 kHz 16-bit mono PCM while handshaking or reconnecting.
        private const val MAX_EARLY_AUDIO_BYTES = INPUT_SAMPLE_RATE * 2 * 4

        // Backpressure caps to keep voice responsive if cellular/Wi-Fi stalls.
        private const val MAX_WS_QUEUE_BYTES_FOR_VIDEO = 512L * 1024L
        private const val MAX_WS_QUEUE_BYTES_FOR_AUDIO = 2L * 1024L * 1024L

        private const val MAX_RECONNECT_ATTEMPTS = 3
        private const val RECONNECT_BASE_BACKOFF_MS = 750L
        private const val MAX_INBOUND_FRAME_CHARS = 8 * 1024 * 1024

        private val HTTP_STATUS_REGEX = Regex("\\bHTTP\\s+(\\d{3})\\b")
        private val HTTP_429_WORD_REGEX = Regex("\\b429\\b")

        /**
         * Detects Google API quota / rate-limit exhaustion signals (HTTP 429, gRPC `RESOURCE_EXHAUSTED`,
         * or sanitized quota error text).
         */
        fun isQuotaExceededError(httpCode: Int?, status: String?, message: String?): Boolean {
            if (httpCode == 429) return true
            if (status != null && status.trim().equals("RESOURCE_EXHAUSTED", ignoreCase = true)) {
                return true
            }
            val lower = message?.lowercase().orEmpty()
            if (lower.isEmpty()) return false
            return "resource_exhausted" in lower ||
                "quota" in lower ||
                "rate limit" in lower ||
                "rate_limit" in lower ||
                "too many requests" in lower ||
                HTTP_429_WORD_REGEX.containsMatchIn(lower)
        }

        private val sharedOkHttpClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(0, TimeUnit.MILLISECONDS)
                .pingInterval(20, TimeUnit.SECONDS)
                .build()
        }
    }

    /**
     * Lightweight incremental sentence splitter for Gemini Live output transcription deltas
     * (used in [com.visorapps.aivision.domain.LiveAudioChannel.GLASSES_VDK_TTS] mode).
     */
    internal class IncrementalSentenceExtractor {
        private val buffer = StringBuilder()

        fun append(delta: String): List<String> {
            if (delta.isEmpty()) return emptyList()
            buffer.append(delta)
            val emitted = mutableListOf<String>()
            var i = 0
            while (i < buffer.length) {
                val ch = buffer[i]
                if (ch == '\n') {
                    val candidate = buffer.substring(0, i).trim()
                    buffer.delete(0, i + 1)
                    if (candidate.isNotEmpty()) {
                        emitted.add(candidate)
                    }
                    i = 0
                    continue
                }
                if ((ch == '.' || ch == '!' || ch == '?') && i + 1 < buffer.length && buffer[i + 1].isWhitespace()) {
                    val candidate = buffer.substring(0, i + 1).trim()
                    buffer.delete(0, i + 2)
                    while (buffer.isNotEmpty() && buffer[0].isWhitespace()) {
                        buffer.deleteCharAt(0)
                    }
                    if (candidate.length >= 2) {
                        emitted.add(candidate)
                    }
                    i = 0
                    continue
                }
                i++
            }
            return emitted
        }

        fun flush(): String? {
            val remaining = buffer.toString().trim()
            buffer.setLength(0)
            return remaining.takeIf { it.isNotEmpty() }
        }

        fun clear() {
            buffer.setLength(0)
        }
    }
}
