package com.visorapps.aivision.live

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiQuotaStoreTest {

    private class InMemoryQuotaStore : QuotaKeyValueStore {
        private val map = mutableMapOf<String, Any>()
        override fun getString(key: String, default: String?): String? = map[key] as? String ?: default
        override fun getInt(key: String, default: Int): Int = map[key] as? Int ?: default
        override fun getLong(key: String, default: Long): Long = map[key] as? Long ?: default
        override fun getBoolean(key: String, default: Boolean): Boolean = map[key] as? Boolean ?: default
        override fun write(block: (QuotaEditor) -> Unit) {
            val editor = object : QuotaEditor {
                override fun putString(key: String, value: String?) {
                    if (value == null) map.remove(key) else map[key] = value
                }
                override fun putInt(key: String, value: Int) {
                    map[key] = value
                }
                override fun putLong(key: String, value: Long) {
                    map[key] = value
                }
                override fun putBoolean(key: String, value: Boolean) {
                    map[key] = value
                }
                override fun remove(key: String) {
                    map.remove(key)
                }
            }
            block(editor)
        }
    }

    @Test
    fun tokenAccumulationAndDailyMonthlyRollover() {
        var nowMs = 1_000_000L
        var dayKey = "2026-12-29"
        var monthKey = "2026-12"

        val store = GeminiQuotaStore(
            store = InMemoryQuotaStore(),
            clockMs = { nowMs },
            dayKeyForMs = { dayKey },
            monthKeyForMs = { monthKey },
        )

        store.recordSessionStarted()
        store.recordSessionDurationSeconds(45L)
        val afterDay1 = store.recordTokens(promptDelta = 1_200L, responseDelta = 800L, totalDelta = 2_000L)
        assertEquals(1, afterDay1.todaySessions)
        assertEquals(45L, afterDay1.todaySeconds)
        assertEquals(1_200L, afterDay1.todayPromptTokens)
        assertEquals(800L, afterDay1.todayResponseTokens)
        assertEquals(2_000L, afterDay1.todayTotalTokens)
        assertEquals(2_000L, afterDay1.monthTotalTokens)

        // Next day in same month: today counters reset, month counters carry over.
        dayKey = "2026-12-30"
        nowMs += 86_400_000L
        val afterDay2 = store.recordTokens(promptDelta = 500L, responseDelta = 500L, totalDelta = 1_000L)
        assertEquals(0, afterDay2.todaySessions)
        assertEquals(0L, afterDay2.todaySeconds)
        assertEquals(1_000L, afterDay2.todayTotalTokens)
        assertEquals(3_000L, afterDay2.monthTotalTokens)
        assertEquals(45L, afterDay2.monthSeconds)

        // Next month: both today and month counters reset.
        dayKey = "2027-01-01"
        monthKey = "2027-01"
        nowMs += 2 * 86_400_000L
        val afterMonthRoll = store.refresh()
        assertEquals(0L, afterMonthRoll.todayTotalTokens)
        assertEquals(0L, afterMonthRoll.monthTotalTokens)
        assertEquals(0L, afterMonthRoll.monthSeconds)
    }

    @Test
    fun rollingMinuteWindowExpiresAfterSixtySeconds() {
        var nowMs = 10_000L
        val store = GeminiQuotaStore(
            store = InMemoryQuotaStore(),
            clockMs = { nowMs },
            dayKeyForMs = { "2026-12-29" },
            monthKeyForMs = { "2026-12" },
        )

        store.recordTokens(promptDelta = 600L, responseDelta = 400L, totalDelta = 1_000L)
        nowMs = 40_000L
        val mid = store.recordTokens(promptDelta = 300L, responseDelta = 200L, totalDelta = 500L)
        assertEquals(1_500L, mid.rollingMinuteTokens)

        // 65s after first entry (still 35s after second entry): first entry expires.
        nowMs = 75_000L
        val pruned = store.refresh()
        assertEquals(500L, pruned.rollingMinuteTokens)

        // Beyond 60s after second entry: window empties cleanly.
        nowMs = 110_000L
        val empty = store.refresh()
        assertEquals(0L, empty.rollingMinuteTokens)
    }

    @Test
    fun dailyBudgetProgressAndExceededChecks() {
        val store = GeminiQuotaStore(
            store = InMemoryQuotaStore(),
            clockMs = { 5_000L },
            dayKeyForMs = { "2026-12-29" },
            monthKeyForMs = { "2026-12" },
        )

        assertNull(store.current.dailyBudgetProgress)
        assertFalse(store.current.isDailyBudgetExceeded)

        store.setDailyTokenBudget(10_000L)
        val half = store.recordTokens(promptDelta = 3_000L, responseDelta = 2_000L, totalDelta = 5_000L)
        assertEquals(0.5f, half.dailyBudgetProgress ?: 0f, 0.001f)
        assertEquals(5_000L, half.remainingDailyTokens)
        assertFalse(half.isDailyBudgetExceeded)

        val exceeded = store.recordTokens(promptDelta = 4_000L, responseDelta = 2_000L, totalDelta = 6_000L)
        assertTrue(exceeded.isDailyBudgetExceeded)
        assertEquals(0L, exceeded.remainingDailyTokens)
        assertTrue((exceeded.dailyBudgetProgress ?: 0f) >= 1.0f)
    }

    @Test
    fun quotaErrorAndResetCountersWorkCleanly() {
        val store = GeminiQuotaStore(
            store = InMemoryQuotaStore(),
            clockMs = { 123_456L },
            dayKeyForMs = { "2026-12-29" },
            monthKeyForMs = { "2026-12" },
        )

        store.recordSessionStarted()
        store.recordTokens(100L, 100L, 200L)
        val withErr = store.recordQuotaError("Quota exceeded for metric")
        assertEquals(123_456L, withErr.lastQuotaErrorAtMs)
        assertNotNull(withErr.lastQuotaErrorMessage)

        val cleared = store.clearQuotaError()
        assertNull(cleared.lastQuotaErrorAtMs)
        assertNull(cleared.lastQuotaErrorMessage)

        val reset = store.resetUsageCounters()
        assertEquals(0, reset.todaySessions)
        assertEquals(0L, reset.todayTotalTokens)
        assertEquals(0L, reset.monthTotalTokens)
        assertEquals(0L, reset.rollingMinuteTokens)
    }

    @Test
    fun isQuotaExceededErrorDetects429AndResourceExhaustedOnly() {
        assertTrue(GeminiLiveClient.isQuotaExceededError(429, null, null))
        assertTrue(GeminiLiveClient.isQuotaExceededError(null, "RESOURCE_EXHAUSTED", null))
        assertTrue(GeminiLiveClient.isQuotaExceededError(null, null, "You exceeded your current quota"))
        assertTrue(GeminiLiveClient.isQuotaExceededError(null, null, "Rate limit reached (HTTP 429)"))
        assertTrue(GeminiLiveClient.isQuotaExceededError(null, null, "Too many requests"))

        assertFalse(GeminiLiveClient.isQuotaExceededError(401, "UNAUTHENTICATED", "Invalid API key"))
        assertFalse(GeminiLiveClient.isQuotaExceededError(500, "INTERNAL", "Server failed on port 4290"))
        assertFalse(GeminiLiveClient.isQuotaExceededError(null, null, "Normal socket disconnect"))
    }
}
