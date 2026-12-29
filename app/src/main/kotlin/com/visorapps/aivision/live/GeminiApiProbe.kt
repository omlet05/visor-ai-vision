package com.visorapps.aivision.live

import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

sealed interface GeminiProbeResult {
    data class Valid(
        val totalModels: Int,
        val liveModels: List<String>,
        val hasConfiguredModel: Boolean,
        val handshakeOk: Boolean,
        val handshakeLatencyMs: Long? = null,
        val handshakeDetail: String? = null,
    ) : GeminiProbeResult

    data class QuotaExceeded(val detail: String) : GeminiProbeResult
    data class InvalidKey(val httpCode: Int) : GeminiProbeResult
    data class Error(val reason: String) : GeminiProbeResult
}

/**
 * 2-step Gemini AI connectivity & quota verifier (zero glasses required, never logs API keys):
 * 1. Zero-token REST probe (`GET /v1beta/models?pageSize=100`, `x-goog-api-key` header) verifying
 *    key validity (`401`/`403`), quota health (`429`/`RESOURCE_EXHAUSTED`), and Live-capable models.
 * 2. Live `BidiGenerateContent` WebSocket handshake sending a minimal `setup` for the configured
 *    model, awaiting `setupComplete` (8s timeout), measuring latency, and closing immediately.
 */
