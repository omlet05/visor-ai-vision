package com.visorapps.aivision.astra

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VisualMemoryStoreTest {

    @Test
    fun recordStoresAndPublishesNewestFirst() {
        val store = newStore()

        assertTrue(store.record("Clés sur la table", mode = "VISION", nowMs = 1_000L))
        assertTrue(store.record("Keys on the table", mode = "VISION", nowMs = 2_000L))

        assertEquals(
            listOf("Keys on the table", "Clés sur la table"),
            store.entries.value.map { it.description },
        )
    }

    @Test
    fun duplicateIsSuppressedOnlyInsideDedupWindow() {
        val store = newStore()
        assertTrue(store.record("Clés sur la table", mode = "VISION", nowMs = 1_000L))

        assertFalse(store.record("cles sur la table", mode = "VISION", nowMs = 2_000L))
        assertEquals(1, store.entries.value.size)

        assertTrue(store.record("cles sur la table", mode = "VISION", nowMs = 27_000L))
        assertEquals(2, store.entries.value.size)
    }

    @Test
    fun ringBufferEvictsOldestEntryAtCapacity() {
        val store = VisualMemoryStore(
            retentionMs = 1_000_000L,
            maxEntries = 2,
            dedupWindowMs = 0L,
            clockMs = { 0L },
        )

        assertTrue(store.record("first", mode = "VISION", nowMs = 0L))
        assertTrue(store.record("second", mode = "VISION", nowMs = 1L))
        assertTrue(store.record("third", mode = "VISION", nowMs = 2L))

        assertEquals(listOf("third", "second"), store.entries.value.map { it.description })
    }

    @Test
    fun searchIsBilingualAndAccentInsensitive() {
        val store = newStore()
        store.record("Clés sur la table", mode = "VISION", nowMs = 1_000L)
        store.record("Keys on the table", mode = "VISION", nowMs = 2_000L)

        val french = store.search("cles", nowMs = 3_000L)
        val english = store.search("keys", nowMs = 3_000L)

        assertTrue(french.any { it.description == "Clés sur la table" })
        assertTrue(english.any { it.description == "Keys on the table" })
    }

    @Test
    fun recallContextContainsRelativeTimeModeDescriptionAndOcr() {
        val store = newStore()
        store.record(
            description = "Clés sur la table",
            ocrText = "Entrée",
            mode = "VISION",
            nowMs = 100_000L,
        )

        val context = store.formatContextForRecall(query = "cles", nowMs = 165_000L)

        assertTrue(context.contains("[1 min ago | VISION]"))
        assertTrue(context.contains("Clés sur la table"))
        assertTrue(context.contains("(OCR: Entrée)"))

        val frContext = store.formatContextForRecall(
            query = "cles",
            nowMs = 225_000L,
            maxEntries = 1,
            languageTag = "fr",
        )
        assertTrue(frContext.contains("[il y a 2 min | VISION]"))
    }

    @Test
    fun clearEmptiesBufferAndQueries() {
        val store = newStore()
        store.record("Clés sur la table", mode = "VISION", nowMs = 1_000L)

        store.clear()

        assertTrue(store.entries.value.isEmpty())
        assertTrue(store.recent(nowMs = 2_000L).isEmpty())
        assertTrue(store.search("cles", nowMs = 2_000L).isEmpty())
    }

    @Test
    fun emptyObservationIsRejected() {
        val store = newStore()

        assertFalse(store.record("  ", ocrText = " ", mode = "VISION", nowMs = 1_000L))
        assertTrue(store.entries.value.isEmpty())
    }

    private fun newStore(): VisualMemoryStore = VisualMemoryStore(
        retentionMs = 1_000_000L,
        maxEntries = 10,
        dedupWindowMs = 25_000L,
        clockMs = { 0L },
    )
}
