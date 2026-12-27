package com.visorapps.aivision.astra

import android.util.Log
import com.visorapps.aivision.domain.ChatMessage
import com.visorapps.aivision.domain.ChatRequest
import com.visorapps.aivision.domain.ChatRole
import com.visorapps.aivision.domain.NoBackendAvailableException
import com.visorapps.aivision.engine.HybridRouter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import java.text.Normalizer
import java.util.Locale

enum class TargetLanguage(
    val code: String,
    val englishName: String,
    val nativeName: String,
) {
    FRENCH("fr", "French", "Français"),
    ENGLISH("en", "English", "English"),
    SPANISH("es", "Spanish", "Español"),
    GERMAN("de", "German", "Deutsch"),
    ITALIAN("it", "Italian", "Italiano"),
    PORTUGUESE("pt", "Portuguese", "Português"),
    JAPANESE("ja", "Japanese", "日本語"),
    CHINESE("zh", "Chinese", "中文"),
    ARABIC("ar", "Arabic", "العربية");

    companion object {
        fun defaultForLocale(locale: Locale = Locale.getDefault()): TargetLanguage {
            val languageCode = locale.language.lowercase(Locale.ROOT)
            return entries.firstOrNull { it.code == languageCode } ?: ENGLISH
        }

        fun fromCode(code: String?): TargetLanguage? {
            val clean = code?.trim()?.lowercase(Locale.ROOT) ?: return null
            return entries.firstOrNull { it.code == clean }
        }
    }
}

data class TranslationResult(
    val originalText: String,
    val translatedText: String,
    val backendLabel: String,
)

/**
 * Dual-mode local/hybrid translator for smart glasses:
 * 1. Camera Text Translation ([translateOcrText]) — translates foreign signs, menus, and labels
 *    while staying silent (`null`) on native-language text or numeric/symbol OCR noise.
 * 2. Spoken Utterance Translation ([translateSpoken]) — streams translated sentences through
 *    [chunkIntoSpokenSentences] for near-instant spoken interpretation.
 */
class LiveTranslator {

    suspend fun translateOcrText(
        rawText: String,
        target: TargetLanguage,
        hybridRouter: HybridRouter,
    ): TranslationResult? = Companion.translateOcrText(rawText, target, hybridRouter)

    fun translateSpoken(
        utterance: String,
        target: TargetLanguage,
        hybridRouter: HybridRouter,
    ): Flow<String> = Companion.translateSpoken(utterance, target, hybridRouter)