class GeminiApiProbe(
    private val httpClient: OkHttpClient = sharedProbeClient,
) {
    suspend fun verifyApiKey(
        apiKey: String,
        configuredModel: String,
    ): GeminiProbeResult = withContext(Dispatchers.IO) {
        val cleanKey = apiKey.trim()
        if (cleanKey.isEmpty()) {
            return@withContext GeminiProbeResult.Error("Gemini API key is missing")
        }

        val normalizedConfigured = configuredModel.trim()
            .ifEmpty { GeminiLiveConfig.DEFAULT_MODEL }
            .removePrefix("models/")

        // Step 1: Zero-token REST models check.
        val restRequest = Request.Builder()
            .url(MODELS_ENDPOINT)
            .get()
            .header(HEADER_API_KEY, cleanKey)
            .header("Accept", "application/json")
            .build()

        val totalModels: Int
        val liveModels = mutableListOf<String>()
        var hasConfigured = false

        try {
            httpClient.newCall(restRequest).execute().use { response ->
                val code = response.code
                val rawBody = response.body.string()

                if (code == 401 || code == 403) {
                    return@withContext GeminiProbeResult.InvalidKey(code)
                }

                val parsedError = extractError(rawBody, cleanKey)
                if (code == 429 || GeminiLiveClient.isQuotaExceededError(code, parsedError?.first, parsedError?.second)) {
                    val detail = parsedError?.second?.takeIf { it.isNotBlank() } ?: "HTTP $code (RESOURCE_EXHAUSTED)"
                    return@withContext GeminiProbeResult.QuotaExceeded(detail)
                }

                if (code !in 200..299) {
                    val reason = parsedError?.second?.takeIf { it.isNotBlank() } ?: "HTTP $code"
                    return@withContext GeminiProbeResult.Error(reason)
                }

                val root = runCatching { JSONObject(rawBody) }.getOrNull()
                    ?: return@withContext GeminiProbeResult.Error("Invalid response")
                val modelsArray = root.optJSONArray("models")
                totalModels = modelsArray?.length() ?: 0

                if (modelsArray != null) {
                    for (i in 0 until modelsArray.length()) {
                        val obj = modelsArray.optJSONObject(i) ?: continue
                        val shortName = obj.optString("name").removePrefix("models/").trim()
                        if (shortName.isEmpty()) continue
                        if (shortName.equals(normalizedConfigured, ignoreCase = true)) {
                            hasConfigured = true
                        }
                        val methods = obj.optJSONArray("supportedGenerationMethods")
                        var supportsBidi = false
                        if (methods != null) {
                            for (j in 0 until methods.length()) {
                                if (methods.optString(j).equals("bidiGenerateContent", ignoreCase = true)) {
                                    supportsBidi = true
                                    break
                                }
                            }
                        }
                        if (supportsBidi || "live" in shortName.lowercase()) {
                            liveModels.add(shortName)
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val safe = sanitize(e.message, cleanKey).ifEmpty { e.javaClass.simpleName }
            return@withContext GeminiProbeResult.Error(safe)
        }

        // Step 2: Real Gemini Live WebSocket handshake (setup -> setupComplete) + latency measurement.
        when (val wsOutcome = probeLiveHandshake(cleanKey, normalizedConfigured)) {
            is HandshakeOutcome.Success -> GeminiProbeResult.Valid(
                totalModels = totalModels,
                liveModels = liveModels,
                hasConfiguredModel = hasConfigured,
                handshakeOk = true,
                handshakeLatencyMs = wsOutcome.latencyMs,
            )

            is HandshakeOutcome.QuotaExceeded -> GeminiProbeResult.QuotaExceeded(wsOutcome.detail)

            is HandshakeOutcome.Failed -> GeminiProbeResult.Valid(
                totalModels = totalModels,
                liveModels = liveModels,
                hasConfiguredModel = hasConfigured,
                handshakeOk = false,
                handshakeDetail = wsOutcome.detail,
            )
        }
    }

    private sealed interface HandshakeOutcome {
        data class Success(val latencyMs: Long) : HandshakeOutcome
        data class QuotaExceeded(val detail: String) : HandshakeOutcome
        data class Failed(val detail: String) : HandshakeOutcome
    }

    private suspend fun probeLiveHandshake(
        apiKey: String,
        modelShortName: String,
    ): HandshakeOutcome {
        val resultDeferred = CompletableDeferred<HandshakeOutcome>()
        val startMs = SystemClock.elapsedRealtime()
        val modelId = "models/${modelShortName.removePrefix("models/")}"

        val wsRequest = Request.Builder()
            .url(GeminiLiveClient.GEMINI_WS_URL)
            .header(HEADER_API_KEY, apiKey)
            .build()

        val ws = httpClient.newWebSocket(
            wsRequest,
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    val setup = JSONObject()
                        .put("model", modelId)
                        .put(
                            "generationConfig",
                            JSONObject().put("responseModalities", JSONArray().put("AUDIO")),
                        )
                    webSocket.send(JSONObject().put("setup", setup).toString())
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    handleWsPayload(webSocket, text)
                }

                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    handleWsPayload(webSocket, bytes.utf8())
                }

                private fun handleWsPayload(webSocket: WebSocket, raw: String) {
                    val json = runCatching { JSONObject(raw) }.getOrNull() ?: return
                    if (json.has("setupComplete")) {
                        val elapsed = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)
                        resultDeferred.complete(HandshakeOutcome.Success(elapsed))
                        runCatching { webSocket.close(NORMAL_CLOSE_CODE, null) }
                        return
                    }
                    json.optJSONObject("error")?.let { err ->
                        val code = err.optInt("code", -1).takeIf { it > 0 }
                        val status = err.optString("status").takeIf { it.isNotBlank() }
                        val msg = sanitize(err.optString("message"), apiKey).ifEmpty { "Handshake rejected" }
                        val outcome = if (GeminiLiveClient.isQuotaExceededError(code, status, msg)) {
                            HandshakeOutcome.QuotaExceeded(msg)
                        } else {
                            HandshakeOutcome.Failed(msg)
                        }
                        resultDeferred.complete(outcome)
                        runCatching { webSocket.close(NORMAL_CLOSE_CODE, null) }
                    }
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
                    if (resultDeferred.isCompleted) return
                    val detail = sanitize(reason, apiKey).ifEmpty { "Closed (code $code)" }
                    val outcome = if (GeminiLiveClient.isQuotaExceededError(null, null, detail)) {
                        HandshakeOutcome.QuotaExceeded(detail)
                    } else {
                        HandshakeOutcome.Failed(detail)
                    }
                    resultDeferred.complete(outcome)
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    if (resultDeferred.isCompleted) return
                    val httpCode = response?.code
                    val detail = when {
                        httpCode != null -> "HTTP $httpCode"
                        else -> sanitize(t.message, apiKey).ifEmpty { t.javaClass.simpleName }
                    }
                    val outcome = if (GeminiLiveClient.isQuotaExceededError(httpCode, null, detail)) {
                        HandshakeOutcome.QuotaExceeded(detail)
                    } else {
                        HandshakeOutcome.Failed(detail)
                    }
                    resultDeferred.complete(outcome)
                }
            },
        )

        return try {
            withTimeoutOrNull(WS_HANDSHAKE_TIMEOUT_MS) {
                resultDeferred.await()
            } ?: HandshakeOutcome.Failed("WebSocket handshake timed out (${WS_HANDSHAKE_TIMEOUT_MS / 1_000} s)")
        } finally {
            runCatching { ws.cancel() }
        }
    }

    private fun extractError(rawBody: String, apiKey: String): Pair<String?, String>? {
        val err = runCatching { JSONObject(rawBody).optJSONObject("error") }.getOrNull() ?: return null
        val status = err.optString("status").takeIf { it.isNotBlank() }
        val message = sanitize(err.optString("message"), apiKey)
        return status to message
    }

    private fun sanitize(raw: String?, apiKey: String): String {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return ""
        val redacted = if (apiKey.isNotEmpty() && apiKey in text) {
            text.replace(apiKey, "[REDACTED]")
        } else {
            text
        }
        return redacted.take(160)
    }

    companion object {
        private const val MODELS_ENDPOINT =
            "https://generativelanguage.googleapis.com/v1beta/models?pageSize=100"
        private const val HEADER_API_KEY = "x-goog-api-key"
        private const val NORMAL_CLOSE_CODE = 1000
        private const val WS_HANDSHAKE_TIMEOUT_MS = 8_000L

        private val sharedProbeClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .build()
        }
    }
}
