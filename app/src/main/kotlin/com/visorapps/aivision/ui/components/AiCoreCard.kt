package com.visorapps.aivision.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.visorapps.aivision.R
import com.visorapps.aivision.domain.AiCoreState
import com.visorapps.aivision.ui.theme.AiVisionColors
import com.visorapps.aivision.ui.theme.MiniTag
import com.visorapps.aivision.ui.theme.SectionCard
import com.visorapps.aivision.ui.theme.StatusPill

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AiCoreCard(
    aiCoreState: AiCoreState,
    isScreenLocked: Boolean,
    onRefresh: () -> Unit,
    onDownload: () -> Unit,
) {
    val (statusText, dotColor) = when (aiCoreState) {
        AiCoreState.Checking -> stringResource(R.string.aicore_status_checking) to AiVisionColors.TextSecondary
        is AiCoreState.Ready -> if (isScreenLocked) {
            stringResource(R.string.aicore_status_ready_locked, aiCoreState.modelName) to AiVisionColors.AccentWarn
        } else {
            stringResource(R.string.aicore_status_ready, aiCoreState.modelName) to AiVisionColors.AccentGreen
        }
        AiCoreState.Downloadable -> stringResource(R.string.aicore_status_downloadable) to AiVisionColors.AccentCyan
        is AiCoreState.Downloading -> {
            val pct = aiCoreState.progressPercent
            val label = if (pct != null) {
                stringResource(R.string.aicore_status_downloading_progress, pct)
            } else {
                stringResource(R.string.aicore_status_downloading)
            }
            label to AiVisionColors.AccentCyan
        }
        AiCoreState.Unsupported -> stringResource(R.string.aicore_status_unsupported) to AiVisionColors.AccentDanger
        is AiCoreState.Unavailable -> stringResource(R.string.aicore_status_unavailable, aiCoreState.reason) to AiVisionColors.AccentWarn
    }

    SectionCard(
        title = stringResource(R.string.aicore_card_title),
        trailing = {
            IconButton(
                onClick = onRefresh,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Refresh,
                    contentDescription = stringResource(R.string.cd_refresh_aicore),
                    tint = AiVisionColors.AccentCyan,
                )
            }
        },
    ) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            StatusPill(label = statusText, dotColor = dotColor)
            MiniTag(
                label = stringResource(
                    if (isScreenLocked) R.string.screen_state_locked else R.string.screen_state_unlocked,
                ),
                accent = if (isScreenLocked) AiVisionColors.AccentWarn else AiVisionColors.AccentGreen,
            )
        }

        if (aiCoreState is AiCoreState.Downloading) {
            val pct = aiCoreState.progressPercent
            if (pct != null) {
                LinearProgressIndicator(
                    progress = { pct / 100f },
                    color = AiVisionColors.AccentCyan,
                    trackColor = AiVisionColors.CardElevated,
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                LinearProgressIndicator(
                    color = AiVisionColors.AccentCyan,
                    trackColor = AiVisionColors.CardElevated,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        if (aiCoreState is AiCoreState.Downloadable) {
            Button(
                onClick = onDownload,
                colors = ButtonDefaults.buttonColors(
                    containerColor = AiVisionColors.AccentGold,
                    contentColor = AiVisionColors.OnAccent,
                ),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp),
            ) {
                Icon(Icons.Filled.CloudDownload, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.aicore_btn_download),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
    }
}
