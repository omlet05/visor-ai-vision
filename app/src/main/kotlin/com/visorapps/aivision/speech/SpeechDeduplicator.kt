package com.visorapps.aivision.speech

import android.os.SystemClock
import java.text.Normalizer
import java.util.Locale

/**
 * Smart text deduplicator for real-time vision announcements.
 * Uses normalized token Jaccard and character-bigram Jaccard similarity to suppress
 * repetitive static announcements while speaking real scene changes immediately.
 */
class SpeechDeduplicator(
    private val similarityThreshold: Double = DEFAULT_SIMILARITY_THRESHOLD,
    private val repeatSuppressionMs: Long = DEFAULT_REPEAT_SUPPRESSION_MS,
    private val clockMs: () -> Long = { SystemClock.elapsedRealtime() },
) {
    private var lastNormalized: String = ""
    private var lastTokens: Set<String> = emptySet()
    private var lastBigrams: Set<String> = emptySet()
    private var lastSpokenMs: Long = 0L

    @Synchronized
    fun reset() {
        lastNormalized = ""
        lastTokens = emptySet()
        lastBigrams = emptySet()
        lastSpokenMs = 0L
    }

    @Synchronized
    fun shouldSpeak(candidate: String): Boolean {
        val normalized = normalize(candidate)
        if (normalized.isEmpty()) return false

        val now = clockMs()
        val tokens = tokenize(normalized)
        val bigrams = charBigrams(normalized)

        if (lastNormalized.isNotEmpty() && (now - lastSpokenMs) < repeatSuppressionMs) {
            if (normalized == lastNormalized) return false
            val tokenSim = jaccard(tokens, lastTokens)
            val bigramSim = jaccard(bigrams, lastBigrams)
            val combined = maxOf(tokenSim, bigramSim)
            if (combined >= similarityThreshold) {
                return false
            }
        }

        lastNormalized = normalized
        lastTokens = tokens
        lastBigrams = bigrams
        lastSpokenMs = now
        return true
    }

    companion object {
        const val DEFAULT_SIMILARITY_THRESHOLD = 0.72
        const val DEFAULT_REPEAT_SUPPRESSION_MS = 18_000L

        private val DIACRITICS_REGEX = Regex("\\p{InCombiningDiacriticalMarks}+")
        private val NON_ALNUM_REGEX = Regex("[^\\p{L}\\p{N}\\s]+")
        private val MULTI_SPACE_REGEX = Regex("\\s+")

        fun normalize(text: String): String {
            val decomposed = Normalizer.normalize(text, Normalizer.Form.NFD)
            val noAccents = DIACRITICS_REGEX.replace(decomposed, "")
            val lowered = noAccents.lowercase(Locale.ROOT)
            val cleaned = NON_ALNUM_REGEX.replace(lowered, " ")
            return MULTI_SPACE_REGEX.replace(cleaned, " ").trim()
        }

        private fun tokenize(normalized: String): Set<String> =
            normalized.split(' ').filter { it.isNotEmpty() }.toSet()

        private fun charBigrams(normalized: String): Set<String> {
            val compact = normalized.replace(" ", "")
            if (compact.length < 2) return setOf(compact)
            val result = HashSet<String>(compact.length)
            for (i in 0 until compact.length - 1) {
                result.add(compact.substring(i, i + 2))
            }
            return result
        }

        private fun jaccard(a: Set<String>, b: Set<String>): Double {
            if (a.isEmpty() && b.isEmpty()) return 1.0
            if (a.isEmpty() || b.isEmpty()) return 0.0
            var intersection = 0
            val (smaller, larger) = if (a.size <= b.size) a to b else b to a
            for (item in smaller) {
                if (item in larger) intersection++
            }
            val union = a.size + b.size - intersection
            return if (union == 0) 0.0 else intersection.toDouble() / union.toDouble()
        }
    }
}
