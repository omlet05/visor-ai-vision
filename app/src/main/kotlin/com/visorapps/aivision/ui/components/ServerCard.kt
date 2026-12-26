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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.visorapps.aivision.R
import com.visorapps.aivision.domain.AppSettings
import com.visorapps.aivision.domain.ServerState
import com.visorapps.aivision.ui.theme.AiVisionColors
import com.visorapps.aivision.ui.theme.SectionCard
import com.visorapps.aivision.ui.theme.StatusPill
import com.visorapps.aivision.ui.theme.highContrastFieldColors

@Composable
fun ServerCard(
    serverState: ServerState,
    configuredPort: Int,
    onStartService: () -> Unit,
    onStopService: () -> Unit,
    onCopyUrl: (String) -> Unit,
    onApplyPort: (Int) -> Boolean,
) {
    val activePort = (serverState as? ServerState.Running)?.port ?: configuredPort
    val endpointUrl = "http://${AppSettings.DEFAULT_HOST}:$activePort/v1"
    var portInput by rememberSaveable(configuredPort) { mutableStateOf(configuredPort.toString()) }
    var portError by rememberSaveable { mutableStateOf(false) }

    val (statusLabel, statusDot) = when (serverState) {
        is ServerState.Running -> stringResource(R.string.server_status_running) to AiVisionColors.AccentGreen
        is ServerState.Starting -> stringResource(R.string.server_status_starting) to AiVisionColors.AccentWarn
        is ServerState.Stopped -> stringResource(R.string.server_status_stopped) to AiVisionColors.TextFaint
        is ServerState.Error -> stringResource(R.string.server_status_error, serverState.message) to AiVisionColors.AccentDanger
    }

    SectionCard(
        title = stringResource(R.string.server_card_title),
        trailing = { StatusPill(label = statusLabel, dotColor = statusDot) },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(AiVisionColors.CardElevated)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.server_url_label),
                    color = AiVisionColors.TextSecondary,
                    fontSize = 12.sp,
                )
                Text(
                    text = endpointUrl,
                    color = AiVisionColors.AccentCyan,
                    fontSize = 15.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                )
            }
            IconButton(
                onClick = { onCopyUrl(endpointUrl) },
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.ContentCopy,
                    contentDescription = stringResource(R.string.cd_copy_url),
                    tint = AiVisionColors.TextPrimary,
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            val isRunning = serverState is ServerState.Running || serverState is ServerState.Starting
            if (isRunning) {
                Button(
                    onClick = onStopService,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 52.dp),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AiVisionColors.AccentDanger,
                        contentColor = AiVisionColors.OnAccent,
                    ),
                ) {
                    Icon(Icons.Filled.Stop, contentDescription = null, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.server_toggle_stop), fontWeight = FontWeight.Bold)
                }
            } else {
                Button(
                    onClick = onStartService,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 52.dp),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AiVisionColors.AccentGreen,
                        contentColor = AiVisionColors.OnAccent,
                    ),
                ) {
                    Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.server_toggle_start), fontWeight = FontWeight.Bold)
                }
            }

            OutlinedButton(
                onClick = { onCopyUrl(endpointUrl) },
                border = BorderStroke(1.5.dp, AiVisionColors.AccentCyan),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.heightIn(min = 52.dp),
            ) {
                Text(
                    text = stringResource(R.string.server_copy_url),
                    color = AiVisionColors.AccentCyan,
                    fontWeight = FontWeight.Bold,
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = portInput,
                onValueChange = { raw ->
                    portInput = raw.filter { it.isDigit() }.take(5)
                    portError = false
                },
                label = { Text(stringResource(R.string.server_port_label)) },
                singleLine = true,
                isError = portError,
                supportingText = if (portError) {
                    { Text(stringResource(R.string.server_port_invalid), color = AiVisionColors.AccentDanger) }
                } else {
                    null
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                colors = highContrastFieldColors(),
                modifier = Modifier.weight(1f),
            )
            OutlinedButton(
                onClick = {
                    val parsed = portInput.toIntOrNull()
                    portError = parsed == null || !onApplyPort(parsed)
                },
                enabled = portInput.toIntOrNull() != configuredPort && portInput.isNotBlank(),
                border = BorderStroke(1.dp, AiVisionColors.Border),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.heightIn(min = 52.dp),
            ) {
                Text(stringResource(R.string.server_port_apply), color = AiVisionColors.TextPrimary)
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(AiVisionColors.Background)
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = stringResource(R.string.server_guide_title),
                color = AiVisionColors.TextPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = stringResource(R.string.server_guide_step1),
                color = AiVisionColors.TextSecondary,
                fontSize = 13.sp,
                lineHeight = 18.sp,
            )
            Text(
                text = stringResource(R.string.server_guide_step2),
                color = AiVisionColors.TextSecondary,
                fontSize = 13.sp,
                lineHeight = 18.sp,
            )
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Filled.Security,
                contentDescription = null,
                tint = AiVisionColors.AccentGreen,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = stringResource(R.string.server_security_note),
                color = AiVisionColors.TextSecondary,
                fontSize = 13.sp,
            )
        }
    }
}
