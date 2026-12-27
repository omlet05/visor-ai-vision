package com.visorapps.aivision.service

import com.macedonga.visor.kit.protocol.ToolCall
import com.macedonga.visor.kit.protocol.ToolSpec
import com.visorapps.aivision.astra.TargetLanguage
import com.visorapps.aivision.domain.PhotoAnalysisMode
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * Declares Visor VDK Assistant tools (`Scope.ASSISTANT`) offered by Visor AI Vision so
 * Visor's assistant can query episodic visual memory, capture & describe scenes, or translate signs.
 */
object AssistantToolsRegistry {

    const val TOOL_RECALL_MEMORY = "vision_recall_memory"
    const val TOOL_DESCRIBE_NOW = "vision_describe_now"
    const val TOOL_TRANSLATE_NOW = "vision_translate_now"

    val SPECS: List<ToolSpec> = listOf(
        ToolSpec {
            name = TOOL_RECALL_MEMORY
            description = "Recall recent visual observations stored in local visual memory when the wearer asks what they saw earlier or where an item was placed."
            schema = buildJsonObject {
                put("type", "object")
                put(
                    "properties",
                    buildJsonObject {
                        put(
                            "query",
                            buildJsonObject {
                                put("type", "string")
                                put("description", "Question or keywords describing what to recall from recent visual observations.")
                            },
                        )
                    },
                )
                put("required", buildJsonArray { add(JsonPrimitive("query")) })
            }
        },
        ToolSpec {
            name = TOOL_DESCRIBE_NOW
            description = "Capture a high-resolution photo from the smart glasses right now and describe the scene or read visible text."
            schema = buildJsonObject {
                put("type", "object")
                put(
                    "properties",
                    buildJsonObject {
                        put(
                            "mode",
                            buildJsonObject {
                                put("type", "string")
                                put("description", "Optional mode: 'scene' for spatial description (default) or 'text' for offline OCR.")
                            },
                        )
                    },
                )
            }
        },
        ToolSpec {
            name = TOOL_TRANSLATE_NOW
            description = "Capture a high-resolution photo from the smart glasses right now, read visible text, and translate it into the target language."
            schema = buildJsonObject {
                put("type", "object")
                put(
                    "properties",
                    buildJsonObject {
                        put(
                            "target_language",
                            buildJsonObject {
                                put("type", "string")
                                put("description", "Optional ISO 639-1 language code such as 'fr', 'en', 'es', 'de', 'it', 'pt', 'ja', 'zh', 'ar'.")
                            },
                        )
                    },
                )
            }
        },
    )

    private const val MAX_ARG_LENGTH = 512

    fun extractStringArg(call: ToolCall, key: String): String? {
        val obj = call.arguments as? JsonObject ?: return null
        return runCatching { obj[key]?.jsonPrimitive?.contentOrNull }
            .getOrNull()
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.take(MAX_ARG_LENGTH)
    }

    fun extractPhotoMode(call: ToolCall): PhotoAnalysisMode {
        val raw = extractStringArg(call, "mode")?.lowercase() ?: return PhotoAnalysisMode.DESCRIBE_SCENE
        return when (raw) {
            "text", "ocr", "read", "read_text" -> PhotoAnalysisMode.READ_TEXT
            else -> PhotoAnalysisMode.DESCRIBE_SCENE
        }
    }

    fun extractTargetLanguage(call: ToolCall, fallback: TargetLanguage): TargetLanguage {
        val raw = extractStringArg(call, "target_language") ?: return fallback
        return TargetLanguage.fromCode(raw)
            ?: TargetLanguage.entries.firstOrNull {
                it.englishName.equals(raw, ignoreCase = true) || it.nativeName.equals(raw, ignoreCase = true)
            }
            ?: fallback
    }
}
