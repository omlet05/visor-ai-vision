package com.visorapps.aivision.service

import com.macedonga.visor.kit.protocol.VoiceRequest
import java.text.Normalizer
import java.util.Locale

enum class VoiceIntent {
    DESCRIBE_SCENE,
    READ_TEXT,
    START_LIVE,
    STOP_LIVE,
    LOCAL_AI_QUERY,
}

/**
 * Unified bilingual (French & English) voice router classifying BOTH Vision commands
 * and direct Local AI questions inside a single VDK session.
 */
object VoiceCommandRouter {

    val VISION_PHRASES: List<String> = listOf(
        "vision",
        "décris",
        "decris",
        "lis",
        "read text",
        "describe",
        "live vision",
        "vision en direct",
        "stop vision",
        "arrête vision",
    )

    val LOCAL_AI_PHRASES: List<String> = listOf(
        "local ai",
        "ia locale",
        "nano",
    )

    val PHRASES: List<String> = VISION_PHRASES + LOCAL_AI_PHRASES

    private val DIACRITICS_REGEX = Regex("\\p{InCombiningDiacriticalMarks}+")
    private val NORMALIZED_LOCAL_AI_PREFIXES = listOf("local ai", "ia locale", "nano")

    fun classify(request: VoiceRequest): VoiceIntent = classifyText(request.text, request.phrase)

    fun classifyText(text: String, matchedPhrase: String = ""): VoiceIntent {
        val normPhrase = normalize(matchedPhrase).trim()
        val normText = normalize(text).trim()

        if (normPhrase in NORMALIZED_LOCAL_AI_PREFIXES ||
            NORMALIZED_LOCAL_AI_PREFIXES.any { prefix ->
                normText == prefix || normText.startsWith("$prefix ")
            }
        ) {
            return VoiceIntent.LOCAL_AI_QUERY
        }

        val combined = "$normPhrase $normText"
        if (containsAny(combined, "stop", "arrete", "coupe", "ferme", "termine", "end live", "quit")) {
            return VoiceIntent.STOP_LIVE
        }
        if (containsAny(combined, "live", "direct", "continu", "guide", "guidance", "temps reel")) {
            return VoiceIntent.START_LIVE
        }
        if (containsAny(combined, "lis", "lire", "texte", "read", "text", "ocr", "etiquette", "label", "prix", "price")) {
            return VoiceIntent.READ_TEXT
        }
        return VoiceIntent.DESCRIBE_SCENE
    }

    /** Strips a leading local-AI wake phrase ("local ai", "ia locale", "nano") for cleaner LLM prompts. */
    fun extractLocalAiPrompt(rawText: String): String {
        val trimmed = rawText.trim()
        val lowered = trimmed.lowercase(Locale.ROOT)
        for (prefix in listOf("local ai", "ia locale", "nano")) {
            if (lowered.startsWith(prefix)) {
                val remainder = trimmed.substring(prefix.length).trimStart(' ', ',', ':', '-', '—')
                if (remainder.isNotBlank()) return remainder
            }
        }
        return trimmed
    }

    private fun containsAny(haystack: String, vararg needles: String): Boolean =
        needles.any { needle -> haystack.contains(needle) }

    private fun normalize(input: String): String {
        val decomposed = Normalizer.normalize(input, Normalizer.Form.NFD)
        return DIACRITICS_REGEX.replace(decomposed, "").lowercase(Locale.ROOT)
    }
}