    companion object {
        private const val TAG = "LiveTranslator"
        private const val SAME_LANGUAGE_SENTINEL = "SAME_LANGUAGE"
        private const val MIN_OCR_LETTER_COUNT = 3
        private const val MAX_OCR_INPUT_CHARS = 800
        private const val MAX_SPOKEN_INPUT_CHARS = 1_200
        private const val OCR_MAX_TOKENS = 220
        private const val SPOKEN_MAX_TOKENS = 320

        private val COMBINING_MARKS_REGEX = Regex("\\p{Mn}+")
        private val NON_ALNUM_REGEX = Regex("[^\\p{L}\\p{N}\\s]+")
        private val MULTI_SPACE_REGEX = Regex("\\s+")
        private val NON_LETTER_OR_UNDERSCORE_REGEX = Regex("[^A-Z_]")

        /**
         * Translates OCR text captured from the glasses camera into [target].
         *
         * Returns `null` when [rawText] is trivial noise (`< 3` letters), is already written in
         * [target], or no local/hybrid inference backend is currently ready.
         */
        suspend fun translateOcrText(
            rawText: String,
            target: TargetLanguage,
            hybridRouter: HybridRouter,
        ): TranslationResult? {
            val cleanedInput = MULTI_SPACE_REGEX.replace(rawText.trim(), " ")
            if (countLetters(cleanedInput) < MIN_OCR_LETTER_COUNT) {
                return null
            }

            val boundedInput = cleanedInput.take(MAX_OCR_INPUT_CHARS)
            val systemPrompt =
                "You are a concise smart-glasses text translator for a blind or low-vision wearer. " +
                    "Translate the sign, menu, or label text into natural spoken ${target.englishName}. " +
                    "If the text is already in ${target.englishName}, reply literally with $SAME_LANGUAGE_SENTINEL and nothing else. " +
                    "Output ONLY the spoken translation (or $SAME_LANGUAGE_SENTINEL), with no quotes, no commentary, and no Markdown."

            val request = ChatRequest(
                messages = listOf(
                    ChatMessage(
                        role = ChatRole.USER,
                        text = boundedInput,
                    ),
                ),
                systemPrompt = systemPrompt,
                stream = false,
                maxTokens = OCR_MAX_TOKENS,
                temperature = 0.1f,
            )

            val completion = try {
                hybridRouter.completeWithMetadata(request)
            } catch (e: CancellationException) {
                throw e
            } catch (e: NoBackendAvailableException) {
                Log.i(TAG, "OCR translation skipped: no backend available")
                return null
            } catch (e: Exception) {
                Log.w(TAG, "OCR translation failed: ${e.javaClass.simpleName}")
                return null
            }

            val translated = StreamingSentenceBuffer.stripMarkdownForSpeech(completion.text)
                .trim(' ', '\n', '\r', '\t', '"', '\'', '«', '»', '“', '”')
            if (translated.isEmpty() || isSameLanguageResponse(translated)) {
                return null
            }

            // Suppress echoing untranslated proper nouns/identical native text in live mode.
            if (normalizeForComparison(translated) == normalizeForComparison(boundedInput)) {
                return null
            }

            return TranslationResult(
                originalText = cleanedInput,
                translatedText = translated,
                backendLabel = completion.backendLabel,
            )
        }

        /**
         * Translates a spoken utterance into [target] and streams clean, complete spoken
         * sentences through [chunkIntoSpokenSentences] for low-latency TTS delivery.
         */
        fun translateSpoken(
            utterance: String,
            target: TargetLanguage,
            hybridRouter: HybridRouter,
        ): Flow<String> {
            val cleanedInput = MULTI_SPACE_REGEX.replace(utterance.trim(), " ")
            if (cleanedInput.isEmpty() || countLettersOrDigits(cleanedInput) < 2) {
                return emptyFlow()
            }

            val boundedInput = cleanedInput.take(MAX_SPOKEN_INPUT_CHARS)
            val systemPrompt =
                "You are a fast simultaneous interpreter speaking through smart glasses. " +
                    "Translate the user's spoken utterance into natural, clear spoken ${target.englishName}. " +
                    "If it is already in ${target.englishName}, simply restate it cleanly in ${target.englishName}. " +
                    "Output ONLY the spoken translation in clear sentences, with no preamble, no labels, and no Markdown."

            val request = ChatRequest(
                messages = listOf(
                    ChatMessage(
                        role = ChatRole.USER,
                        text = boundedInput,
                    ),
                ),
                systemPrompt = systemPrompt,
                stream = true,
                maxTokens = SPOKEN_MAX_TOKENS,
                temperature = 0.2f,
            )

            return hybridRouter.streamCompletion(request).chunkIntoSpokenSentences()
        }

        private fun countLetters(text: String): Int {
            var count = 0
            for (ch in text) {
                if (ch.isLetter()) count++
            }
            return count
        }

        private fun countLettersOrDigits(text: String): Int {
            var count = 0
            for (ch in text) {
                if (ch.isLetterOrDigit()) count++
            }
            return count
        }

        private fun isSameLanguageResponse(cleaned: String): Boolean {
            val upper = cleaned.uppercase(Locale.ROOT)
            if (upper == SAME_LANGUAGE_SENTINEL || upper.startsWith(SAME_LANGUAGE_SENTINEL)) {
                return true
            }
            val tokenOnly = NON_LETTER_OR_UNDERSCORE_REGEX.replace(upper, "")
            return tokenOnly == SAME_LANGUAGE_SENTINEL || tokenOnly == "SAMELANGUAGE"
        }

        private fun normalizeForComparison(text: String): String {
            val decomposed = Normalizer.normalize(text, Normalizer.Form.NFD)
            val stripped = COMBINING_MARKS_REGEX.replace(decomposed, "")
            val lowered = stripped.lowercase(Locale.ROOT)
            val alnum = NON_ALNUM_REGEX.replace(lowered, " ")
            return MULTI_SPACE_REGEX.replace(alnum, " ").trim()
        }
    }
}
