package com.visorapps.aivision.vision

import android.os.SystemClock
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.nio.charset.StandardCharsets

sealed interface ExternalVlmResult {
    data class Success(val text: String, val durationMs: Long) : ExternalVlmResult
    data class Unreachable(val reason: String) : ExternalVlmResult
    data class HttpError(val code: Int, val reason: String) : ExternalVlmResult
    data class ParseError(val reason: String) : ExternalVlmResult
}

sealed interface ConnectionTestResult {
    data class Reachable(val httpCode: Int) : ConnectionTestResult
    data class Failed(val reason: String) : ConnectionTestResult
}

/**
 * Optional OpenAI-compatible HTTP VLM client used ONLY when the user explicitly selects
 * an external/LAN VLM server instead of the default in-process Hybrid AI engine.
 * Never logs API keys or Authorization headers.
 */
class ExternalVlmClient {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    suspend fun analyze(
        jpegBytes: ByteArray,
        mode: VlmPromptMode,
        baseUrl: String,
        model: String,
        apiKey: String?,
        ocrContext: String? = null,
        readTimeoutMs: Int = defaultTimeoutFor(mode),
        isFrench: Boolean = VisionPrompts.isFrenchLocale(),
    ): ExternalVlmResult = withContext(Dispatchers.IO) {
        val startMs = SystemClock.elapsedRealtime()
        val endpoint = buildChatCompletionsUrl(baseUrl)

        val base64Image = Base64.encodeToString(jpegBytes, Base64.NO_WRAP)
        val requestBody = buildRequestJson(
            model = model,
            mode = mode,
            isFrench = isFrench,
            base64Image = base64Image,
            ocrContext = ocrContext,
        )

        var connection: HttpURLConnection? = null
        try {
            connection = (URI(endpoint).toURL().openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = readTimeoutMs
                doInput = true
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("Accept", "application/json")
                val cleanKey = apiKey?.trim().orEmpty()
                if (cleanKey.isNotEmpty()) {
                    setRequestProperty("Authorization", "Bearer $cleanKey")
                }
            }

            connection.outputStream.use { os ->
                os.write(requestBody.toByteArray(StandardCharsets.UTF_8))
                os.flush()
            }

            val statusCode = connection.responseCode
            val stream = if (statusCode in 200..299) {
                connection.inputStream
            } else {
                connection.errorStream
            }
            val bodyText = stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }.orEmpty()
            val elapsed = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(0L)

            if (statusCode !in 200..299) {
                val errorSummary = extractErrorMessage(bodyText) ?: "HTTP $statusCode"
                return@withContext ExternalVlmResult.HttpError(code = statusCode, reason = errorSummary)
            }

            val parsed = extractAssistantText(bodyText)
            if (parsed.isNullOrBlank()) {
                return@withContext ExternalVlmResult.ParseError("Empty response")
            }

            ExternalVlmResult.Success(
                text = VisionPrompts.cleanForSpeech(parsed),
                durationMs = elapsed,
            )
        } catch (e: IOException) {
            ExternalVlmResult.Unreachable(e.javaClass.simpleName)
        } catch (e: Exception) {
            ExternalVlmResult.Unreachable(e.javaClass.simpleName)
        } finally {
            connection?.disconnect()
        }
    }

    suspend fun testConnection(
        baseUrl: String,
        apiKey: String?,
    ): ConnectionTestResult = withContext(Dispatchers.IO) {
        val modelsUrl = buildModelsUrl(baseUrl)
        var connection: HttpURLConnection? = null
        try {
            connection = (URI(modelsUrl).toURL().openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = TEST_READ_TIMEOUT_MS
                setRequestProperty("Accept", "application/json")
                val cleanKey = apiKey?.trim().orEmpty()
                if (cleanKey.isNotEmpty()) {
                    setRequestProperty("Authorization", "Bearer $cleanKey")
                }
            }
            val code = connection.responseCode
            if (code in 200..499) {
                ConnectionTestResult.Reachable(code)
            } else {
                ConnectionTestResult.Failed("HTTP $code")
            }
        } catch (e: Exception) {
            ConnectionTestResult.Failed(e.message?.take(80) ?: e.javaClass.simpleName)
        } finally {
            connection?.disconnect()
        }
    }

    private fun buildRequestJson(
        model: String,
        mode: VlmPromptMode,
        isFrench: Boolean,
        base64Image: String,
        ocrContext: String?,
    ): String {
        val systemPrompt = VisionPrompts.systemPrompt(mode, isFrench)
        val userPrompt = VisionPrompts.userPrompt(mode, ocrContext, isFrench)
        val maxTokens = VisionPrompts.maxTokensFor(mode)

        val payload = buildJsonObject {
            put("model", model)
            put("max_tokens", maxTokens)
            put("temperature", 0.2)
            put("stream", false)
            put(
                "messages",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put("role", "system")
                            put("content", systemPrompt)
                        },
                    )
                    add(
                        buildJsonObject {
                            put("role", "user")
                            put(
                                "content",
                                buildJsonArray {
                                    add(
                                        buildJsonObject {
                                            put("type", "text")
                                            put("text", userPrompt)
                                        },
                                    )
                                    add(
                                        buildJsonObject {
                                            put("type", "image_url")
                                            put(
                                                "image_url",
                                                buildJsonObject {
                                                    put("url", "data:image/jpeg;base64,$base64Image")
                                                },
                                            )
                                        },
                                    )
                                },
                            )
                        },
                    )
                },
            )
        }
        return payload.toString()
    }

    private fun extractAssistantText(body: String): String? = runCatching {
        val root = json.parseToJsonElement(body).jsonObject
        val choices = root["choices"]?.jsonArray ?: return null
        val first = choices.firstOrNull()?.jsonObject ?: return null
        val message = first["message"]?.jsonObject ?: return null
        val content = message["content"] ?: return null
        when (content) {
            is JsonPrimitive -> content.contentOrNull
            is JsonArray -> content.mapNotNull { item ->
                (item as? JsonObject)?.get("text")?.jsonPrimitive?.contentOrNull
            }.joinToString(" ").takeIf { it.isNotBlank() }
            else -> null
        }
    }.getOrNull()

    private fun extractErrorMessage(body: String): String? = runCatching {
        val root = json.parseToJsonElement(body).jsonObject
        val error = root["error"]
        when (error) {
            is JsonObject -> error["message"]?.jsonPrimitive?.contentOrNull?.take(120)
            is JsonPrimitive -> error.contentOrNull?.take(120)
            else -> null
        }
    }.getOrNull()

    private fun buildChatCompletionsUrl(baseUrl: String): String {
        val trimmed = baseUrl.trim().trimEnd('/')
        return when {
            trimmed.endsWith("/chat/completions", ignoreCase = true) -> trimmed
            trimmed.endsWith("/v1", ignoreCase = true) -> "$trimmed/chat/completions"
            else -> "$trimmed/chat/completions"
        }
    }

    private fun buildModelsUrl(baseUrl: String): String {
        val trimmed = baseUrl.trim().trimEnd('/')
        return when {
            trimmed.endsWith("/chat/completions", ignoreCase = true) ->
                trimmed.removeSuffix("/chat/completions") + "/models"
            else -> "$trimmed/models"
        }
    }

    private fun defaultTimeoutFor(mode: VlmPromptMode): Int = when (mode) {
        VlmPromptMode.LIVE_GUIDANCE -> LIVE_READ_TIMEOUT_MS
        VlmPromptMode.DESCRIBE_SCENE, VlmPromptMode.READ_TEXT -> PHOTO_READ_TIMEOUT_MS
    }

    private companion object {
        const val CONNECT_TIMEOUT_MS = 5_000
        const val PHOTO_READ_TIMEOUT_MS = 25_000
        const val LIVE_READ_TIMEOUT_MS = 10_000
        const val TEST_READ_TIMEOUT_MS = 5_000
    }
}
