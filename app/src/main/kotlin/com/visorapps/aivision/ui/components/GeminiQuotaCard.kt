package com.visorapps.aivision.ui.components

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.core.net.toUri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.visorapps.aivision.R
import com.visorapps.aivision.domain.AppSettings
import com.visorapps.aivision.live.GeminiQuotaSnapshot
import com.visorapps.aivision.live.GeminiQuotaStore
import com.visorapps.aivision.ui.GeminiProbeState
import com.visorapps.aivision.ui.theme.AccessibleCard
import com.visorapps.aivision.ui.theme.AccessibleSwitchRow
import com.visorapps.aivision.ui.theme.AiVisionColors
import com.visorapps.aivision.ui.theme.ChoiceChipRow
import com.visorapps.aivision.ui.theme.MiniTag
import com.visorapps.aivision.ui.theme.StatusPill
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GeminiQuotaCard(
    settings: AppSettings,
    quota: GeminiQuotaSnapshot,
    probeState: GeminiProbeState,
    onVerifyApiKey: () -> Unit,
    onSelectDailyBudget: (Long) -> Unit,
    onAutoFallbackBudgetToggle: (Boolean) -> Unit,
    onResetUsage: () -> Unit,
    onDismissQuotaError: () -> Unit,
) {
    val context = LocalContext.current
    var expanded by rememberSaveable { mutableStateOf(quota.lastQuotaErrorAtMs != null) }
    LaunchedEffect(quota.lastQuotaErrorAtMs) {
        if (quota.lastQuotaErrorAtMs != null) {
            expanded = true
        }
    }

    val progress = quota.dailyBudgetProgress
    val (pillLabel, pillColor) = when {
        quota.lastQuotaErrorAtMs != null ->
            stringResource(R.string.gemini_quota_status_429) to AiVisionColors.AccentDanger
        quota.isDailyBudgetExceeded ->
            stringResource(R.string.gemini_quota_status_budget_hit) to AiVisionColors.AccentDanger
        progress != null && progress >= 0.75f ->
            stringResource(R.string.gemini_quota_status_warn) to AiVisionColors.AccentWarn
        else ->
            stringResource(R.string.gemini_quota_status_ok) to AiVisionColors.AccentGreen
    }
    val expandStateDesc = stringResource(if (expanded) R.string.state_expanded else R.string.state_collapsed)
    val sessionsSummary = pluralStringResource(
        R.plurals.gemini_quota_sessions,
        quota.todaySessions,
        quota.todaySessions,
    )

    AccessibleCard(
        borderColor = if (quota.lastQuotaErrorAtMs != null || quota.isDailyBudgetExceeded) {
            AiVisionColors.AccentDanger
        } else {
            AiVisionColors.Border
        },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .clickable(role = Role.Button) { expanded = !expanded }
                .semantics { stateDescription = expandStateDesc },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = stringResource(R.string.section_gemini_quota),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = AiVisionColors.TextPrimary,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = stringResource(
                        R.string.gemini_quota_collapsed_summary,
                        GeminiQuotaStore.formatCompactTokens(quota.todayTotalTokens),
                        sessionsSummary,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = AiVisionColors.TextSecondary,
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                StatusPill(label = pillLabel, dotColor = pillColor)
                Icon(
                    imageVector = if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                    contentDescription = null,
                    tint = AiVisionColors.AccentCyan,
                    modifier = Modifier.size(28.dp),
                )
            }
        }

        if (expanded) {
            HorizontalDivider(color = AiVisionColors.Border)

            if (quota.lastQuotaErrorAtMs != null) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(AiVisionColors.CardElevated)
                    .padding(12.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Warning,
                        contentDescription = null,
                        tint = AiVisionColors.AccentDanger,
                        modifier = Modifier.size(20.dp),
                    )
                    Text(
                        text = stringResource(
                            R.string.gemini_quota_error_banner,
                            formatQuotaTime(quota.lastQuotaErrorAtMs),
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Bold,
                        color = AiVisionColors.AccentDanger,
                        modifier = Modifier.weight(1f),
                    )
                }
                quota.lastQuotaErrorMessage?.let { detail ->
                    Text(
                        text = detail,
                        style = MaterialTheme.typography.bodyMedium,
                        color = AiVisionColors.TextSecondary,
                    )
                }
                TextButton(
                    onClick = onDismissQuotaError,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(
                        text = stringResource(R.string.btn_dismiss_quota_alert),
                        color = AiVisionColors.AccentCyan,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }

        // Today telemetry
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = stringResource(R.string.gemini_quota_today_label, quota.dayKey),
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Bold,
                color = AiVisionColors.TextPrimary,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                MiniTag(
                    label = stringResource(
                        R.string.gemini_quota_total_tokens,
                        GeminiQuotaStore.formatCompactTokens(quota.todayTotalTokens),
                    ),
                    accent = AiVisionColors.AccentCyan,
                )
                MiniTag(
                    label = stringResource(
                        R.string.gemini_quota_in_out_tokens,
                        GeminiQuotaStore.formatCompactTokens(quota.todayPromptTokens),
                        GeminiQuotaStore.formatCompactTokens(quota.todayResponseTokens),
                    ),
                    accent = AiVisionColors.TextSecondary,
                )
                MiniTag(
                    label = pluralStringResource(
                        R.plurals.gemini_quota_sessions,
                        quota.todaySessions,
                        quota.todaySessions,
                    ),
                    accent = AiVisionColors.AccentGreen,
                )
                MiniTag(
                    label = stringResource(
                        R.string.gemini_quota_duration,
                        GeminiQuotaStore.formatDuration(quota.todaySeconds),
                    ),
                    accent = AiVisionColors.AccentGold,
                )
                MiniTag(
                    label = stringResource(
                        R.string.gemini_quota_tpm,
                        GeminiQuotaStore.formatCompactTokens(quota.rollingMinuteTokens),
                    ),
                    accent = AiVisionColors.AccentCyan,
                )
            }
        }

        // Month telemetry
        Text(
            text = stringResource(
                R.string.gemini_quota_month_summary,
                quota.monthKey,
                GeminiQuotaStore.formatCompactTokens(quota.monthTotalTokens),
                GeminiQuotaStore.formatDuration(quota.monthSeconds),
            ),
            style = MaterialTheme.typography.bodyMedium,
            color = AiVisionColors.TextSecondary,
        )

        // Optional Daily Budget Progress Bar
        if (progress != null) {
            val pct = (progress * 100f).roundToInt().coerceAtLeast(0)
            val barColor = when {
                progress >= 0.95f -> AiVisionColors.AccentDanger
                progress >= 0.75f -> AiVisionColors.AccentWarn
                else -> AiVisionColors.AccentCyan
            }
            val remaining = quota.remainingDailyTokens ?: 0L
            val budgetStateDesc = stringResource(
                R.string.gemini_quota_budget_state_cd,
                pct,
                GeminiQuotaStore.formatCompactTokens(remaining),
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics(mergeDescendants = true) { stateDescription = budgetStateDesc },
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = stringResource(
                            R.string.gemini_quota_budget_used,
                            GeminiQuotaStore.formatCompactTokens(quota.todayTotalTokens),
                            GeminiQuotaStore.formatCompactTokens(quota.dailyTokenBudget),
                            pct,
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = barColor,
                    )
                    Text(
                        text = stringResource(
                            R.string.gemini_quota_budget_remaining,
                            GeminiQuotaStore.formatCompactTokens(remaining),
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = AiVisionColors.TextSecondary,
                    )
                }
                LinearProgressIndicator(
                    progress = { progress.coerceIn(0f, 1f) },
                    color = barColor,
                    trackColor = AiVisionColors.CardElevated,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(10.dp)
                        .clip(RoundedCornerShape(5.dp)),
                )
            }
        }

        HorizontalDivider(color = AiVisionColors.Border)

        ChoiceChipRow(
            label = stringResource(R.string.label_gemini_daily_budget),
            options = GeminiQuotaStore.DAILY_BUDGET_PRESETS,
            selected = quota.dailyTokenBudget,
            optionLabel = { preset ->
                if (preset <= 0L) {
                    stringResource(R.string.gemini_budget_unlimited)
                } else {
                    GeminiQuotaStore.formatCompactTokens(preset)
                }
            },
            onSelect = onSelectDailyBudget,
        )

        if (quota.dailyTokenBudget > 0L) {
            AccessibleSwitchRow(
                title = stringResource(R.string.toggle_gemini_budget_fallback),
                description = stringResource(R.string.toggle_gemini_budget_fallback_desc),
                checked = quota.autoFallbackOnDailyBudget,
                onCheckedChange = onAutoFallbackBudgetToggle,
            )
        }

        HorizontalDivider(color = AiVisionColors.Border)

        // Probe Result Feedback (visible when user runs Test Gemini AI)
        GeminiProbeFeedbackBanner(probeState = probeState)

        // Action buttons
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (settings.hasGeminiLiveApiKey) {
                val checking = probeState is GeminiProbeState.Checking
                Button(
                    onClick = onVerifyApiKey,
                    enabled = !checking,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AiVisionColors.AccentCyan,
                        contentColor = AiVisionColors.OnAccent,
                    ),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp),
                ) {
                    if (checking) {
                        CircularProgressIndicator(
                            color = AiVisionColors.OnAccent,
                            strokeWidth = 2.5.dp,
                            modifier = Modifier.size(20.dp),
                        )
                    } else {
                        Icon(Icons.Filled.NetworkCheck, contentDescription = null, modifier = Modifier.size(20.dp))
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = stringResource(
                            if (checking) R.string.btn_testing_gemini_ai else R.string.btn_test_gemini_ai,
                        ),
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                OutlinedButton(
                    onClick = {
                        runCatching {
                            val intent = Intent(Intent.ACTION_VIEW, GeminiQuotaStore.AI_STUDIO_USAGE_URL.toUri())
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            context.startActivity(intent)
                        }.onFailure { err ->
                            if (err !is ActivityNotFoundException) {
                                // Ignore safely if browser cannot be opened.
                            }
                        }
                    },
                    border = BorderStroke(1.5.dp, AiVisionColors.AccentGold),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.heightIn(min = 52.dp),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                        contentDescription = null,
                        tint = AiVisionColors.AccentGold,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.btn_open_ai_studio_quotas),
                        color = AiVisionColors.AccentGold,
                        fontWeight = FontWeight.Bold,
                    )
                }

                OutlinedButton(
                    onClick = onResetUsage,
                    border = BorderStroke(1.dp, AiVisionColors.Border),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.heightIn(min = 52.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.DeleteSweep,
                        contentDescription = null,
                        tint = AiVisionColors.TextSecondary,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.btn_reset_gemini_usage),
                        color = AiVisionColors.TextPrimary,
                    )
                }
            }
        }

        Text(
            text = stringResource(R.string.gemini_quota_google_api_note),
            style = MaterialTheme.typography.bodyMedium,
            color = AiVisionColors.TextSecondary,
        )
        }
    }
}

