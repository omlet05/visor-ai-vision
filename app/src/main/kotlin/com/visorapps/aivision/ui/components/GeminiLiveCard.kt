package com.visorapps.aivision.ui.components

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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.visorapps.aivision.R
import com.visorapps.aivision.domain.AppSettings
import com.visorapps.aivision.domain.VisionRuntimeState
import com.visorapps.aivision.live.GeminiLiveConfig
import com.visorapps.aivision.live.GeminiLivePersona
import com.visorapps.aivision.live.GeminiLiveState
import com.visorapps.aivision.live.GeminiLiveVoice
import com.visorapps.aivision.live.GeminiQuotaStore
import com.visorapps.aivision.ui.GeminiKeyFeedbackState
import com.visorapps.aivision.ui.GeminiProbeState
import com.visorapps.aivision.ui.theme.AccessibleCard
import com.visorapps.aivision.ui.theme.AccessibleSwitchRow
import com.visorapps.aivision.ui.theme.AiVisionColors
import com.visorapps.aivision.ui.theme.ChoiceChipRow
import com.visorapps.aivision.ui.theme.MiniTag
import com.visorapps.aivision.ui.theme.StatusPill
import com.visorapps.aivision.ui.theme.highContrastFieldColors

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GeminiLiveActiveBanner(
    runtime: VisionRuntimeState,
    onStop: () -> Unit,
) {
    val state = runtime.geminiLiveState
    if (state is GeminiLiveState.Idle) return

    val (statusLabel, dotColor) = when (state) {
        GeminiLiveState.Idle -> stringResource(R.string.gemini_state_idle) to AiVisionColors.TextFaint
        GeminiLiveState.Connecting -> stringResource(R.string.gemini_state_connecting) to AiVisionColors.AccentWarn
        GeminiLiveState.Listening -> stringResource(R.string.gemini_state_listening) to AiVisionColors.AccentGreen
        GeminiLiveState.Speaking -> stringResource(R.string.gemini_state_speaking) to AiVisionColors.AccentCyan
        is GeminiLiveState.Reconnecting -> stringResource(R.string.gemini_state_reconnecting, state.reason) to AiVisionColors.AccentWarn
        is GeminiLiveState.Error -> stringResource(R.string.gemini_state_error, state.message) to AiVisionColors.AccentDanger
    }

    AccessibleCard(
        borderColor = if (state is GeminiLiveState.Error) AiVisionColors.AccentDanger else AiVisionColors.AccentGold,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = stringResource(R.string.gemini_live_banner_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = AiVisionColors.TextPrimary,
                modifier = Modifier
                    .weight(1f)
                    .semantics { heading() },
            )
            StatusPill(label = statusLabel, dotColor = dotColor)
        }

        val stats = runtime.geminiLiveStats
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            runtime.activeLiveAudioRoute?.let { liveRoute ->
                MiniTag(
                    label = stringResource(R.string.live_route_active_badge, liveRoute),
                    accent = AiVisionColors.AccentCyan,
                )
            }
            MiniTag(
                label = pluralStringResource(R.plurals.gemini_stats_frames, stats.framesSent, stats.framesSent),
                accent = AiVisionColors.AccentCyan,
            )
            MiniTag(
                label = pluralStringResource(R.plurals.gemini_stats_audio, stats.audioChunksSent, stats.audioChunksSent),
                accent = AiVisionColors.AccentGreen,
            )
            MiniTag(
                label = pluralStringResource(R.plurals.gemini_stats_audio_rx, stats.audioChunksReceived, stats.audioChunksReceived),
                accent = AiVisionColors.AccentGold,
            )
            if (stats.sessionTotalTokens > 0L) {
                MiniTag(
                    label = stringResource(
                        R.string.gemini_stats_tokens,
                        GeminiQuotaStore.formatCompactTokens(stats.sessionTotalTokens),
                    ),
                    accent = AiVisionColors.AccentCyan,
                )
            }
            if (stats.bargeInCount > 0) {
                MiniTag(
                    label = pluralStringResource(R.plurals.gemini_stats_barge_in, stats.bargeInCount, stats.bargeInCount),
                    accent = AiVisionColors.AccentWarn,
                )
            }
        }

        runtime.geminiLiveTranscript?.let { transcript ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(AiVisionColors.CardElevated)
                    .padding(12.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (transcript.userText.isNotBlank()) {
                    Text(
                        text = stringResource(R.string.gemini_transcript_user, transcript.userText),
                        style = MaterialTheme.typography.bodyMedium,
                        color = AiVisionColors.AccentCyan,
                    )
                }
                if (transcript.assistantText.isNotBlank()) {
                    Text(
                        text = stringResource(R.string.gemini_transcript_assistant, transcript.assistantText),
                        style = MaterialTheme.typography.bodyLarge,
                        color = AiVisionColors.TextPrimary,
                    )
                }
            }
        }

        if (runtime.isGeminiLiveActive) {
            Button(
                onClick = onStop,
                colors = ButtonDefaults.buttonColors(
                    containerColor = AiVisionColors.AccentDanger,
                    contentColor = AiVisionColors.OnAccent,
                ),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp),
            ) {
                Icon(Icons.Filled.Stop, contentDescription = null, modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.btn_stop_gemini_live), fontSize = 16.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GeminiLiveConfigCard(
    settings: AppSettings,
    keyFeedback: GeminiKeyFeedbackState,
    probeState: GeminiProbeState,
    onSaveApiKey: (String) -> Unit,
    onClearApiKey: () -> Unit,
    onTestGeminiAi: () -> Unit,
    onSelectModel: (String) -> Unit,
    onSelectVoice: (String) -> Unit,
    onSelectPersona: (GeminiLivePersona) -> Unit,
    onVisionToggle: (Boolean) -> Unit,
    onGoogleSearchToggle: (Boolean) -> Unit,
    onBargeInToggle: (Boolean) -> Unit,
) {
    var expanded by rememberSaveable { mutableStateOf(!settings.hasGeminiLiveApiKey) }
    var apiKeyDraft by remember { mutableStateOf("") }
    var showApiKey by remember { mutableStateOf(false) }
    var customModelDraft by rememberSaveable(settings.geminiLiveModel) { mutableStateOf(settings.geminiLiveModel) }

    val stateDesc = stringResource(if (expanded) R.string.state_expanded else R.string.state_collapsed)

    AccessibleCard {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .clickable(role = Role.Button) { expanded = !expanded }
                .semantics { stateDescription = stateDesc },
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
                    text = stringResource(R.string.section_gemini_live_config),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = AiVisionColors.TextPrimary,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = if (settings.hasGeminiLiveApiKey) {
                        stringResource(R.string.gemini_key_configured_summary, settings.geminiLiveModel, settings.geminiLiveVoice)
                    } else {
                        stringResource(R.string.gemini_key_missing_summary)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (settings.hasGeminiLiveApiKey) AiVisionColors.AccentGreen else AiVisionColors.AccentWarn,
                )
            }
            Icon(
                imageVector = if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                contentDescription = null,
                tint = AiVisionColors.AccentCyan,
                modifier = Modifier.size(28.dp),
            )
        }

        if (expanded) {
            HorizontalDivider(color = AiVisionColors.Border)

            val keyVisibilityState = stringResource(
                if (showApiKey) R.string.state_key_visible else R.string.state_key_masked,
            )
            OutlinedTextField(
                value = apiKeyDraft,
                onValueChange = { apiKeyDraft = it },
                label = { Text(stringResource(R.string.field_gemini_api_key)) },
                placeholder = {
                    Text(
                        text = stringResource(R.string.field_gemini_api_key_placeholder),
                        color = AiVisionColors.TextSecondary,
                    )
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Password,
                    autoCorrectEnabled = false,
                ),
                visualTransformation = if (showApiKey) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(
                        onClick = { showApiKey = !showApiKey },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .semantics { stateDescription = keyVisibilityState },
                    ) {
                        Icon(
                            imageVector = if (showApiKey) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                            contentDescription = stringResource(
                                if (showApiKey) R.string.cd_hide_api_key else R.string.cd_show_api_key,
                            ),
                            tint = AiVisionColors.TextSecondary,
                        )
                    }
                },
                colors = highContrastFieldColors(),
                modifier = Modifier.fillMaxWidth(),
            )

            if (settings.hasGeminiLiveApiKey) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Key,
                        contentDescription = null,
                        tint = AiVisionColors.AccentGreen,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = stringResource(R.string.gemini_api_key_saved_badge),
                        style = MaterialTheme.typography.bodyMedium,
                        color = AiVisionColors.AccentGreen,
                    )
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Button(
                    onClick = {
                        onSaveApiKey(apiKeyDraft)
                        apiKeyDraft = ""
                    },
                    enabled = apiKeyDraft.isNotBlank(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AiVisionColors.AccentGold,
                        contentColor = AiVisionColors.OnAccent,
                    ),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.heightIn(min = 52.dp),
                ) {
                    Text(stringResource(R.string.btn_save_gemini_key), fontWeight = FontWeight.Bold)
                }

                if (settings.hasGeminiLiveApiKey) {
                    val checking = probeState is GeminiProbeState.Checking
                    OutlinedButton(
                        onClick = onTestGeminiAi,
                        enabled = !checking,
                        border = BorderStroke(1.5.dp, AiVisionColors.AccentCyan),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.heightIn(min = 52.dp),
                    ) {
                        if (checking) {
                            CircularProgressIndicator(
                                color = AiVisionColors.AccentCyan,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(18.dp),
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Filled.NetworkCheck,
                                contentDescription = null,
                                tint = AiVisionColors.AccentCyan,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = stringResource(
                                if (checking) R.string.btn_testing_gemini_ai else R.string.btn_test_gemini_ai,
                            ),
                            color = AiVisionColors.AccentCyan,
                            fontWeight = FontWeight.Bold,
                        )
                    }

                    OutlinedButton(
                        onClick = {
                            apiKeyDraft = ""
                            onClearApiKey()
                        },
                        border = BorderStroke(1.dp, AiVisionColors.AccentDanger),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.heightIn(min = 52.dp),
                    ) {
                        Text(stringResource(R.string.btn_clear_api_key), color = AiVisionColors.AccentDanger)
                    }
                }
            }

            if (settings.hasGeminiLiveApiKey) {
                GeminiProbeFeedbackBanner(probeState = probeState)
            }

            val keyNotice = when (keyFeedback) {
                GeminiKeyFeedbackState.Idle -> null
                GeminiKeyFeedbackState.Saved -> stringResource(R.string.gemini_key_saved_notice)
                GeminiKeyFeedbackState.Cleared -> stringResource(R.string.gemini_key_cleared_notice)
            }
            if (keyNotice != null) {
                Text(
                    text = keyNotice,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = AiVisionColors.AccentGreen,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }

            HorizontalDivider(color = AiVisionColors.Border)

            ChoiceChipRow(
                label = stringResource(R.string.label_gemini_model),
                options = GeminiLiveConfig.KNOWN_MODELS,
                selected = settings.geminiLiveModel,
                optionLabel = { it },
                onSelect = { model ->
                    customModelDraft = model
                    onSelectModel(model)
                },
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = customModelDraft,
                    onValueChange = { customModelDraft = it },
                    label = { Text(stringResource(R.string.field_gemini_custom_model)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        imeAction = ImeAction.Done,
                        autoCorrectEnabled = false,
                    ),
                    keyboardActions = KeyboardActions(
                        onDone = {
                            if (customModelDraft.isNotBlank()) {
                                onSelectModel(customModelDraft)
                            }
                        },
                    ),
                    colors = highContrastFieldColors(),
                    modifier = Modifier.weight(1f),
                )
                OutlinedButton(
                    onClick = { onSelectModel(customModelDraft) },
                    enabled = customModelDraft.isNotBlank() && customModelDraft.trim() != settings.geminiLiveModel,
                    border = BorderStroke(1.dp, AiVisionColors.AccentCyan),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.heightIn(min = 52.dp),
                ) {
                    Text(stringResource(R.string.btn_apply_model), color = AiVisionColors.AccentCyan)
                }
            }

            ChoiceChipRow(
                label = stringResource(R.string.label_gemini_voice),
                options = GeminiLiveVoice.entries,
                selected = GeminiLiveVoice.fromWireName(settings.geminiLiveVoice),
                optionLabel = { it.wireName },
                onSelect = { onSelectVoice(it.wireName) },
            )

            ChoiceChipRow(
                label = stringResource(R.string.label_gemini_persona),
                options = GeminiLivePersona.entries,
                selected = settings.geminiLivePersona,
                optionLabel = { persona ->
                    when (persona) {
                        GeminiLivePersona.ACCESSIBILITY -> stringResource(R.string.gemini_persona_accessibility)
                        GeminiLivePersona.ASSISTANT -> stringResource(R.string.gemini_persona_assistant)
                        GeminiLivePersona.LIVE_TRANSLATE -> stringResource(R.string.gemini_persona_translate)
                    }
                },
                onSelect = onSelectPersona,
            )

            HorizontalDivider(color = AiVisionColors.Border)

            AccessibleSwitchRow(
                title = stringResource(R.string.toggle_gemini_vision),
                description = stringResource(R.string.toggle_gemini_vision_desc),
                checked = settings.geminiLiveEnableVision,
                onCheckedChange = onVisionToggle,
            )

            AccessibleSwitchRow(
                title = stringResource(R.string.toggle_gemini_search),
                description = stringResource(R.string.toggle_gemini_search_desc),
                checked = settings.geminiLiveGoogleSearch,
                onCheckedChange = onGoogleSearchToggle,
            )

            AccessibleSwitchRow(
                title = stringResource(R.string.toggle_gemini_barge_in),
                description = stringResource(R.string.toggle_gemini_barge_in_desc),
                checked = settings.geminiLiveBargeIn,
                onCheckedChange = onBargeInToggle,
            )
        }
    }
}
