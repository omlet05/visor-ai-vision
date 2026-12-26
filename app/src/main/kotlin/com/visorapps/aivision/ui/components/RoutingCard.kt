package com.visorapps.aivision.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.visorapps.aivision.R
import com.visorapps.aivision.domain.InferenceStats
import com.visorapps.aivision.domain.RoutingPolicy
import com.visorapps.aivision.ui.theme.AiVisionColors
import com.visorapps.aivision.ui.theme.MiniTag
import com.visorapps.aivision.ui.theme.SectionCard

@Composable
fun RoutingCard(
    policy: RoutingPolicy,
    isScreenLocked: Boolean,
    lastStats: InferenceStats?,
    onSelectPolicy: (RoutingPolicy) -> Unit,
) {
    val options = listOf(
        RoutingPolicy.AUTO_AICORE_THEN_LOCAL to stringResource(R.string.routing_policy_auto),
        RoutingPolicy.LOCAL_ONLY to stringResource(R.string.routing_policy_local),
        RoutingPolicy.AICORE_ONLY to stringResource(R.string.routing_policy_aicore),
    )

    SectionCard(
        title = stringResource(R.string.routing_card_title),
        trailing = {
            MiniTag(
                label = stringResource(
                    if (isScreenLocked) R.string.screen_state_locked else R.string.screen_state_unlocked,
                ),
                accent = if (isScreenLocked) AiVisionColors.AccentWarn else AiVisionColors.AccentGreen,
            )
        },
    ) {
        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
            options.forEachIndexed { index, (optionPolicy, label) ->
                SegmentedButton(
                    selected = policy == optionPolicy,
                    onClick = { onSelectPolicy(optionPolicy) },
                    shape = SegmentedButtonDefaults.itemShape(index = index, count = options.size),
                    modifier = Modifier.heightIn(min = 48.dp),
                    label = {
                        Text(
                            text = label,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    },
                )
            }
        }

        val descriptionRes = when (policy) {
            RoutingPolicy.AUTO_AICORE_THEN_LOCAL -> R.string.routing_desc_auto
            RoutingPolicy.LOCAL_ONLY -> R.string.routing_desc_local
            RoutingPolicy.AICORE_ONLY -> R.string.routing_desc_aicore
        }
        Text(
            text = stringResource(descriptionRes),
            color = AiVisionColors.TextSecondary,
            fontSize = 14.sp,
            lineHeight = 20.sp,
        )

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(AiVisionColors.CardElevated)
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.routing_last_turn_label),
                    color = AiVisionColors.TextSecondary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
            if (lastStats == null) {
                Text(
                    text = stringResource(R.string.routing_no_turns_yet),
                    color = AiVisionColors.TextFaint,
                    fontSize = 14.sp,
                )
            } else {
                Text(
                    text = stringResource(
                        R.string.routing_stats_format,
                        lastStats.backendLabel,
                        lastStats.latencyMs,
                        lastStats.charsPerSecond,
                    ),
                    color = if (lastStats.fallbackReason != null) AiVisionColors.AccentWarn else AiVisionColors.AccentGreen,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                )
                lastStats.fallbackReason?.let { reason ->
                    Text(
                        text = stringResource(R.string.routing_fallback_reason, reason),
                        color = AiVisionColors.AccentWarn,
                        fontSize = 13.sp,
                    )
                }
            }
        }
    }
}
