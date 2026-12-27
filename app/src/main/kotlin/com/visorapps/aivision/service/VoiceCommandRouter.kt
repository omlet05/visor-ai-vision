package com.visorapps.aivision.service

import com.macedonga.visor.kit.protocol.VoiceRequest
import java.text.Normalizer
import java.util.Locale

enum class VoiceIntent {
    DESCRIBE_SCENE,
    READ_TEXT,
    TRANSLATE_PHOTO,
    RECALL_MEMORY,
    START_GEMINI_LIVE,
    START_VOICE_TRANSLATE,
    START_LIVE,
    STOP_LIVE,
    LOCAL_AI_QUERY,
}

/**
 * Unified bilingual (French & English) voice router classifying Vision, Astra Local,
 * Visual Memory Recall, Live Translation, Gemini Live, and Local AI queries.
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
        "traduis",
        "traduire",
        "translate",
        "translate sign",
        "souviens-toi",
        "mémoire",
        "où sont",
        "qu'est-ce que j'ai vu",
        "what did i see",
        "where did i put",
        "recall",
        "gemini live",
        "astra live",
        "mode astra",
        "live astra",
        "traduction vocale",
        "voice translate",
        "interprète",
    )

    val LOCAL_AI_PHRASES: List<String> = listOf(
        "local ai",
        "ia locale",
        "nano",
    )

    val PHRASES: List<String> = VISION_PHRASES + LOCAL_AI_PHRASES

    private val DIACRITICS_REGEX = Regex("\\p{InCombiningDiacriticalMarks}+")
    private val NON_WORD_REGEX = Regex("[^a-z0-9]+")
    private val NORMALIZED_LOCAL_AI_PREFIXES = listOf("local ai", "ia locale", "nano")
    private val LIVE_START_PHRASES = setOf("live vision", "vision en direct")

    private val STOP_LIVE_KEYWORDS = listOf(
        "stop",
        "arrete",
        "termine",
        "end live",
        "quit",
        "ferme vision",
        "ferme la vision",
        "ferme le direct",
        "coupe vision",
        "coupe la vision",
        "coupe le direct",
    )
    private val GEMINI_LIVE_KEYWORDS = listOf("gemini live", "astra live", "mode astra", "live astra")
    private val VOICE_TRANSLATE_KEYWORDS = listOf("traduction vocale", "voice translate", "interprete")
    private val RECALL_MEMORY_KEYWORDS = listOf(
        "souviens toi",
        "memoire",
        "ou sont",
        "qu est ce que j ai vu",
        "what did i see",
        "where did i put",
        "recall",
    )
    private val TRANSLATE_PHOTO_KEYWORDS = listOf("traduis", "traduire", "translate")
    private val START_LIVE_KEYWORDS = listOf(
        "live vision",
        "start live",
        "start live vision",
        "vision en direct",
        "mode direct",
        "vision continue",
        "mode continu",
        "temps reel",
        "live guidance",
        "guidage en direct",
        "guidage continu",
        "demarre vision",
        "lance vision",
        "lance le direct",
    )
    private val READ_TEXT_KEYWORDS = listOf(
        "lis",
        "lire",
        "texte",
        "read",
        "text",
        "ocr",
        "etiquette",
        "label",
        "prix",
        "price",
    )

    fun classify(request: VoiceRequest): VoiceIntent = classifyText(request.text, request.phrase)

    fun classifyText(text: String, matchedPhrase: String = ""): VoiceIntent {
        val normPhrase = normalizeTokens(matchedPhrase)
        val normText = normalizeTokens(text)

        if (normPhrase in NORMALIZED_LOCAL_AI_PREFIXES ||
            NORMALIZED_LOCAL_AI_PREFIXES.any { prefix ->
                normText == prefix || normText.startsWith("$prefix ")
            }
        ) {
            return VoiceIntent.LOCAL_AI_QUERY
        }

        val combined = listOf(normPhrase, normText)
            .filter { it.isNotEmpty() }
            .joinToString(" ")

        if (containsAnyWord(combined, STOP_LIVE_KEYWORDS)) {
            return VoiceIntent.STOP_LIVE
        }
        if (containsAnyWord(combined, GEMINI_LIVE_KEYWORDS)) {
            return VoiceIntent.START_GEMINI_LIVE
        }
        if (containsAnyWord(combined, VOICE_TRANSLATE_KEYWORDS)) {
            return VoiceIntent.START_VOICE_TRANSLATE
        }
        if (containsAnyWord(combined, RECALL_MEMORY_KEYWORDS)) {
            return VoiceIntent.RECALL_MEMORY
        }
        if (containsAnyWord(combined, TRANSLATE_PHOTO_KEYWORDS)) {
            return VoiceIntent.TRANSLATE_PHOTO
        }
        if (normPhrase in LIVE_START_PHRASES || containsAnyWord(combined, START_LIVE_KEYWORDS)) {
            return VoiceIntent.START_LIVE
        }
        if (containsAnyWord(combined, READ_TEXT_KEYWORDS)) {
            return VoiceIntent.READ_TEXT
        }
        return VoiceIntent.DESCRIBE_SCENE
    }

    /** Strips a leading local-AI wake phrase ("local ai", "ia locale", "nano") case/accent-insensitively. */
    fun extractLocalAiPrompt(rawText: String): String {
        val trimmed = rawText.trim()
        if (trimmed.isEmpty()) return trimmed

        for (prefix in NORMALIZED_LOCAL_AI_PREFIXES) {
            val endIndex = matchLeadingPhraseEndIndex(trimmed, prefix) ?: continue
            val remainder = trimmed.substring(endIndex).trimStart(' ', ',', ':', '-', '—', ';', '.')
            if (remainder.isNotBlank()) return remainder
        }
        return trimmed
    }

    private fun matchLeadingPhraseEndIndex(raw: String, normalizedPrefix: String): Int? {
        val targetWords = normalizedPrefix.split(' ')
        var idx = 0
        val len = raw.length
        for ((wordIndex, target) in targetWords.withIndex()) {
            while (idx < len && !raw[idx].isLetterOrDigit()) {
                idx++
            }
            val start = idx
            while (idx < len && raw[idx].isLetterOrDigit()) {
                idx++
            }
            if (start == idx) return null
            val wordNorm = normalizeTokens(raw.substring(start, idx))
            if (wordNorm != target) return null
            if (wordIndex == targetWords.lastIndex) {
                // Must end at string end or a non-word boundary (never strip "nano" from "nanotechnology").
                return if (idx == len || !raw[idx].isLetterOrDigit()) idx else null
            }
        }
        return null
    }

    private fun containsAnyWord(normalizedHaystack: String, needles: List<String>): Boolean {
        if (normalizedHaystack.isEmpty()) return false
        val padded = " $normalizedHaystack "
        return needles.any { needle -> padded.contains(" $needle ") }
    }

    private fun normalizeTokens(input: String): String {
        if (input.isBlank()) return ""
        val decomposed = Normalizer.normalize(input, Normalizer.Form.NFD)
        val ascii = DIACRITICS_REGEX.replace(decomposed, "").lowercase(Locale.ROOT)
        return NON_WORD_REGEX.replace(ascii, " ").trim()
    }
}
