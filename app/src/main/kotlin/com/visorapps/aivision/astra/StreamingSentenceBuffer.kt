package com.visorapps.aivision.astra

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import java.util.Locale

/**
 * Buffers streaming LLM token deltas and emits complete, Markdown-free spoken sentences
 * as soon as a true sentence boundary or [maxChunkChars] word boundary is reached.
 *
 * Avoids false splits on decimal numbers (`1.5`), ellipses (`...`), single-letter initials
 * (`M.`, `J.`), numbered list markers (`1.`), and common English/French abbreviations
 * (`Dr.`, `Mr.`, `Mrs.`, `Mme.`, `St.`, `etc.`).
 */
class StreamingSentenceBuffer(
    maxChunkChars: Int = DEFAULT_MAX_CHUNK_CHARS,
) {
    private val maxChars: Int = maxChunkChars.coerceAtLeast(MIN_MAX_CHUNK_CHARS)
    private val pending = StringBuilder()

    /** Appends a streaming token delta and returns zero or more ready-to-speak sentences. */
    fun append(delta: String): List<String> {
        if (delta.isEmpty()) return emptyList()
        pending.append(delta)
        return drainReady(flushEnd = false)
    }

    /** Flushes any remaining buffered text at end-of-stream. */
    fun flush(): List<String> = drainReady(flushEnd = true)

    /** Discards any buffered partial text. */
    fun reset() {
        pending.setLength(0)
    }

    private fun drainReady(flushEnd: Boolean): List<String> {
        if (pending.isEmpty()) return emptyList()
        var emitted: MutableList<String>? = null

        while (pending.isNotEmpty()) {
            val splitIndex = findSentenceBoundary(pending)
            if (splitIndex > 0) {
                val rawChunk = pending.substring(0, splitIndex)
                pending.delete(0, splitIndex)
                trimLeadingWhitespace(pending)
                val cleaned = stripMarkdownForSpeech(rawChunk)
                if (cleaned.isNotEmpty()) {
                    if (emitted == null) emitted = ArrayList(2)
                    emitted.add(cleaned)
                }
                continue
            }

            if (pending.length >= maxChars) {
                val forcedSplit = findFallbackSplitPoint(pending, maxChars)
                val rawChunk = pending.substring(0, forcedSplit)
                pending.delete(0, forcedSplit)
                trimLeadingWhitespace(pending)
                val cleaned = stripMarkdownForSpeech(rawChunk)
                if (cleaned.isNotEmpty()) {
                    if (emitted == null) emitted = ArrayList(2)
                    emitted.add(cleaned)
                }
                continue
            }

            break
        }

        if (flushEnd && pending.isNotEmpty()) {
            while (pending.isNotEmpty()) {
                val rawChunk = if (pending.length > maxChars) {
                    val cut = findFallbackSplitPoint(pending, maxChars)
                    val part = pending.substring(0, cut)
                    pending.delete(0, cut)
                    trimLeadingWhitespace(pending)
                    part
                } else {
                    val part = pending.toString()
                    pending.setLength(0)
                    part
                }
                val cleaned = stripMarkdownForSpeech(rawChunk)
                if (cleaned.isNotEmpty()) {
                    if (emitted == null) emitted = ArrayList(2)
                    emitted.add(cleaned)
                }
            }
        }

        return emitted ?: emptyList()
    }

    private fun findSentenceBoundary(buf: CharSequence): Int {
        val len = buf.length
        var i = 0
        while (i < len) {
            val ch = buf[i]
            if (ch == '\n') {
                // Split at newline if there is meaningful content before it, otherwise skip blank line.
                val hasContentBefore = hasNonWhitespaceBefore(buf, i)
                if (hasContentBefore) {
                    return i + 1
                }
                i++
                continue
            }

            if (ch == '.' || ch == '!' || ch == '?' || ch == '…') {
                // Consume consecutive identical terminal punctuation (e.g., "...", "?!", "!!").
                var endPunct = i
                while (endPunct + 1 < len && isTerminalPunctuation(buf[endPunct + 1])) {
                    endPunct++
                }
                // Include optional closing quotation marks or brackets right after punctuation.
                var afterClosing = endPunct + 1
                while (afterClosing < len && isClosingWrapper(buf[afterClosing])) {
                    afterClosing++
                }

                // Wait for whitespace confirmation so we never split mid-decimal (1.5) or mid-URL.
                if (afterClosing < len && buf[afterClosing].isWhitespace()) {
                    val isSinglePeriod = ch == '.' && endPunct == i
                    if (!isSinglePeriod || !isNonSentencePeriod(buf, i)) {
                        return afterClosing
                    }
                }
                i = endPunct + 1
                continue
            }

            i++
        }
        return -1
    }

    private fun isNonSentencePeriod(buf: CharSequence, dotIndex: Int): Boolean {
        if (dotIndex <= 0) return true

        // Extract the contiguous token immediately preceding the period.
        var start = dotIndex - 1
        while (start >= 0 && !buf[start].isWhitespace()) {
            start--
        }
        start++

        // Strip leading markdown/quote wrappers from the token before checking abbreviations.
        while (start < dotIndex && isOpeningWrapper(buf[start])) {
            start++
        }
        if (start >= dotIndex) return true

        val token = buf.subSequence(start, dotIndex).toString()

        // Multi-dot letter abbreviations such as "e.g.", "i.e.", "U.S.", "a.m.", "p.m.", "c.-à-d."
        // (while still allowing sentence-ending decimals like "It costs 1.5. Next item.")
        if (token.indexOf('.') >= 0 && token.any { it.isLetter() }) return true

        // Numbered list marker at start of buffer/line such as "1. " or "12. "
        if (token.length <= 2 && token.all { it.isDigit() } && !hasNonWhitespaceBefore(buf, start)) {
            return true
        }

        // Single-letter initials (e.g., "M. Dupont", "J. K. Rowling")
        if (token.length == 1 && token[0].isLetter()) {
            return true
        }

        val lowered = token.lowercase(Locale.ROOT)
        return lowered in ABBREVIATIONS
    }

    private fun findFallbackSplitPoint(buf: CharSequence, limit: Int): Int {
        val capped = limit.coerceAtMost(buf.length)
        val minPreferred = (capped / 3).coerceAtLeast(1)

        // Prefer splitting cleanly after a clause delimiter followed by whitespace.
        for (i in capped - 1 downTo minPreferred) {
            val ch = buf[i]
            if ((ch == ',' || ch == ';' || ch == ':' || ch == '—' || ch == '–') &&
                (i + 1 >= buf.length || buf[i + 1].isWhitespace())
            ) {
                return i + 1
            }
        }

        // Next, split on the last whitespace before limit.
        for (i in capped - 1 downTo 1) {
            if (buf[i].isWhitespace()) {
                return i + 1
            }
        }

        return capped
    }

    private fun hasNonWhitespaceBefore(buf: CharSequence, endExclusive: Int): Boolean {
        for (i in 0 until endExclusive) {
            if (!buf[i].isWhitespace()) return true
        }
        return false
    }

    private fun trimLeadingWhitespace(sb: StringBuilder) {
        var idx = 0
        while (idx < sb.length && sb[idx].isWhitespace()) {
            idx++
        }
        if (idx > 0) {
            sb.delete(0, idx)
        }
    }

    private fun isTerminalPunctuation(ch: Char): Boolean =
        ch == '.' || ch == '!' || ch == '?' || ch == '…'

    private fun isClosingWrapper(ch: Char): Boolean =
        ch == '"' || ch == '\'' || ch == ')' || ch == ']' || ch == '»' || ch == '”' || ch == '’' || ch == '*' || ch == '_'

    private fun isOpeningWrapper(ch: Char): Boolean =
        ch == '"' || ch == '\'' || ch == '(' || ch == '[' || ch == '«' || ch == '“' || ch == '‘' || ch == '*' || ch == '_'

    companion object {
        const val DEFAULT_MAX_CHUNK_CHARS: Int = 220
        private const val MIN_MAX_CHUNK_CHARS: Int = 40

        private val CODE_FENCE_REGEX = Regex("```[a-zA-Z0-9_-]*")
        private val HORIZONTAL_RULE_REGEX = Regex("(?m)^\\s*[-*_]{3,}\\s*$")
        private val HEADING_REGEX = Regex("(?m)^\\s*#{1,6}\\s*")
        private val BLOCKQUOTE_REGEX = Regex("(?m)^\\s*>+\\s*")
        private val BULLET_PREFIX_REGEX = Regex("(?m)^\\s*[-*•◦▪]+\\s+")
        private val MARKDOWN_LINK_REGEX = Regex("\\[([^\\]]+)\\]\\([^)]+\\)")
        private val STAR_EMPHASIS_REGEX = Regex("\\*{1,3}([^*\\n]+?)\\*{1,3}")
        private val UNDERSCORE_EMPHASIS_REGEX = Regex("(?<![\\p{L}\\p{N}])_{1,2}([^_\\n]+?)_{1,2}(?![\\p{L}\\p{N}])")
        private val STRAY_MULTI_STAR_REGEX = Regex("\\*{2,}")
        private val STRAY_LEADING_STAR_REGEX = Regex("(^|\\s)\\*(?=[\\p{L}\\p{N}])")
        private val STRAY_TRAILING_STAR_REGEX = Regex("(?<=[\\p{L}\\p{N}.!?…])\\*(\\s|$)")
        private val MULTI_SPACE_REGEX = Regex("\\s+")

        private val ABBREVIATIONS: Set<String> = setOf(
            // English
            "mr", "mrs", "ms", "dr", "prof", "st", "sr", "jr", "vs", "etc",
            "no", "vol", "fig", "approx", "dept", "est", "inc", "ltd", "co",
            "jan", "feb", "mar", "apr", "aug", "sep", "sept", "oct", "nov", "dec",
            "mon", "tue", "wed", "thu", "fri", "sat", "sun", "ave", "blvd", "rd",
            // French
            "m", "mme", "mmes", "mlle", "mlles", "pr", "me", "ste",
            "cf", "ex", "env", "av", "bd", "ch", "pp", "tel", "tél", "éd", "art", "al",
        )

        /**
         * Strips Markdown syntax (`**`, `*`, `_`, `#`, backticks, links, blockquotes,
         * bullet prefixes) so spoken TTS / `visor.voice.speak` output sounds completely natural.
         */
        fun stripMarkdownForSpeech(raw: String): String {
            if (raw.isBlank()) return ""
            return raw
                .replace(CODE_FENCE_REGEX, "")
                .replace(HORIZONTAL_RULE_REGEX, "")
                .replace(HEADING_REGEX, "")
                .replace(BLOCKQUOTE_REGEX, "")
                .replace(BULLET_PREFIX_REGEX, "")
                .replace(MARKDOWN_LINK_REGEX, "$1")
                .replace(STAR_EMPHASIS_REGEX, "$1")
                .replace(UNDERSCORE_EMPHASIS_REGEX, "$1")
                .replace(STRAY_MULTI_STAR_REGEX, "")
                .replace(STRAY_LEADING_STAR_REGEX, "$1")
                .replace(STRAY_TRAILING_STAR_REGEX, "$1")
                .replace("`", "")
                .replace(MULTI_SPACE_REGEX, " ")
                .trim()
        }
    }
}

/**
 * Pure Kotlin [Flow] operator that buffers streaming LLM token deltas into natural,
 * Markdown-free spoken sentences ready for immediate TTS or glasses speech output.
 */
fun Flow<String>.chunkIntoSpokenSentences(
    maxChunkChars: Int = StreamingSentenceBuffer.DEFAULT_MAX_CHUNK_CHARS,
): Flow<String> = flow {
    val buffer = StreamingSentenceBuffer(maxChunkChars)
    collect { delta ->
        for (sentence in buffer.append(delta)) {
            emit(sentence)
        }
    }
    for (remaining in buffer.flush()) {
        emit(remaining)
    }
}
