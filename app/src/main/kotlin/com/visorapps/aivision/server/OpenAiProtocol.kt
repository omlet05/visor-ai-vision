package com.visorapps.aivision.server

import com.visorapps.aivision.domain.ChatMessage
import com.visorapps.aivision.domain.ChatRequest
import com.visorapps.aivision.domain.ChatRole
import com.visorapps.aivision.domain.ImageUtils
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

val OpenAiJson: Json = Json {
    ignoreUnknownKeys = true
    isLenient = true
    explicitNulls = false
    encodeDefaults = true
}

@Serializable
data class ModelsListResponse(
    val `object`: String = "list",
    val data: List<ModelDescriptor>,
)

@Serializable
data class ModelDescriptor(
    val id: String,
    val `object`: String = "model",
    val created: Long = 1735689600L,
    @SerialName("owned_by")
    val ownedBy: String,
)

@Serializable
data class HealthResponse(
    val status: String = "ok",
    @SerialName("server_running")
    val serverRunning: Boolean,
    val host: String,
    val port: Int,
    @SerialName("screen_locked")
    val screenLocked: Boolean,
    @SerialName("routing_policy")
    val routingPolicy: String,
    @SerialName("aicore_status")
    val aiCoreStatus: String,
    @SerialName("litertlm_status")
    val liteRtStatus: String,
    @SerialName("litertlm_model")
    val liteRtModel: String? = null,
    @SerialName("litertlm_vision")
    val liteRtVision: Boolean = false,
    @SerialName("last_backend")
    val lastBackend: String? = null,
    @SerialName("last_fallback_reason")
    val lastFallbackReason: String? = null,
    @SerialName("last_latency_ms")
    val lastLatencyMs: Long? = null,
)

@Serializable
data class ChatCompletionRequestDto(
    val model: String? = null,
    val messages: List<ChatMessageDto> = emptyList(),
    val stream: Boolean = false,
    val temperature: Float? = null,
    @SerialName("max_tokens")
    val maxTokens: Int? = null,
    @SerialName("max_completion_tokens")
    val maxCompletionTokens: Int? = null,
    val tools: JsonElement? = null,
    @SerialName("tool_choice")
    val toolChoice: JsonElement? = null,
)

@Serializable
data class ChatMessageDto(
    val role: String,
    val content: JsonElement? = null,
)

@Serializable
data class ChatCompletionResponseDto(
    val id: String,
    val `object`: String = "chat.completion",
    val created: Long,
    val model: String,
    val choices: List<ChatChoiceDto>,
    val usage: UsageDto,
)

@Serializable
data class ChatChoiceDto(
    val index: Int = 0,
    val message: AssistantMessageDto,
    @SerialName("finish_reason")
    val finishReason: String = "stop",
)

@Serializable
data class AssistantMessageDto(
    val role: String = "assistant",
    val content: String,
)

@Serializable
data class UsageDto(
    @SerialName("prompt_tokens")
    val promptTokens: Int,
    @SerialName("completion_tokens")
    val completionTokens: Int,
    @SerialName("total_tokens")
    val totalTokens: Int,
)

@Serializable
data class ChatCompletionChunkDto(
    val id: String,
    val `object`: String = "chat.completion.chunk",
    val created: Long,
    val model: String,
    val choices: List<ChunkChoiceDto>,
)

@Serializable
data class ChunkChoiceDto(
    val index: Int = 0,
    val delta: ChunkDeltaDto,
    @SerialName("finish_reason")
    val finishReason: String? = null,
)

@Serializable
data class ChunkDeltaDto(
    val role: String? = null,
    val content: String? = null,
)

@Serializable
data class OpenAiErrorEnvelope(
    val error: OpenAiErrorBody,
)

@Serializable
data class OpenAiErrorBody(
    val message: String,
    val type: String,
    val code: String? = null,
)

/** Converts an OpenAI Chat Completions payload (text or multimodal array parts) into [ChatRequest]. */
fun ChatCompletionRequestDto.toDomainRequest(): ChatRequest {
    val parsedMessages = ArrayList<ChatMessage>(messages.size)
    val systemParts = ArrayList<String>()

    for (dto in messages) {
        val (text, images) = extractMessageContent(dto.content)
        when (dto.role.trim().lowercase()) {
            "system", "developer" -> {
                if (text.isNotBlank()) systemParts += text
            }
            "assistant" -> {
                if (text.isNotEmpty() || images.isNotEmpty()) {
                    parsedMessages += ChatMessage(ChatRole.ASSISTANT, text, images)
                }
            }
            "tool" -> {
                if (text.isNotBlank()) {
                    parsedMessages += ChatMessage(ChatRole.USER, "Tool result: $text", images)
                }
            }
            else -> {
                parsedMessages += ChatMessage(ChatRole.USER, text, images)
            }
        }
    }

    val effectiveMaxTokens = (maxCompletionTokens ?: maxTokens ?: DEFAULT_MAX_TOKENS).coerceIn(1, 4096)
    return ChatRequest(
        messages = parsedMessages,
        systemPrompt = systemParts.joinToString("\n\n").takeIf { it.isNotBlank() },
        images = emptyList(),
        stream = stream,
        maxTokens = effectiveMaxTokens,
        temperature = temperature,
        requestedModel = model,
    )
}

private fun extractMessageContent(element: JsonElement?): Pair<String, List<ByteArray>> {
    if (element == null) return "" to emptyList()
    return when (element) {
        is JsonPrimitive -> (element.contentOrNull.orEmpty()) to emptyList()
        is JsonArray -> {
            val textBuilder = StringBuilder()
            val images = ArrayList<ByteArray>()
            for (item in element) {
                val obj = item as? JsonObject ?: continue
                val type = obj["type"]?.jsonPrimitive?.contentOrNull?.lowercase()
                when (type) {
                    "text", "input_text" -> {
                        val txt = obj["text"]?.jsonPrimitive?.contentOrNull
                        if (!txt.isNullOrEmpty()) {
                            if (textBuilder.isNotEmpty()) textBuilder.append('\n')
                            textBuilder.append(txt)
                        }
                    }
                    "image_url", "input_image" -> {
                        val urlField = obj["image_url"]
                        val rawUrl = when (urlField) {
                            is JsonPrimitive -> urlField.contentOrNull
                            is JsonObject -> urlField["url"]?.jsonPrimitive?.contentOrNull
                            else -> obj["url"]?.jsonPrimitive?.contentOrNull
                        }
                        if (!rawUrl.isNullOrBlank()) {
                            ImageUtils.decodeDataUri(rawUrl)?.let { images += it }
                        }
                    }
                }
            }
            textBuilder.toString() to images
        }
        is JsonObject -> (element["text"]?.jsonPrimitive?.contentOrNull.orEmpty()) to emptyList()
    }
}

private const val DEFAULT_MAX_TOKENS = 512
