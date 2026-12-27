package com.visorapps.aivision.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.visorapps.aivision.R
import com.visorapps.aivision.astra.VisualMemoryEntry
import com.visorapps.aivision.ui.theme.AiVisionColors
import com.visorapps.aivision.ui.theme.MiniTag
import com.visorapps.aivision.ui.theme.SectionCard
import com.visorapps.aivision.ui.theme.highContrastFieldColors
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
fun VisualMemoryCard(
    memoryCount: Int,
    recentMemories: List<VisualMemoryEntry>,
    onRecall: (String) -> Unit,
    onClear: () -> Unit,
) {
    var query by remember { mutableStateOf("") }

    SectionCard(
        title = stringResource(R.string.section_visual_memory),
        trailing = {
            MiniTag(
                label = pluralStringResource(R.plurals.memory_count_badge, memoryCount, memoryCount),
                accent = if (memoryCount > 0) AiVisionColors.AccentCyan else AiVisionColors.TextFaint,
            )
        },
    ) {
        if (recentMemories.isEmpty()) {
            Text(
                text = stringResource(R.string.memory_empty_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = AiVisionColors.TextSecondary,
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                recentMemories.take(3).forEach { entry ->
                    val meta = listOfNotNull(
                        entry.mode,
                        formatMemoryTime(entry.timestampMs),
                    ).joinToString(" · ")
                    val fullEntryAccessibility = "$meta. ${entry.description}"
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(AiVisionColors.CardElevated)
                            .padding(horizontal = 12.dp, vertical = 10.dp)
                            .semantics(mergeDescendants = true) {
                                contentDescription = fullEntryAccessibility
                            },
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = meta,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = AiVisionColors.AccentCyan,
                        )
                        Text(
                            text = entry.description,
                            style = MaterialTheme.typography.bodyMedium,
                            color = AiVisionColors.TextPrimary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }

        HorizontalDivider(color = AiVisionColors.Border)

        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            label = { Text(stringResource(R.string.memory_query_hint)) },
            singleLine = true,
            colors = highContrastFieldColors(),
            modifier = Modifier.fillMaxWidth(),
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Button(
                onClick = { onRecall(query) },
                enabled = memoryCount > 0,
                colors = ButtonDefaults.buttonColors(
                    containerColor = AiVisionColors.AccentGold,
                    contentColor = AiVisionColors.OnAccent,
                    disabledContainerColor = AiVisionColors.CardElevated,
                    disabledContentColor = AiVisionColors.TextSecondary,
                ),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 56.dp),
            ) {
                Icon(Icons.Filled.Search, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.btn_memory_recall), fontWeight = FontWeight.Bold)
            }

            OutlinedButton(
                onClick = {
                    query = ""
                    onClear()
                },
                enabled = memoryCount > 0,
                border = BorderStroke(1.dp, if (memoryCount > 0) AiVisionColors.AccentDanger else AiVisionColors.Border),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.heightIn(min = 56.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.DeleteSweep,
                    contentDescription = null,
                    tint = if (memoryCount > 0) AiVisionColors.AccentDanger else AiVisionColors.TextFaint,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = stringResource(R.string.btn_memory_clear),
                    color = if (memoryCount > 0) AiVisionColors.AccentDanger else AiVisionColors.TextFaint,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
    }
}

private val MEMORY_TIME_FORMATTER: DateTimeFormatter =
    DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.systemDefault())

private fun formatMemoryTime(epochMs: Long): String =
    MEMORY_TIME_FORMATTER.format(Instant.ofEpochMilli(epochMs))
