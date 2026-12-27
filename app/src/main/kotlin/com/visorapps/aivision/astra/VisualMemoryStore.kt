package com.visorapps.aivision.astra

import android.util.Log
import com.visorapps.aivision.domain.ChatMessage
import com.visorapps.aivision.domain.ChatRequest
import com.visorapps.aivision.domain.ChatRole
import com.visorapps.aivision.domain.NoBackendAvailableException
import com.visorapps.aivision.engine.HybridRouter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.Normalizer
import java.util.Locale

data class VisualMemoryEntry(
    val id: Long,
    val timestampMs: Long,
    val mode: String,
    val description: String,
    val ocrText: String? = null,
    val backendLabel: String? = null,
)

data class RecallResult(
    val answer: String,
    val matchedEntries: List<VisualMemoryEntry>,
    val backendLabel: String?,
    val usedLlm: Boolean,
)

/**
 * Thread-safe episodic visual memory ring buffer retaining recent glasses observations
 * (default: last 15 minutes, max 60 entries) for grounded spatial/object recall via
 * local [HybridRouter] or cloud Gemini Live tool calls (`vision_recall_memory`).
 */
class VisualMemoryStore(
    private val retentionMs: Long = DEFAULT_RETENTION_MS,
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    private val dedupWindowMs: Long = DEFAULT_DEDUP_WINDOW_MS,
    private val dedupJaccardThreshold: Double = DEFAULT_DEDUP_JACCARD_THRESHOLD,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val lock = Any()
    private val buffer = ArrayDeque<VisualMemoryEntry>(maxEntries.coerceAtLeast(1))
    private var nextId: Long = 1L

    private val _entries = MutableStateFlow<List<VisualMemoryEntry>>(emptyList())

    /** Observable snapshot of retained visual memories ordered newest-first. */
    val entries: StateFlow<List<VisualMemoryEntry>> = _entries.asStateFlow()

    /**
     * Records a new visual observation into the ring buffer.
     *
     * Prunes entries older than [retentionMs], suppresses near-identical static repeats
     * (normalized token Jaccard >= [dedupJaccardThreshold] within [dedupWindowMs]),
     * appends the new entry, and trims to [maxEntries].
     *
     * @return `true` if a new entry was stored, `false` if empty or deduplicated.
     */
    fun record(
        description: String,
        ocrText: String? = null,
        mode: String,
        backendLabel: String? = null,
        nowMs: Long = clockMs(),
    ): Boolean {
        val cleanDescription = description.trim()
        val cleanOcr = ocrText?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanDescription.isEmpty() && cleanOcr == null) return false

        val cleanMode = mode.trim().ifEmpty { "VISION" }
        val cleanBackend = backendLabel?.trim()?.takeIf { it.isNotEmpty() }

        synchronized(lock) {
            val pruned = pruneExpiredLocked(nowMs)

            val last = buffer.lastOrNull()
            if (last != null) {
                val ageSinceLast = nowMs - last.timestampMs
                if (ageSinceLast in 0L..dedupWindowMs) {
                    val newTokens = tokenize(normalizeText(combineForIndexing(cleanDescription, cleanOcr)))
                    val lastTokens = tokenize(normalizeText(combineForIndexing(last.description, last.ocrText)))
                    if (jaccard(newTokens, lastTokens) >= dedupJaccardThreshold) {
                        if (pruned) publishLocked()
                        return false
                    }
                }
            }

            val entry = VisualMemoryEntry(
                id = nextId++,
                timestampMs = nowMs,
                mode = cleanMode,
                description = cleanDescription.ifEmpty { cleanOcr.orEmpty() },
                ocrText = cleanOcr,
                backendLabel = cleanBackend,
            )
            buffer.addLast(entry)
            while (buffer.size > maxEntries.coerceAtLeast(1)) {
                buffer.removeFirst()
            }
            publishLocked()
            return true
        }
    }

    /**
     * Returns the most recent observations within the last [minutes] minutes (newest-first),
     * capped at [limit].
     */
    fun recent(
        minutes: Int = DEFAULT_RECENT_MINUTES,
        limit: Int = DEFAULT_RECENT_LIMIT,
        nowMs: Long = clockMs(),
    ): List<VisualMemoryEntry> {
        if (limit <= 0) return emptyList()
        val windowMs = minutes.coerceAtLeast(1).toLong() * 60_000L
        return synchronized(lock) {
            if (pruneExpiredLocked(nowMs)) publishLocked()
            val result = ArrayList<VisualMemoryEntry>(limit.coerceAtMost(buffer.size))
            for (i in buffer.size - 1 downTo 0) {
                val entry = buffer[i]
                val ageMs = nowMs - entry.timestampMs
                if (ageMs <= windowMs) {
                    result.add(entry)
                    if (result.size >= limit) break
                }
            }
            result
        }
    }

    /**
     * Searches visual memories using accent-insensitive (`Normalizer.Form.NFD` + `\p{Mn}` strip)
     * token overlap, prefix/substring matching, and recency weighting across both `description`
     * and `ocrText`.
     */
    fun search(
        query: String,
        limit: Int = DEFAULT_SEARCH_LIMIT,
        nowMs: Long = clockMs(),
    ): List<VisualMemoryEntry> {
        if (limit <= 0) return emptyList()
        val normalizedQuery = normalizeText(query)
        if (normalizedQuery.isEmpty()) {
            return recent(limit = limit, nowMs = nowMs)
        }

        val rawQueryTokens = tokenize(normalizedQuery)
        val filteredTokens = rawQueryTokens.filter { it.length >= 2 && it !in STOPWORDS }.toSet()
        val queryTokens = filteredTokens.ifEmpty { rawQueryTokens }
        if (queryTokens.isEmpty()) {
            return recent(limit = limit, nowMs = nowMs)
        }

        val snapshot = synchronized(lock) {
            if (pruneExpiredLocked(nowMs)) publishLocked()
            buffer.toList()
        }
        if (snapshot.isEmpty()) return emptyList()

        val scored = ArrayList<ScoredEntry>(snapshot.size)
        val safeRetention = retentionMs.coerceAtLeast(1L).toDouble()

        for (entry in snapshot) {
            val normDesc = normalizeText(entry.description)
            val normOcr = entry.ocrText?.let { normalizeText(it) }.orEmpty()
            val combined = if (normOcr.isNotEmpty()) "$normDesc $normOcr" else normDesc
            val descTokens = tokenize(normDesc)
            val ocrTokens = if (normOcr.isNotEmpty()) tokenize(normOcr) else emptySet()
            val allTokens = if (ocrTokens.isEmpty()) descTokens else descTokens + ocrTokens

            var lexicalScore = 0.0

            // Full normalized phrase substring boost.
            if (normalizedQuery.length >= 3 && combined.contains(normalizedQuery)) {
                lexicalScore += 4.0
            }

            var tokenHits = 0
            for (qToken in queryTokens) {
                var tokenScore = 0.0
                if (qToken in allTokens) {
                    tokenScore = 2.0
                } else if (qToken.length >= 3 && hasStemOrSubstringMatch(qToken, allTokens, combined)) {
                    tokenScore = 1.2
                }
                if (tokenScore > 0.0) {
                    tokenHits++
                    // Slight bonus when the query matches OCR text (signs, labels, prices, dates).
                    if (normOcr.isNotEmpty() && (qToken in ocrTokens || (qToken.length >= 3 && normOcr.contains(qToken)))) {
                        tokenScore += 0.5
                    }
                    lexicalScore += tokenScore
                }
            }

            if (lexicalScore > 0.0) {
                // Coverage ratio bonus so matching multiple query terms ranks above partial single-word hits.
                val coverage = tokenHits.toDouble() / queryTokens.size.toDouble()
                val ageMs = (nowMs - entry.timestampMs).coerceAtLeast(0L)
                val recencyBoost = (1.0 - (ageMs.toDouble() / safeRetention)).coerceIn(0.0, 1.0) * 0.65
                val totalScore = lexicalScore + (coverage * 1.5) + recencyBoost
                scored.add(ScoredEntry(entry, totalScore))
            }
        }

        scored.sortWith(
            compareByDescending<ScoredEntry> { it.score }
                .thenByDescending { it.entry.timestampMs },
        )

        return scored.take(limit).map { it.entry }
    }

    /**
     * Formats matched or recent visual memories with localized relative timestamps (`"just now"`,
     * `"2 min ago"` or French `"à l'instant"`, `"il y a 2 min"`) for grounded LLM recall prompts
     * and Gemini Live's `vision_recall_memory` tool.
     */
    fun formatContextForRecall(
        query: String?,
        nowMs: Long = clockMs(),
        maxChars: Int = DEFAULT_RECALL_MAX_CHARS,
        maxEntries: Int = DEFAULT_SEARCH_LIMIT,
        languageTag: String = "en",
    ): String {
        val isFrench = languageTag.trim().lowercase(Locale.ROOT).startsWith("fr")
        return formatCandidatesForRecall(
            candidates = selectRecallCandidates(query, nowMs, maxEntries.coerceIn(1, DEFAULT_MAX_ENTRIES)),
            nowMs = nowMs,
            maxChars = maxChars,
            isFrench = isFrench,
        )
    }

    /**
     * Answers a user's visual recall question using [hybridRouter] strictly grounded in stored
     * visual memories (never inventing unseen details), falling back to formatted raw memory
     * entries whenever no LLM backend is ready.
     */
    suspend fun recallAnswer(
        query: String,
        hybridRouter: HybridRouter,
        languageTag: String = Locale.getDefault().language,
    ): RecallResult {
        val isFrench = languageTag.trim().lowercase(Locale.ROOT).startsWith("fr")
        val nowMs = clockMs()
        val matched = selectRecallCandidates(query, nowMs)

        if (matched.isEmpty()) {
            val emptyMessage = if (isFrench) {
                "Je n'ai encore aucune observation en mémoire visuelle pour les dernières minutes."
            } else {
                "I don't have any visual observations stored from the last few minutes yet."
            }
            return RecallResult(
                answer = emptyMessage,
                matchedEntries = emptyList(),
                backendLabel = null,
                usedLlm = false,
            )
        }

        val contextBlock = formatCandidatesForRecall(
            candidates = matched,
            nowMs = nowMs,
            maxChars = DEFAULT_RECALL_MAX_CHARS,
            isFrench = isFrench,
        )

        val systemPrompt = if (isFrench) {
            "Tu es la mémoire visuelle épisodique d'un utilisateur portant des lunettes connectées. " +
                "Réponds UNIQUEMENT à partir des observations horodatées fournies ci-dessous. " +
                "N'invente et ne suppose JAMAIS un objet, un lieu, un prix ou un texte absent du journal. " +
                "Si l'élément demandé n'apparaît pas dans ces observations, dis-le clairement en une phrase. " +
                "Réponds en français naturel en 1 à 3 phrases courtes, sans Markdown ni puces."
        } else {
            "You are the episodic visual memory assistant for a smart-glasses wearer. " +
                "Answer ONLY from the timestamped visual observations provided below. " +
                "NEVER invent, guess, or hallucinate any object, location, price, or text not present in the log. " +
                "If the requested item does not appear in the observations, state clearly that you did not see it recently. " +
                "Reply in natural English in 1 to 3 short spoken sentences, with no Markdown or bullet points."
        }

        val cleanQuery = query.trim().ifEmpty {
            if (isFrench) "Qu'est-ce que j'ai vu récemment ?" else "What did I see recently?"
        }
        val userPrompt = if (isFrench) {
            "Observations visuelles récentes :\n$contextBlock\n\nQuestion de l'utilisateur : $cleanQuery"
        } else {
            "Recent visual observations:\n$contextBlock\n\nUser question: $cleanQuery"
        }

        val request = ChatRequest(
            messages = listOf(ChatMessage(role = ChatRole.USER, text = userPrompt)),
            systemPrompt = systemPrompt,
            stream = false,
            maxTokens = RECALL_MAX_TOKENS,
            temperature = 0.1f,
        )

        return try {
            val result = hybridRouter.completeWithMetadata(request)
            val cleaned = StreamingSentenceBuffer.stripMarkdownForSpeech(result.text)
            if (cleaned.isNotEmpty()) {
                RecallResult(
                    answer = cleaned,
                    matchedEntries = matched,
                    backendLabel = result.backendLabel,
                    usedLlm = true,
                )
            } else {
                RecallResult(
                    answer = formatRawFallback(matched, nowMs, isFrench),
                    matchedEntries = matched,
                    backendLabel = null,
                    usedLlm = false,
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: NoBackendAvailableException) {
            Log.i(TAG, "Recall using raw memory fallback (no LLM backend available)")
            RecallResult(
                answer = formatRawFallback(matched, nowMs, isFrench),
                matchedEntries = matched,
                backendLabel = null,
                usedLlm = false,
            )
        } catch (e: Exception) {
            Log.w(TAG, "Recall LLM failed (${e.javaClass.simpleName}); using raw memory fallback")
            RecallResult(
                answer = formatRawFallback(matched, nowMs, isFrench),
                matchedEntries = matched,
                backendLabel = null,
                usedLlm = false,
            )
        }
    }

    /** Clears all stored visual observations immediately. */
    fun clear() {
        synchronized(lock) {
            buffer.clear()
            publishLocked()
        }
    }

    private fun selectRecallCandidates(
        query: String?,
        nowMs: Long,
        maxEntries: Int = DEFAULT_SEARCH_LIMIT,
    ): List<VisualMemoryEntry> {
        val cappedLimit = maxEntries.coerceAtLeast(1)
        if (query.isNullOrBlank()) {
            val recentLimit = if (maxEntries == DEFAULT_SEARCH_LIMIT) DEFAULT_CONTEXT_RECENT_LIMIT else cappedLimit
            return recent(limit = recentLimit, nowMs = nowMs)
        }
        val searched = search(query, limit = cappedLimit, nowMs = nowMs)
        if (searched.isEmpty()) {
            // Broad temporal recall queries (e.g., "What did I just see?") fall back to recent entries.
            return recent(limit = cappedLimit, nowMs = nowMs)
        }
        val targetMin = minOf(MIN_CONTEXT_WITH_RECENT, cappedLimit)
        if (searched.size >= targetMin) {
            return searched
        }
        val seenIds = searched.mapTo(HashSet(searched.size)) { it.id }
        val combined = ArrayList<VisualMemoryEntry>(targetMin)
        combined.addAll(searched)
        for (recentEntry in recent(limit = targetMin, nowMs = nowMs)) {
            if (recentEntry.id !in seenIds) {
                combined.add(recentEntry)
                if (combined.size >= targetMin) break
            }
        }
        return combined
    }

    private fun formatCandidatesForRecall(
        candidates: List<VisualMemoryEntry>,
        nowMs: Long,
        maxChars: Int,
        isFrench: Boolean = false,
    ): String {
        if (candidates.isEmpty()) return ""
        val budget = maxChars.coerceAtLeast(120)

        // Pick highest-priority entries that fit cleanly within the character budget (dropping
        // whole lines rather than cutting mid-sentence), then render chronologically.
        val chosen = ArrayList<Pair<VisualMemoryEntry, String>>(candidates.size)
        var usedChars = 0
        for (entry in candidates) {
            val line = formatContextLine(entry, nowMs, isFrench)
            val separatorCost = if (chosen.isEmpty()) 0 else 1
            if (usedChars + separatorCost + line.length <= budget) {
                chosen.add(entry to line)
                usedChars += separatorCost + line.length
            } else if (chosen.isEmpty()) {
                chosen.add(entry to trimAtWordBoundary(line, budget))
                break
            }
        }

        chosen.sortBy { it.first.timestampMs }
        return chosen.joinToString(separator = "\n") { it.second }
    }

    private fun formatContextLine(
        entry: VisualMemoryEntry,
        nowMs: Long,
        isFrench: Boolean = false,
    ): String {
        val ageMs = (nowMs - entry.timestampMs).coerceAtLeast(0L)
        val ageLabel = if (isFrench) formatRelativeAgeFrContext(ageMs) else formatRelativeAgeEn(ageMs)
        val ocr = entry.ocrText
        val includeOcr = !ocr.isNullOrBlank() &&
            !entry.description.equals(ocr, ignoreCase = true) &&
            !entry.description.contains(ocr, ignoreCase = true)
        return if (includeOcr) {
            "[$ageLabel | ${entry.mode}] ${entry.description} (OCR: $ocr)"
        } else {
            "[$ageLabel | ${entry.mode}] ${entry.description}"
        }
    }

    private fun trimAtWordBoundary(line: String, maxChars: Int): String {
        if (line.length <= maxChars) return line
        val safeLimit = (maxChars - 1).coerceAtLeast(1)
        val lastSpace = line.lastIndexOf(' ', startIndex = safeLimit)
        val cut = if (lastSpace >= safeLimit / 2) lastSpace else safeLimit
        return line.substring(0, cut).trimEnd() + "…"
    }

    private fun formatRawFallback(
        entries: List<VisualMemoryEntry>,
        nowMs: Long,
        isFrench: Boolean,
    ): String {
        val top = entries.take(MAX_FALLBACK_ENTRIES)
        return top.joinToString(separator = " ") { entry ->
            val ageMs = (nowMs - entry.timestampMs).coerceAtLeast(0L)
            val ageLabel = if (isFrench) formatRelativeAgeFr(ageMs) else formatRelativeAgeEn(ageMs)
            val body = entry.description.trimEnd('.', '!', '?')
            val ocr = entry.ocrText?.takeIf {
                it.isNotBlank() && !entry.description.contains(it, ignoreCase = true)
            }
            if (ocr != null) {
                if (isFrench) "$ageLabel : $body. Texte : $ocr." else "$ageLabel: $body. Text: $ocr."
            } else {
                if (isFrench) "$ageLabel : $body." else "$ageLabel: $body."
            }
        }
    }

    private fun pruneExpiredLocked(nowMs: Long): Boolean =
        buffer.removeAll { nowMs - it.timestampMs > retentionMs }

    private fun publishLocked() {
        _entries.value = buffer.reversed()
    }

    private data class ScoredEntry(
        val entry: VisualMemoryEntry,
        val score: Double,
    )

    companion object {
        private const val TAG = "VisualMemoryStore"

        const val DEFAULT_RETENTION_MS: Long = 15 * 60_000L
        const val DEFAULT_MAX_ENTRIES: Int = 60
        const val DEFAULT_DEDUP_WINDOW_MS: Long = 25_000L
        const val DEFAULT_DEDUP_JACCARD_THRESHOLD: Double = 0.78
        const val DEFAULT_RECENT_MINUTES: Int = 15
        const val DEFAULT_RECENT_LIMIT: Int = 20
        const val DEFAULT_SEARCH_LIMIT: Int = 8
        const val DEFAULT_RECALL_MAX_CHARS: Int = 2_400

        private const val DEFAULT_CONTEXT_RECENT_LIMIT: Int = 12
        private const val MIN_CONTEXT_WITH_RECENT: Int = 4
        private const val MAX_FALLBACK_ENTRIES: Int = 3
        private const val RECALL_MAX_TOKENS: Int = 180

        private val COMBINING_MARKS_REGEX = Regex("\\p{Mn}+")
        private val NON_ALNUM_REGEX = Regex("[^\\p{L}\\p{N}\\s]+")
        private val MULTI_SPACE_REGEX = Regex("\\s+")

        private val STOPWORDS: Set<String> = setOf(
            // English
            "a", "an", "and", "are", "as", "at", "be", "been", "by", "can", "did", "do",
            "does", "for", "from", "had", "has", "have", "i", "in", "is", "it", "just",
            "me", "my", "of", "on", "or", "put", "saw", "see", "seen", "that", "the",
            "there", "this", "to", "was", "were", "what", "when", "where", "which", "who", "you",
            // French
            "ai", "as", "au", "aux", "avec", "ce", "ces", "cette", "dans", "de", "des",
            "du", "elle", "en", "est", "et", "ete", "il", "je", "la", "le", "les", "ma",
            "mes", "mon", "ne", "ou", "par", "pas", "plus", "pour", "qu", "que", "quel",
            "quelle", "qui", "sa", "se", "ses", "son", "sur", "ta", "te", "tes", "ton",
            "tu", "un", "une", "vu", "vue", "y",
        )

        internal fun normalizeText(input: String): String {
            if (input.isBlank()) return ""
            val decomposed = Normalizer.normalize(input, Normalizer.Form.NFD)
            val stripped = COMBINING_MARKS_REGEX.replace(decomposed, "")
            val lowered = stripped.lowercase(Locale.ROOT)
            val alnum = NON_ALNUM_REGEX.replace(lowered, " ")
            return MULTI_SPACE_REGEX.replace(alnum, " ").trim()
        }

        private fun combineForIndexing(description: String, ocrText: String?): String =
            if (ocrText.isNullOrBlank()) description else "$description $ocrText"

        private fun tokenize(normalized: String): Set<String> {
            if (normalized.isEmpty()) return emptySet()
            return normalized.split(' ').filter { it.isNotEmpty() }.toSet()
        }

        private fun jaccard(a: Set<String>, b: Set<String>): Double {
            if (a.isEmpty() && b.isEmpty()) return 1.0
            if (a.isEmpty() || b.isEmpty()) return 0.0
            var intersection = 0
            val (smaller, larger) = if (a.size <= b.size) a to b else b to a
            for (token in smaller) {
                if (token in larger) intersection++
            }
            val union = a.size + b.size - intersection
            return if (union == 0) 0.0 else intersection.toDouble() / union.toDouble()
        }

        private fun hasStemOrSubstringMatch(
            queryToken: String,
            entryTokens: Set<String>,
            combinedNormalized: String,
        ): Boolean {
            if (combinedNormalized.contains(queryToken)) return true
            if (queryToken.length >= 4) {
                for (token in entryTokens) {
                    if (token.length >= 4 && (token.startsWith(queryToken) || queryToken.startsWith(token))) {
                        return true
                    }
                }
            }
            return false
        }

        internal fun formatRelativeAgeEn(ageMs: Long): String {
            val seconds = (ageMs / 1_000L).coerceAtLeast(0L)
            return when {
                seconds < 15L -> "just now"
                seconds < 60L -> "$seconds sec ago"
                else -> {
                    val minutes = (seconds / 60L).coerceAtLeast(1L)
                    "$minutes min ago"
                }
            }
        }

        private fun formatRelativeAgeFr(ageMs: Long): String {
            val seconds = (ageMs / 1_000L).coerceAtLeast(0L)
            return when {
                seconds < 15L -> "À l'instant"
                seconds < 60L -> "Il y a $seconds secondes"
                seconds < 120L -> "Il y a 1 minute"
                else -> "Il y a ${seconds / 60L} minutes"
            }
        }

        internal fun formatRelativeAgeFrContext(ageMs: Long): String {
            val seconds = (ageMs / 1_000L).coerceAtLeast(0L)
            return when {
                seconds < 15L -> "à l'instant"
                seconds < 60L -> "il y a $seconds s"
                else -> {
                    val minutes = (seconds / 60L).coerceAtLeast(1L)
                    "il y a $minutes min"
                }
            }
        }
    }
}
