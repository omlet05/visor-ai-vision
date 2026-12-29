package com.visorapps.aivision.live

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

data class GeminiQuotaSnapshot(
    val dayKey: String,
    val monthKey: String,
    val todaySessions: Int = 0,
    val todaySeconds: Long = 0L,
    val todayPromptTokens: Long = 0L,
    val todayResponseTokens: Long = 0L,
    val todayTotalTokens: Long = 0L,
    val monthSeconds: Long = 0L,
    val monthTotalTokens: Long = 0L,
    val rollingMinuteTokens: Long = 0L,
    val dailyTokenBudget: Long = 0L,
    val autoFallbackOnDailyBudget: Boolean = false,
    val lastQuotaErrorAtMs: Long? = null,
    val lastQuotaErrorMessage: String? = null,
) {
    val dailyBudgetProgress: Float?
        get() = if (dailyTokenBudget > 0L) {
            (todayTotalTokens.toFloat() / dailyTokenBudget.toFloat()).coerceAtLeast(0f)
        } else {
            null
        }

    val isDailyBudgetExceeded: Boolean
        get() = dailyTokenBudget > 0L && todayTotalTokens >= dailyTokenBudget

    val remainingDailyTokens: Long?
        get() = if (dailyTokenBudget > 0L) {
            (dailyTokenBudget - todayTotalTokens).coerceAtLeast(0L)
        } else {
            null
        }
}

internal interface QuotaKeyValueStore {
    fun getString(key: String, default: String?): String?
    fun getInt(key: String, default: Int): Int
    fun getLong(key: String, default: Long): Long
    fun getBoolean(key: String, default: Boolean): Boolean
    fun write(block: (QuotaEditor) -> Unit)
}

internal interface QuotaEditor {
    fun putString(key: String, value: String?)
    fun putInt(key: String, value: Int)
    fun putLong(key: String, value: Long)
    fun putBoolean(key: String, value: Boolean)
    fun remove(key: String)
}

private class SharedPrefsQuotaStore(
    private val prefs: SharedPreferences,
) : QuotaKeyValueStore {
    override fun getString(key: String, default: String?): String? = prefs.getString(key, default)
    override fun getInt(key: String, default: Int): Int = prefs.getInt(key, default)
    override fun getLong(key: String, default: Long): Long = prefs.getLong(key, default)
    override fun getBoolean(key: String, default: Boolean): Boolean = prefs.getBoolean(key, default)
    override fun write(block: (QuotaEditor) -> Unit) {
        prefs.edit {
            val spEditor = this
            val editor = object : QuotaEditor {
                override fun putString(key: String, value: String?) {
                    if (value == null) spEditor.remove(key) else spEditor.putString(key, value)
                }
                override fun putInt(key: String, value: Int) {
                    spEditor.putInt(key, value)
                }
                override fun putLong(key: String, value: Long) {
                    spEditor.putLong(key, value)
                }
                override fun putBoolean(key: String, value: Boolean) {
                    spEditor.putBoolean(key, value)
                }
                override fun remove(key: String) {
                    spEditor.remove(key)
                }
            }
            block(editor)
        }
    }
}

/**
 * Thread-safe persistent tracker for Gemini Live token usage, session durations, rolling 60-second
 * tokens-per-minute (TPM), user-configured daily token budgets, and `429 / RESOURCE_EXHAUSTED`
 * quota events. Never stores API keys or credentials.
 */
