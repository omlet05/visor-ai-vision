package com.visorapps.aivision.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.macedonga.visor.kit.protocol.Link
import com.macedonga.visor.kit.protocol.ListeningStart
import com.macedonga.visor.kit.protocol.Scope
import com.visorapps.aivision.R
import com.visorapps.aivision.domain.VisionRuntimeState
import com.visorapps.aivision.domain.VisorConnectionState
import com.visorapps.aivision.ui.theme.AiVisionColors
import com.visorapps.aivision.ui.theme.MiniTag
import com.visorapps.aivision.ui.theme.SectionCard
import com.visorapps.aivision.ui.theme.StatusPill

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VisorVdkCard(
    runtime: VisionRuntimeState,
    onRequestScopes: () -> Unit,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
) {
    val (statusLabel, dotColor) = when (runtime.visorConnection) {
        VisorConnectionState.MISSING -> stringResource(R.string.vdk_status_not_installed) to AiVisionColors.TextFaint
        VisorConnectionState.DISCONNECTED -> stringResource(R.string.vdk_status_disconnected) to AiVisionColors.TextFaint
        VisorConnectionState.CONNECTING -> stringResource(R.string.vdk_status_connecting) to AiVisionColors.AccentWarn
        VisorConnectionState.CONNECTED -> stringResource(R.string.vdk_status_connected) to AiVisionColors.AccentGreen
        VisorConnectionState.ERROR -> stringResource(
            R.string.vdk_status_error,
            runtime.connectionError.orEmpty(),
        ) to AiVisionColors.AccentDanger
    }

    SectionCard(
        title = stringResource(R.string.vdk_card_title),
        trailing = { StatusPill(label = statusLabel, dotColor = dotColor) },
    ) {
        runtime.glasses?.let { glasses ->
            val defaultName = stringResource(R.string.status_glasses_default_name)
            val name = glasses.displayName ?: defaultName
            val linkText = when {
                !glasses.paired -> stringResource(R.string.status_glasses_unpaired)
                glasses.link == Link.CONNECTED -> stringResource(R.string.status_glasses_connected, name)
                glasses.link == Link.CONNECTING -> stringResource(R.string.status_glasses_connecting, name)
                else -> stringResource(R.string.status_glasses_disconnected)
            }
            Text(
                text = linkText,
                color = AiVisionColors.TextPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
            )
            glasses.battery?.let { pct ->
                val batteryText = if (glasses.charging == true) {
                    stringResource(R.string.status_battery_charging, pct)
                } else {
                    stringResource(R.string.status_battery_percent, pct)
                }
                Text(
                    text = batteryText,
                    color = AiVisionColors.AccentCyan,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
        }

        if (runtime.visorAssistantListening) {
            MiniTag(
                label = stringResource(
                    R.string.vdk_assistant_listening_active,
                    listeningStartLabel(runtime.visorAssistantListeningStart),
                ),
                accent = AiVisionColors.AccentGold,
            )
        }

        // Show all unified VDK scopes (Core + Optional Astra scopes: granted green, missing amber).
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            VisionRuntimeState.CORE_SCOPES.forEach { scope ->
                val granted = scope in runtime.grantedScopes
                MiniTag(
                    label = scopeDisplayName(scope),
                    accent = if (granted) AiVisionColors.AccentGreen else AiVisionColors.AccentDanger,
                )
            }
            VisionRuntimeState.OPTIONAL_SCOPES.forEach { scope ->
                val granted = scope in runtime.grantedScopes
                MiniTag(
                    label = scopeDisplayName(scope),
                    accent = if (granted) AiVisionColors.AccentCyan else AiVisionColors.AccentWarn,
                )
            }
        }

        if (runtime.grantedScopes.isEmpty() && runtime.visorConnection == VisorConnectionState.CONNECTED) {
            Text(
                text = stringResource(R.string.vdk_scopes_none),
                color = AiVisionColors.AccentWarn,
                fontSize = 13.sp,
            )
        }

        Text(
            text = stringResource(R.string.vdk_voice_hint),
            color = AiVisionColors.TextSecondary,
            fontSize = 13.sp,
            lineHeight = 19.sp,
        )

        if (runtime.visorInstalled) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Button(
                    onClick = onRequestScopes,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AiVisionColors.AccentGold,
                        contentColor = AiVisionColors.OnAccent,
                    ),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 52.dp),
                ) {
                    Text(stringResource(R.string.vdk_btn_request_scopes), fontWeight = FontWeight.Bold)
                }

                val isActive = runtime.visorConnection == VisorConnectionState.CONNECTED ||
                    runtime.visorConnection == VisorConnectionState.CONNECTING
                if (isActive) {
                    OutlinedButton(
                        onClick = onDisconnect,
                        border = BorderStroke(1.dp, AiVisionColors.Border),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.heightIn(min = 52.dp),
                    ) {
                        Text(stringResource(R.string.vdk_btn_disconnect), color = AiVisionColors.TextPrimary)
                    }
                } else {
                    OutlinedButton(
                        onClick = onConnect,
                        border = BorderStroke(1.5.dp, AiVisionColors.AccentCyan),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.heightIn(min = 52.dp),
                    ) {
                        Text(stringResource(R.string.vdk_btn_connect), color = AiVisionColors.AccentCyan, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
fun scopeDisplayName(scope: Scope): String = when (scope) {
    Scope.CAMERA -> stringResource(R.string.scope_camera)
    Scope.INPUTS -> stringResource(R.string.scope_inputs)
    Scope.VOICE -> stringResource(R.string.scope_voice)
    Scope.STATE -> stringResource(R.string.scope_state)
    Scope.MOTION -> stringResource(R.string.scope_motion)
    Scope.ASSISTANT -> stringResource(R.string.scope_assistant)
    Scope.MICROPHONE -> stringResource(R.string.scope_microphone)
    Scope.SETTINGS -> stringResource(R.string.scope_settings)
    Scope.LISTENING -> stringResource(R.string.scope_listening)
    else -> scope.id
}

@Composable
fun listeningStartLabel(startId: String?): String = when (startId) {
    ListeningStart.WAKE_WORD.id -> stringResource(R.string.listening_start_wake_word)
    ListeningStart.FOLLOW_UP.id -> stringResource(R.string.listening_start_follow_up)
    ListeningStart.LIVE_AI.id -> stringResource(R.string.listening_start_live_ai)
    else -> stringResource(R.string.listening_start_other)
}
