package com.visorapps.aivision.astra

import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamingSentenceBufferTest {

    @Test
    fun sentencesAreEmittedProgressively() {
        val buffer = StreamingSentenceBuffer()

        assertTrue(buffer.append("Hello ").isEmpty())
        assertEquals(listOf("Hello world."), buffer.append("world. Next"))
        assertEquals(listOf("Next sentence."), buffer.append(" sentence. "))
        assertTrue(buffer.flush().isEmpty())
    }

    @Test
    fun markdownIsStrippedForSpeech() {
        assertEquals("bold and italic", StreamingSentenceBuffer.stripMarkdownForSpeech("**bold** and _italic_"))
        assertEquals("first second", StreamingSentenceBuffer.stripMarkdownForSpeech("- first\n- second"))
        assertEquals("Use x = 1 now", StreamingSentenceBuffer.stripMarkdownForSpeech("Use `x = 1` now"))
    }

    @Test
    fun abbreviationsInitialsAndDecimalsDoNotSplitSentences() {
        val buffer = StreamingSentenceBuffer()
        val text = "Dr. Smith arrived. It costs 3.14 euros. M. Dupont left."

        val emitted = buffer.append(text) + buffer.flush()

        assertEquals(
            listOf(
                "Dr. Smith arrived.",
                "It costs 3.14 euros.",
                "M. Dupont left.",
            ),
            emitted,
        )
    }

    @Test
    fun longTextSplitsAtSoftBoundariesWithoutLosingText() {
        val input = "one two three four five six seven eight nine ten"
        val buffer = StreamingSentenceBuffer(maxChunkChars = 40)

        val chunks = buffer.append(input) + buffer.flush()

        assertTrue(chunks.size > 1)
        assertEquals(input, chunks.joinToString(" "))
        assertTrue(chunks.all { it.length <= 40 })
        assertTrue(chunks.all { it == it.trim() })
    }

    @Test
    fun flowOperatorEmitsSentencesAndFlushesRemainder() {
        runBlocking {
            val result = flowOf("Hello ", "world. ", "Goodbye")
                .chunkIntoSpokenSentences()
                .toList()

            assertEquals(listOf("Hello world.", "Goodbye"), result)
        }
    }
}