class GeminiQuotaStore internal constructor(
    private val store: QuotaKeyValueStore,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val dayKeyForMs: (Long) -> String = ::formatDayKey,
    private val monthKeyForMs: (Long) -> String = ::formatMonthKey,
) {
    constructor(context: Context) : this(
        store = SharedPrefsQuotaStore(
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
        ),
    )

    private val lock = Any()
    private val minuteWindow = ArrayDeque<Pair<Long, Long>>()
    private var minuteWindowSum: Long = 0L

    private val _snapshot = MutableStateFlow(loadAndRolloverLocked(clockMs()))
    val snapshot: StateFlow<GeminiQuotaSnapshot> = _snapshot.asStateFlow()

    val current: GeminiQuotaSnapshot
        get() = _snapshot.value

    fun refresh(nowMs: Long = clockMs()): GeminiQuotaSnapshot = synchronized(lock) {
        val fresh = loadAndRolloverLocked(nowMs)
        _snapshot.value = fresh
        fresh
    }

    fun recordSessionStarted(nowMs: Long = clockMs()): GeminiQuotaSnapshot = synchronized(lock) {
        val base = loadAndRolloverLocked(nowMs)
        val updated = base.copy(todaySessions = base.todaySessions + 1)
        persistLocked(updated)
        _snapshot.value = updated
        updated
    }

    fun recordSessionDurationSeconds(deltaSeconds: Long, nowMs: Long = clockMs()): GeminiQuotaSnapshot =
        synchronized(lock) {
            val safeDelta = deltaSeconds.coerceAtLeast(0L)
            val base = loadAndRolloverLocked(nowMs)
            if (safeDelta == 0L) {
                _snapshot.value = base
                return base
            }
            val updated = base.copy(
                todaySeconds = base.todaySeconds + safeDelta,
                monthSeconds = base.monthSeconds + safeDelta,
            )
            persistLocked(updated)
            _snapshot.value = updated
            updated
        }

    fun recordTokens(
        promptDelta: Long,
        responseDelta: Long,
        totalDelta: Long,
        nowMs: Long = clockMs(),
    ): GeminiQuotaSnapshot = synchronized(lock) {
        val safePrompt = promptDelta.coerceAtLeast(0L)
        val safeResponse = responseDelta.coerceAtLeast(0L)
        val safeTotal = maxOf(totalDelta.coerceAtLeast(0L), safePrompt + safeResponse)
        val base = loadAndRolloverLocked(nowMs)
        if (safeTotal == 0L) {
            _snapshot.value = base
            return base
        }

        minuteWindow.addLast(nowMs to safeTotal)
        minuteWindowSum += safeTotal
        pruneMinuteWindowLocked(nowMs)

        val updated = base.copy(
            todayPromptTokens = base.todayPromptTokens + safePrompt,
            todayResponseTokens = base.todayResponseTokens + safeResponse,
            todayTotalTokens = base.todayTotalTokens + safeTotal,
            monthTotalTokens = base.monthTotalTokens + safeTotal,
            rollingMinuteTokens = minuteWindowSum,
        )
        persistLocked(updated)
        _snapshot.value = updated
        updated
    }

    fun recordQuotaError(reason: String, nowMs: Long = clockMs()): GeminiQuotaSnapshot = synchronized(lock) {
        val base = loadAndRolloverLocked(nowMs)
        val cleanReason = reason.trim().take(MAX_ERROR_CHARS).ifEmpty { "RESOURCE_EXHAUSTED (429)" }
        val updated = base.copy(
            lastQuotaErrorAtMs = nowMs,
            lastQuotaErrorMessage = cleanReason,
        )
        persistLocked(updated)
        _snapshot.value = updated
        updated
    }

    fun clearQuotaError(nowMs: Long = clockMs()): GeminiQuotaSnapshot = synchronized(lock) {
        val base = loadAndRolloverLocked(nowMs)
        val updated = base.copy(
            lastQuotaErrorAtMs = null,
            lastQuotaErrorMessage = null,
        )
        persistLocked(updated)
        _snapshot.value = updated
        updated
    }

    fun setDailyTokenBudget(tokens: Long, nowMs: Long = clockMs()): GeminiQuotaSnapshot = synchronized(lock) {
        val safeBudget = tokens.coerceAtLeast(0L)
        val base = loadAndRolloverLocked(nowMs)
        val updated = base.copy(dailyTokenBudget = safeBudget)
        persistLocked(updated)
        _snapshot.value = updated
        updated
    }

    fun setAutoFallbackOnDailyBudget(enabled: Boolean, nowMs: Long = clockMs()): GeminiQuotaSnapshot =
        synchronized(lock) {
            val base = loadAndRolloverLocked(nowMs)
            val updated = base.copy(autoFallbackOnDailyBudget = enabled)
            persistLocked(updated)
            _snapshot.value = updated
            updated
        }

    fun resetUsageCounters(nowMs: Long = clockMs()): GeminiQuotaSnapshot = synchronized(lock) {
        minuteWindow.clear()
        minuteWindowSum = 0L
        val base = loadAndRolloverLocked(nowMs)
        val updated = base.copy(
            todaySessions = 0,
            todaySeconds = 0L,
            todayPromptTokens = 0L,
            todayResponseTokens = 0L,
            todayTotalTokens = 0L,
            monthSeconds = 0L,
            monthTotalTokens = 0L,
            rollingMinuteTokens = 0L,
        )
        persistLocked(updated)
        _snapshot.value = updated
        updated
    }

    private fun loadAndRolloverLocked(nowMs: Long): GeminiQuotaSnapshot {
        pruneMinuteWindowLocked(nowMs)
        val todayKey = dayKeyForMs(nowMs)
        val monthKey = monthKeyForMs(nowMs)

        val storedDay = store.getString(KEY_DAY_KEY, null)
        val storedMonth = store.getString(KEY_MONTH_KEY, null)
        val sameDay = storedDay == todayKey
        val sameMonth = storedMonth == monthKey

        val lastErrorAt = store.getLong(KEY_LAST_QUOTA_ERR_MS, 0L).takeIf { it > 0L }
        val lastErrorMsg = store.getString(KEY_LAST_QUOTA_ERR_MSG, null)?.takeIf { it.isNotBlank() }

        val snapshot = GeminiQuotaSnapshot(
            dayKey = todayKey,
            monthKey = monthKey,
            todaySessions = if (sameDay) store.getInt(KEY_TODAY_SESSIONS, 0).coerceAtLeast(0) else 0,
            todaySeconds = if (sameDay) store.getLong(KEY_TODAY_SECONDS, 0L).coerceAtLeast(0L) else 0L,
            todayPromptTokens = if (sameDay) store.getLong(KEY_TODAY_PROMPT_TOKENS, 0L).coerceAtLeast(0L) else 0L,
            todayResponseTokens = if (sameDay) store.getLong(KEY_TODAY_RESPONSE_TOKENS, 0L).coerceAtLeast(0L) else 0L,
            todayTotalTokens = if (sameDay) store.getLong(KEY_TODAY_TOTAL_TOKENS, 0L).coerceAtLeast(0L) else 0L,
            monthSeconds = if (sameMonth) store.getLong(KEY_MONTH_SECONDS, 0L).coerceAtLeast(0L) else 0L,
            monthTotalTokens = if (sameMonth) store.getLong(KEY_MONTH_TOTAL_TOKENS, 0L).coerceAtLeast(0L) else 0L,
            rollingMinuteTokens = minuteWindowSum,
            dailyTokenBudget = store.getLong(KEY_DAILY_TOKEN_BUDGET, 0L).coerceAtLeast(0L),
            autoFallbackOnDailyBudget = store.getBoolean(KEY_AUTO_FALLBACK_BUDGET, false),
            lastQuotaErrorAtMs = lastErrorAt,
            lastQuotaErrorMessage = lastErrorMsg,
        )

        if (!sameDay || !sameMonth) {
            persistLocked(snapshot)
        }
        return snapshot
    }

    private fun persistLocked(s: GeminiQuotaSnapshot) {
        store.write { ed ->
            ed.putString(KEY_DAY_KEY, s.dayKey)
            ed.putString(KEY_MONTH_KEY, s.monthKey)
            ed.putInt(KEY_TODAY_SESSIONS, s.todaySessions)
            ed.putLong(KEY_TODAY_SECONDS, s.todaySeconds)
            ed.putLong(KEY_TODAY_PROMPT_TOKENS, s.todayPromptTokens)
            ed.putLong(KEY_TODAY_RESPONSE_TOKENS, s.todayResponseTokens)
            ed.putLong(KEY_TODAY_TOTAL_TOKENS, s.todayTotalTokens)
            ed.putLong(KEY_MONTH_SECONDS, s.monthSeconds)
            ed.putLong(KEY_MONTH_TOTAL_TOKENS, s.monthTotalTokens)
            ed.putLong(KEY_DAILY_TOKEN_BUDGET, s.dailyTokenBudget)
            ed.putBoolean(KEY_AUTO_FALLBACK_BUDGET, s.autoFallbackOnDailyBudget)
            if (s.lastQuotaErrorAtMs != null && !s.lastQuotaErrorMessage.isNullOrBlank()) {
                ed.putLong(KEY_LAST_QUOTA_ERR_MS, s.lastQuotaErrorAtMs)
                ed.putString(KEY_LAST_QUOTA_ERR_MSG, s.lastQuotaErrorMessage)
            } else {
                ed.remove(KEY_LAST_QUOTA_ERR_MS)
                ed.remove(KEY_LAST_QUOTA_ERR_MSG)
            }
        }
    }

    private fun pruneMinuteWindowLocked(nowMs: Long) {
        while (minuteWindow.isNotEmpty()) {
            val (ts, count) = minuteWindow.first()
            if (nowMs - ts > MINUTE_WINDOW_MS || ts > nowMs) {
                minuteWindow.removeFirst()
                minuteWindowSum = (minuteWindowSum - count).coerceAtLeast(0L)
            } else {
                break
            }
        }
    }

    companion object {
        const val AI_STUDIO_USAGE_URL: String = "https://aistudio.google.com/usage"
        val DAILY_BUDGET_PRESETS: List<Long> = listOf(0L, 250_000L, 1_000_000L, 5_000_000L)

        private const val PREFS_NAME = "visor_gemini_quota_usage"
        private const val MINUTE_WINDOW_MS = 60_000L
        private const val MAX_ERROR_CHARS = 180

        private const val KEY_DAY_KEY = "day_key"
        private const val KEY_MONTH_KEY = "month_key"
        private const val KEY_TODAY_SESSIONS = "today_sessions"
        private const val KEY_TODAY_SECONDS = "today_seconds"
        private const val KEY_TODAY_PROMPT_TOKENS = "today_prompt_tokens"
        private const val KEY_TODAY_RESPONSE_TOKENS = "today_response_tokens"
        private const val KEY_TODAY_TOTAL_TOKENS = "today_total_tokens"
        private const val KEY_MONTH_SECONDS = "month_seconds"
        private const val KEY_MONTH_TOTAL_TOKENS = "month_total_tokens"
        private const val KEY_DAILY_TOKEN_BUDGET = "daily_token_budget"
        private const val KEY_AUTO_FALLBACK_BUDGET = "auto_fallback_daily_budget"
        private const val KEY_LAST_QUOTA_ERR_MS = "last_quota_err_ms"
        private const val KEY_LAST_QUOTA_ERR_MSG = "last_quota_err_msg"

        private val DAY_FORMATTER: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.ROOT).withZone(ZoneId.systemDefault())
        private val MONTH_FORMATTER: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyy-MM", Locale.ROOT).withZone(ZoneId.systemDefault())

        private fun formatDayKey(epochMs: Long): String =
            DAY_FORMATTER.format(Instant.ofEpochMilli(epochMs))

        private fun formatMonthKey(epochMs: Long): String =
            MONTH_FORMATTER.format(Instant.ofEpochMilli(epochMs))

        fun formatCompactTokens(tokens: Long): String = when {
            tokens >= 1_000_000L -> String.format(Locale.US, "%.1fM", tokens / 1_000_000.0).removeSuffix(".0M").let {
                if (it.endsWith("M")) it else "${it}M"
            }
            tokens >= 1_000L -> String.format(Locale.US, "%.1fk", tokens / 1_000.0).removeSuffix(".0k").let {
                if (it.endsWith("k")) it else "${it}k"
            }
            else -> tokens.toString()
        }

        fun formatDuration(totalSeconds: Long): String {
            val safe = totalSeconds.coerceAtLeast(0L)
            val hours = safe / 3_600L
            val minutes = (safe % 3_600L) / 60L
            val seconds = safe % 60L
            return when {
                hours > 0L -> "${hours}h ${minutes}m"
                minutes > 0L -> "${minutes}m ${seconds}s"
                else -> "${seconds}s"
            }
        }
    }
}