@Composable
fun GeminiProbeFeedbackBanner(probeState: GeminiProbeState) {
    if (probeState is GeminiProbeState.Idle) return

    val (message, color, isSuccess) = when (probeState) {
        GeminiProbeState.Idle -> return
        GeminiProbeState.Checking -> Triple(
            stringResource(R.string.gemini_probe_checking),
            AiVisionColors.AccentCyan,
            false,
        )
        is GeminiProbeState.Valid -> {
            val liveCount = probeState.liveModels.size
            val text = if (probeState.handshakeOk) {
                pluralStringResource(
                    R.plurals.gemini_probe_valid_live_ok,
                    liveCount,
                    probeState.configuredModel,
                    probeState.handshakeLatencyMs ?: 0L,
                    liveCount,
                )
            } else {
                pluralStringResource(
                    R.plurals.gemini_probe_valid_handshake_warn,
                    liveCount,
                    liveCount,
                    probeState.configuredModel,
                    probeState.handshakeDetail.orEmpty(),
                )
            }
            Triple(
                text,
                if (probeState.handshakeOk) AiVisionColors.AccentGreen else AiVisionColors.AccentWarn,
                probeState.handshakeOk,
            )
        }
        is GeminiProbeState.QuotaExceeded -> Triple(
            stringResource(R.string.gemini_probe_quota_exceeded, probeState.detail),
            AiVisionColors.AccentDanger,
            false,
        )
        is GeminiProbeState.InvalidKey -> Triple(
            stringResource(R.string.gemini_probe_invalid_key, probeState.httpCode),
            AiVisionColors.AccentDanger,
            false,
        )
        is GeminiProbeState.Error -> Triple(
            stringResource(R.string.gemini_probe_error, probeState.reason),
            AiVisionColors.AccentDanger,
            false,
        )
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(AiVisionColors.CardElevated)
            .padding(horizontal = 12.dp, vertical = 10.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        when {
            probeState is GeminiProbeState.Checking -> CircularProgressIndicator(
                color = AiVisionColors.AccentCyan,
                strokeWidth = 2.dp,
                modifier = Modifier.size(18.dp),
            )
            isSuccess -> Icon(
                imageVector = Icons.Filled.CheckCircle,
                contentDescription = null,
                tint = AiVisionColors.AccentGreen,
                modifier = Modifier.size(20.dp),
            )
            else -> Icon(
                imageVector = Icons.Filled.Warning,
                contentDescription = null,
                tint = color,
                modifier = Modifier.size(20.dp),
            )
        }
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            color = color,
        )
    }
}

private val QUOTA_TIME_FORMATTER: DateTimeFormatter =
    DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault())

private fun formatQuotaTime(epochMs: Long): String =
    QUOTA_TIME_FORMATTER.format(Instant.ofEpochMilli(epochMs))
