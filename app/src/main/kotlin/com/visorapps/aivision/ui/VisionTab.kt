package com.visorapps.aivision.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DocumentScanner
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.macedonga.visor.kit.protocol.Link
import com.macedonga.visor.kit.protocol.Scope
import com.visorapps.aivision.R
import com.visorapps.aivision.astra.SceneSensitivity
import com.visorapps.aivision.astra.TargetLanguage
import com.visorapps.aivision.domain.AiCoreState
import com.visorapps.aivision.domain.AnalysisSource
import com.visorapps.aivision.domain.AppLanguage
import com.visorapps.aivision.domain.AppSettings
import com.visorapps.aivision.domain.GestureTrigger
import com.visorapps.aivision.domain.HoldIntentAction
import com.visorapps.aivision.domain.LiteRtState
import com.visorapps.aivision.domain.LiveAnalysisMode
import com.visorapps.aivision.domain.LiveAudioChannel
import com.visorapps.aivision.domain.PhotoAnalysisMode
import com.visorapps.aivision.domain.SpeechOutputRoute
import com.visorapps.aivision.domain.VisionRuntimeState
import com.visorapps.aivision.domain.VisorConnectionState
import com.visorapps.aivision.live.GeminiLivePersona
import com.visorapps.aivision.live.GeminiLiveState
import com.visorapps.aivision.ui.components.AstraSettingsCard
import com.visorapps.aivision.ui.components.GeminiLiveActiveBanner
import com.visorapps.aivision.ui.components.GeminiLiveConfigCard
import com.visorapps.aivision.ui.components.GeminiQuotaCard
import com.visorapps.aivision.ui.components.VisualMemoryCard
import com.visorapps.aivision.ui.components.listeningStartLabel
import com.visorapps.aivision.ui.components.scopeDisplayName
import com.visorapps.aivision.ui.theme.AccessibleCard
import com.visorapps.aivision.ui.theme.AccessibleRadioOption
import com.visorapps.aivision.ui.theme.AccessibleSwitchRow
import com.visorapps.aivision.ui.theme.AiVisionColors
import com.visorapps.aivision.ui.theme.ChoiceChipRow
import com.visorapps.aivision.ui.theme.GiantActionButton
import com.visorapps.aivision.ui.theme.MiniTag
import com.visorapps.aivision.ui.theme.SectionHeading
import com.visorapps.aivision.ui.theme.highContrastFieldColors
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

@Composable
fun VisionTab(
    uiState: MainUiState,
    hasNotifPermission: Boolean,
    onRequestNotifications: () -> Unit,
    onRequestScopes: () -> Unit,
    onEnableCaptureAudio: () -> Unit,
    onTestGlassesAudio: () -> Unit,
    onTestLiveAudio: () -> Unit,
    onDescribeScene: () -> Unit,
    onReadText: () -> Unit,
    onTranslatePhoto: () -> Unit,
    onToggleLive: () -> Unit,
    onToggleGeminiLive: () -> Unit,
    onStopGeminiLive: () -> Unit,
    onToggleVoiceTranslate: () -> Unit,
    onTakeLiveHdPhoto: () -> Unit,
    onSpeakAnnouncement: (String) -> Unit,
    onRecallMemory: (String) -> Unit,
    onClearMemory: () -> Unit,
    onSelectLiveMode: (LiveAnalysisMode) -> Unit,
    onIntervalChange: (Float) -> Unit,
    onAppLanguageChange: (AppLanguage) -> Unit,
    onSpeechOutputRouteChange: (SpeechOutputRoute) -> Unit,
    onLiveAudioChannelChange: (LiveAudioChannel) -> Unit,
    onSmartFrameGatingToggle: (Boolean) -> Unit,
    onSceneSensitivityChange: (SceneSensitivity) -> Unit,
    onEarconsToggle: (Boolean) -> Unit,
    onStreamingSpeechToggle: (Boolean) -> Unit,
    onAutoPauseToggle: (Boolean) -> Unit,
    onTargetLanguageChange: (TargetLanguage) -> Unit,
    onSaveGeminiApiKey: (String) -> Unit,
    onClearGeminiApiKey: () -> Unit,
    onVerifyGeminiApiKey: () -> Unit,
    onSelectGeminiDailyBudget: (Long) -> Unit,
    onGeminiAutoFallbackBudgetToggle: (Boolean) -> Unit,
    onResetGeminiUsage: () -> Unit,
    onDismissGeminiQuotaError: () -> Unit,
    onSelectGeminiModel: (String) -> Unit,
    onSelectGeminiVoice: (String) -> Unit,
    onSelectGeminiPersona: (GeminiLivePersona) -> Unit,
    onGeminiVisionToggle: (Boolean) -> Unit,
    onGeminiSearchToggle: (Boolean) -> Unit,
    onGeminiBargeInToggle: (Boolean) -> Unit,
    onGesturesToggle: (Boolean) -> Unit,
    onPhotoGestureChange: (GestureTrigger) -> Unit,
    onLiveGestureChange: (GestureTrigger) -> Unit,
    onHoldIntentActionChange: (HoldIntentAction) -> Unit,
    onDefaultPhotoModeChange: (PhotoAnalysisMode) -> Unit,
    onOcrVlmFallbackToggle: (Boolean) -> Unit,
    onPhoneTtsFallbackToggle: (Boolean) -> Unit,
    onAlwaysPhoneTtsToggle: (Boolean) -> Unit,
    onHapticToggle: (Boolean) -> Unit,
    onExternalVlmOverrideToggle: (Boolean) -> Unit,
    onSaveExternalVlm: (String, String, String) -> Unit,
    onClearExternalKey: () -> Unit,
    onTestExternalVlm: (String, String) -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // 1. Giant Primary Accessibility Actions RIGHT AT THE TOP!
        item(key = "primary_actions") {
            PrimaryActionsSection(
                runtime = uiState.runtime,
                settings = uiState.settings,
                onDescribeScene = onDescribeScene,
                onReadText = onReadText,
                onTranslatePhoto = onTranslatePhoto,
                onToggleLive = onToggleLive,
                onToggleGeminiLive = onToggleGeminiLive,
                onToggleVoiceTranslate = onToggleVoiceTranslate,
                onTakeLiveHdPhoto = onTakeLiveHdPhoto,
            )
        }

        // 1b. Audio Route & Glasses Capture-Audio Concurrency Banner
        item(key = "audio_route_status") {
            AudioRouteAndCaptureCard(
                runtime = uiState.runtime,
                settings = uiState.settings,
                onSelectLiveAudioChannel = onLiveAudioChannelChange,
                onEnableCaptureAudio = onEnableCaptureAudio,
                onRequestScopes = onRequestScopes,
                onTestAudio = onTestGlassesAudio,
                onTestLiveAudio = onTestLiveAudio,
            )
        }

        // 1c. XR Wear-State / Thermal / Battery Auto-Pause Alert Banner
        if (uiState.runtime.livePausedReason != null) {
            item(key = "xr_guardrail_paused") {
                AccessibleCard(borderColor = AiVisionColors.AccentWarn) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Warning,
                            contentDescription = null,
                            tint = AiVisionColors.AccentWarn,
                            modifier = Modifier.size(22.dp),
                        )
                        Text(
                            text = stringResource(
                                R.string.banner_xr_guardrail_paused,
                                uiState.runtime.livePausedReason,
                            ),
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = AiVisionColors.AccentWarn,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                }
            }
        }

        // 1c. Active Gemini Live Status / Transcript / Stats Banner
        if (uiState.runtime.geminiLiveState !is GeminiLiveState.Idle) {
            item(key = "gemini_live_banner") {
                GeminiLiveActiveBanner(
                    runtime = uiState.runtime,
                    onStop = onStopGeminiLive,
                )
            }
        }

        // 2. Live Status & Last Announcement Card (LiveRegionMode.Polite + active backend!)
        item(key = "latest_announcement") {
            LatestAnnouncementSection(
                runtime = uiState.runtime,
                onSpeak = onSpeakAnnouncement,
            )
        }

        // 3. Compact Connection, AI Readiness & Core/Optional Scopes Card
        item(key = "connection_status") {
            ConnectionStatusCard(
                uiState = uiState,
                hasNotifPermission = hasNotifPermission,
                onRequestNotifications = onRequestNotifications,
                onRequestScopes = onRequestScopes,
            )
        }

        // 4. Visual Memory Card (Astra Local Episodic Memory)
        item(key = "visual_memory") {
            VisualMemoryCard(
                memoryCount = uiState.runtime.memoryCount,
                recentMemories = uiState.runtime.recentMemories,
                onRecall = onRecallMemory,
                onClear = onClearMemory,
            )
        }

        // 5. Real-Time Vision Settings (5 modes + cadence slider)
        item(key = "live_settings") {
            LiveSettingsSection(
                settings = uiState.settings,
                onSelectMode = onSelectLiveMode,
                onIntervalChange = onIntervalChange,
            )
        }

        // 6. Astra Smart Vision & Android XR Settings Card
        item(key = "astra_settings") {
            AstraSettingsCard(
                settings = uiState.settings,
                smartSkippedFrames = uiState.runtime.smartSkippedFrames,
                onSmartFrameGatingToggle = onSmartFrameGatingToggle,
                onSceneSensitivityChange = onSceneSensitivityChange,
                onEarconsToggle = onEarconsToggle,
                onStreamingSpeechToggle = onStreamingSpeechToggle,
                onAutoPauseToggle = onAutoPauseToggle,
                onTargetLanguageChange = onTargetLanguageChange,
                onAppLanguageChange = onAppLanguageChange,
                onSpeechOutputRouteChange = onSpeechOutputRouteChange,
                onLiveAudioChannelChange = onLiveAudioChannelChange,
            )
        }

        // 7. Gemini Live (Astra Cloud) Config Card
        item(key = "gemini_live_config") {
            GeminiLiveConfigCard(
                settings = uiState.settings,
                keyFeedback = uiState.geminiKeyFeedback,
                probeState = uiState.geminiProbeState,
                onSaveApiKey = onSaveGeminiApiKey,
                onClearApiKey = onClearGeminiApiKey,
                onTestGeminiAi = onVerifyGeminiApiKey,
                onSelectModel = onSelectGeminiModel,
                onSelectVoice = onSelectGeminiVoice,
                onSelectPersona = onSelectGeminiPersona,
                onVisionToggle = onGeminiVisionToggle,
                onGoogleSearchToggle = onGeminiSearchToggle,
                onBargeInToggle = onGeminiBargeInToggle,
            )
        }

        // 7b. Gemini AI Usage & Quota Card
        item(key = "gemini_quota") {
            GeminiQuotaCard(
                settings = uiState.settings,
                quota = uiState.geminiQuota,
                probeState = uiState.geminiProbeState,
                onVerifyApiKey = onVerifyGeminiApiKey,
                onSelectDailyBudget = onSelectGeminiDailyBudget,
                onAutoFallbackBudgetToggle = onGeminiAutoFallbackBudgetToggle,
                onResetUsage = onResetGeminiUsage,
                onDismissQuotaError = onDismissGeminiQuotaError,
            )
        }

        // 8. Glasses Controls, Gestures & Audio
        item(key = "hands_free") {
            HandsFreeSettingsSection(
                settings = uiState.settings,
                onGesturesToggle = onGesturesToggle,
                onPhotoGestureChange = onPhotoGestureChange,
                onLiveGestureChange = onLiveGestureChange,
                onHoldIntentActionChange = onHoldIntentActionChange,
                onDefaultPhotoModeChange = onDefaultPhotoModeChange,
                onOcrVlmFallbackToggle = onOcrVlmFallbackToggle,
                onPhoneTtsFallbackToggle = onPhoneTtsFallbackToggle,
                onAlwaysPhoneTtsToggle = onAlwaysPhoneTtsToggle,
                onHapticToggle = onHapticToggle,
            )
        }

        // 9. Voice Commands Reference
        item(key = "voice_commands") {
            VoiceCommandsCard()
        }

        // 10. Collapsible Optional External VLM Server Config (OFF by default)
        item(key = "external_vlm") {
            CollapsibleExternalVlmSection(
                settings = uiState.settings,
                feedback = uiState.externalVlmFeedback,
                onOverrideToggle = onExternalVlmOverrideToggle,
                onSave = onSaveExternalVlm,
                onClearKey = onClearExternalKey,
                onTestConnection = onTestExternalVlm,
            )
        }

        item(key = "bottom_spacer") {
            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

@Composable
private fun PrimaryActionsSection(
    runtime: VisionRuntimeState,
    settings: AppSettings,
    onDescribeScene: () -> Unit,
    onReadText: () -> Unit,
    onTranslatePhoto: () -> Unit,
    onToggleLive: () -> Unit,
    onToggleGeminiLive: () -> Unit,
    onToggleVoiceTranslate: () -> Unit,
    onTakeLiveHdPhoto: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            text = stringResource(R.string.app_name),
            style = MaterialTheme.typography.headlineLarge,
            color = AiVisionColors.TextPrimary,
            modifier = Modifier.semantics { heading() },
        )

        if (runtime.isBusyCapture) {
            LinearProgressIndicator(
                color = AiVisionColors.AccentGold,
                trackColor = AiVisionColors.CardElevated,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp),
            )
        }

        val busyState = if (runtime.isBusyCapture) stringResource(R.string.state_busy_working) else null

        GiantActionButton(
            title = stringResource(R.string.btn_describe_scene),
            subtitle = stringResource(
                if (settings.useExternalVlmOverride) {
                    R.string.btn_describe_scene_sub_external
                } else {
                    R.string.btn_describe_scene_sub_hybrid
                },
            ),
            icon = Icons.Filled.CameraAlt,
            containerColor = AiVisionColors.AccentGold,
            contentColor = AiVisionColors.OnAccent,
            enabled = !runtime.isBusyCapture,
            stateDescriptionText = busyState,
            onClick = onDescribeScene,
        )

        GiantActionButton(
            title = stringResource(R.string.btn_read_text),
            subtitle = stringResource(R.string.btn_read_text_sub),
            icon = Icons.Filled.DocumentScanner,
            containerColor = AiVisionColors.AccentCyan,
            contentColor = AiVisionColors.OnAccent,
            enabled = !runtime.isBusyCapture,
            stateDescriptionText = busyState,
            onClick = onReadText,
        )

        GiantActionButton(
            title = stringResource(R.string.btn_translate_sign),
            subtitle = stringResource(R.string.btn_translate_sign_sub, settings.targetLanguage.nativeName),
            icon = Icons.Filled.Translate,
            containerColor = AiVisionColors.AccentWarn,
            contentColor = AiVisionColors.OnAccent,
            enabled = !runtime.isBusyCapture,
            stateDescriptionText = busyState,
            onClick = onTranslatePhoto,
        )

        val liveRunning = runtime.isLiveRunning
        GiantActionButton(
            title = if (liveRunning) {
                stringResource(R.string.btn_stop_live)
            } else {
                stringResource(R.string.btn_start_live)
            },
            subtitle = if (liveRunning) {
                pluralStringResource(R.plurals.btn_stop_live_sub, runtime.liveAnalysisCount, runtime.liveAnalysisCount)
            } else {
                stringResource(R.string.btn_start_live_sub)
            },
            icon = if (liveRunning) Icons.Filled.Stop else Icons.Filled.PlayArrow,
            containerColor = if (liveRunning) AiVisionColors.AccentDanger else AiVisionColors.AccentGreen,
            contentColor = AiVisionColors.OnAccent,
            stateDescriptionText = if (liveRunning) {
                stringResource(R.string.state_live_active)
            } else {
                stringResource(R.string.state_live_inactive)
            },
            onClick = onToggleLive,
        )

        val geminiActive = runtime.isGeminiLiveActive
        GiantActionButton(
            title = if (geminiActive) {
                stringResource(R.string.btn_stop_gemini_live)
            } else {
                stringResource(R.string.btn_start_gemini_live)
            },
            subtitle = if (geminiActive) {
                stringResource(R.string.btn_gemini_live_running_sub, settings.geminiLiveModel)
            } else if (settings.hasGeminiLiveApiKey) {
                stringResource(R.string.btn_gemini_live_ready_sub, settings.geminiLiveModel, settings.geminiLiveVoice)
            } else {
                stringResource(R.string.btn_gemini_live_needs_key_sub)
            },
            icon = if (geminiActive) Icons.Filled.Stop else Icons.Filled.AutoAwesome,
            containerColor = if (geminiActive) AiVisionColors.AccentDanger else AiVisionColors.AccentCyan,
            contentColor = AiVisionColors.OnAccent,
            stateDescriptionText = if (geminiActive) {
                stringResource(R.string.state_live_active)
            } else {
                stringResource(R.string.state_live_inactive)
            },
            onClick = onToggleGeminiLive,
        )

        val voiceTranslateActive = runtime.voiceTranslateActive
        val voiceStateText = stringResource(
            if (voiceTranslateActive) R.string.state_live_active else R.string.state_live_inactive,
        )
        OutlinedButton(
            onClick = onToggleVoiceTranslate,
            border = BorderStroke(
                2.dp,
                if (voiceTranslateActive) AiVisionColors.AccentDanger else AiVisionColors.AccentCyan,
            ),
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 64.dp)
                .semantics {
                    stateDescription = voiceStateText
                },
        ) {
            Icon(
                imageVector = if (voiceTranslateActive) Icons.Filled.Stop else Icons.Filled.RecordVoiceOver,
                contentDescription = null,
                tint = if (voiceTranslateActive) AiVisionColors.AccentDanger else AiVisionColors.AccentCyan,
                modifier = Modifier.size(24.dp),
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (voiceTranslateActive) {
                        stringResource(R.string.btn_stop_voice_translate)
                    } else {
                        stringResource(R.string.btn_start_voice_translate)
                    },
                    color = AiVisionColors.TextPrimary,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = stringResource(R.string.btn_voice_translate_sub, settings.targetLanguage.nativeName),
                    color = AiVisionColors.TextSecondary,
                    fontSize = 13.sp,
                )
            }
        }

        if (liveRunning || geminiActive) {
            OutlinedButton(
                onClick = onTakeLiveHdPhoto,
                enabled = !runtime.isBusyCapture,
                border = BorderStroke(2.dp, AiVisionColors.AccentGold),
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 64.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.CameraAlt,
                    contentDescription = null,
                    tint = AiVisionColors.AccentGold,
                    modifier = Modifier.size(24.dp),
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.btn_live_hd_photo),
                        color = AiVisionColors.TextPrimary,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = stringResource(R.string.btn_live_hd_photo_sub),
                        color = AiVisionColors.TextSecondary,
                        fontSize = 13.sp,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AudioRouteAndCaptureCard(
    runtime: VisionRuntimeState,
    settings: AppSettings,
    onSelectLiveAudioChannel: (LiveAudioChannel) -> Unit,
    onEnableCaptureAudio: () -> Unit,
    onRequestScopes: () -> Unit,
    onTestAudio: () -> Unit,
    onTestLiveAudio: () -> Unit,
) {
    val hasSettingsScope = Scope.SETTINGS in runtime.grantedScopes
    val captureAudioBlocked = runtime.glassesCaptureAudioEnabled == false
    val needsSettingsPermission = runtime.visorConnection == VisorConnectionState.CONNECTED && !hasSettingsScope
    val showWarning = captureAudioBlocked || needsSettingsPermission

    val btName = runtime.audioOutputDeviceName
    val routeLabel = if (btName != null) {
        stringResource(R.string.audio_route_bluetooth, btName)
    } else {
        stringResource(R.string.audio_route_phone_speaker)
    }

    AccessibleCard(
        borderColor = if (showWarning) AiVisionColors.AccentWarn else AiVisionColors.Border,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = stringResource(R.string.section_audio_route),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = AiVisionColors.TextPrimary,
                modifier = Modifier.semantics { heading() },
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                MiniTag(
                    label = routeLabel,
                    accent = if (btName != null) AiVisionColors.AccentGreen else AiVisionColors.AccentWarn,
                )
                runtime.activeLiveAudioRoute?.let { liveRoute ->
                    MiniTag(
                        label = stringResource(R.string.live_route_active_badge, liveRoute),
                        accent = AiVisionColors.AccentCyan,
                    )
                }
                if (runtime.glassesCaptureAudioEnabled == true) {
                    MiniTag(
                        label = stringResource(R.string.capture_audio_badge_ok),
                        accent = AiVisionColors.AccentCyan,
                    )
                } else if (captureAudioBlocked) {
                    MiniTag(
                        label = stringResource(R.string.capture_audio_badge_muted),
                        accent = AiVisionColors.AccentWarn,
                    )
                }
            }
        }

        ChoiceChipRow(
            label = stringResource(R.string.label_live_audio_channel),
            options = LiveAudioChannel.entries,
            selected = settings.liveAudioChannel,
            optionLabel = { channel -> liveAudioChannelLabel(channel) },
            onSelect = onSelectLiveAudioChannel,
        )

        Text(
            text = stringResource(R.string.live_audio_channel_desc),
            style = MaterialTheme.typography.bodyMedium,
            color = AiVisionColors.TextSecondary,
        )

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            OutlinedButton(
                onClick = onTestAudio,
                border = BorderStroke(1.5.dp, AiVisionColors.AccentCyan),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.heightIn(min = 52.dp),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.VolumeUp,
                    contentDescription = null,
                    tint = AiVisionColors.AccentCyan,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = stringResource(R.string.btn_test_glasses_audio),
                    color = AiVisionColors.AccentCyan,
                    fontWeight = FontWeight.Bold,
                )
            }

            OutlinedButton(
                onClick = onTestLiveAudio,
                border = BorderStroke(1.5.dp, AiVisionColors.AccentGold),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.heightIn(min = 52.dp),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.VolumeUp,
                    contentDescription = null,
                    tint = AiVisionColors.AccentGold,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = stringResource(R.string.btn_test_live_audio),
                    color = AiVisionColors.AccentGold,
                    fontWeight = FontWeight.Bold,
                )
            }
        }

        if (showWarning) {
            HorizontalDivider(color = AiVisionColors.Border)
            Row(
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Warning,
                    contentDescription = null,
                    tint = AiVisionColors.AccentWarn,
                    modifier = Modifier
                        .padding(top = 2.dp)
                        .size(20.dp),
                )
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = stringResource(R.string.banner_capture_audio_muted_desc),
                        style = MaterialTheme.typography.bodyMedium,
                        color = AiVisionColors.AccentWarn,
                        fontWeight = FontWeight.SemiBold,
                    )
                    if (needsSettingsPermission) {
                        Text(
                            text = stringResource(R.string.banner_capture_audio_manual_hint),
                            style = MaterialTheme.typography.bodyMedium,
                            color = AiVisionColors.TextSecondary,
                        )
                    }
                }
            }

            if (hasSettingsScope) {
                Button(
                    onClick = onEnableCaptureAudio,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AiVisionColors.AccentGold,
                        contentColor = AiVisionColors.OnAccent,
                    ),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp),
                ) {
                    Text(
                        text = stringResource(R.string.btn_enable_capture_audio),
                        fontWeight = FontWeight.Bold,
                    )
                }
            } else {
                Button(
                    onClick = onRequestScopes,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AiVisionColors.AccentGold,
                        contentColor = AiVisionColors.OnAccent,
                    ),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp),
                ) {
                    Text(
                        text = stringResource(R.string.btn_grant_visor_settings),
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }

        runtime.captureAudioFeedback?.let { feedback ->
            Text(
                text = feedback,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = if (runtime.captureAudioFeedbackIsError) AiVisionColors.AccentDanger else AiVisionColors.AccentGreen,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LatestAnnouncementSection(
    runtime: VisionRuntimeState,
    onSpeak: (String) -> Unit,
) {
    val context = LocalContext.current
    var showHistory by rememberSaveable { mutableStateOf(false) }
    var copiedNotice by remember(runtime.announcementSeq) { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionHeading(text = stringResource(R.string.section_latest_result))

        AccessibleCard(
            borderColor = if (runtime.lastAnnouncement.isNotBlank()) {
                AiVisionColors.AccentCyan
            } else {
                AiVisionColors.Border
            },
        ) {
            if (runtime.lastAnnouncementSource != null || runtime.lastAnnouncementBackend != null) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    runtime.lastAnnouncementSource?.let { src ->
                        val timeFormatted = runtime.lastAnnouncementTimeMs?.let(::formatTime).orEmpty()
                        val badge = listOfNotNull(
                            sourceLabel(src),
                            timeFormatted.takeIf { it.isNotEmpty() },
                        ).joinToString(" · ")
                        MiniTag(label = badge, accent = AiVisionColors.AccentCyan)
                    }
                    runtime.lastAnnouncementBackend?.let { backend ->
                        MiniTag(
                            label = stringResource(R.string.backend_answered_by, backend),
                            accent = AiVisionColors.AccentGreen,
                        )
                    }
                }
            }

            Text(
                text = runtime.lastAnnouncement.ifBlank {
                    stringResource(R.string.latest_result_empty)
                },
                fontSize = 18.sp,
                lineHeight = 26.sp,
                color = AiVisionColors.TextPrimary,
                modifier = Modifier.semantics {
                    liveRegion = LiveRegionMode.Polite
                },
            )

            if (runtime.lastAnnouncement.isNotBlank()) {
                val repeatCd = stringResource(R.string.cd_repeat_announcement)
                val copyCd = stringResource(R.string.cd_copy_announcement)
                val copyLabel = stringResource(R.string.app_name)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Button(
                        onClick = { onSpeak(runtime.lastAnnouncement) },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = AiVisionColors.CardElevated,
                            contentColor = AiVisionColors.TextPrimary,
                        ),
                        border = BorderStroke(1.dp, AiVisionColors.Border),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 52.dp)
                            .semantics { contentDescription = repeatCd },
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.VolumeUp,
                            contentDescription = null,
                            tint = AiVisionColors.AccentGold,
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.btn_repeat_announcement),
                            fontWeight = FontWeight.Bold,
                        )
                    }

                    OutlinedButton(
                        onClick = {
                            val clipboard = context.getSystemService(ClipboardManager::class.java)
                            clipboard?.setPrimaryClip(
                                ClipData.newPlainText(copyLabel, runtime.lastAnnouncement),
                            )
                            copiedNotice = true
                        },
                        border = BorderStroke(1.dp, AiVisionColors.Border),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 52.dp)
                            .semantics { contentDescription = copyCd },
                    ) {
                        Icon(
                            imageVector = Icons.Filled.ContentCopy,
                            contentDescription = null,
                            tint = AiVisionColors.AccentCyan,
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.btn_copy_announcement),
                            color = AiVisionColors.TextPrimary,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }

                if (copiedNotice) {
                    Text(
                        text = stringResource(R.string.copied_feedback),
                        style = MaterialTheme.typography.bodyMedium,
                        color = AiVisionColors.AccentGreen,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
            }

            if (runtime.history.size > 1) {
                HorizontalDivider(color = AiVisionColors.Border)
                val historyStateDesc = stringResource(
                    if (showHistory) R.string.state_expanded else R.string.state_collapsed,
                )
                TextButton(
                    onClick = { showHistory = !showHistory },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .semantics { stateDescription = historyStateDesc },
                ) {
                    Text(
                        text = if (showHistory) {
                            stringResource(R.string.btn_hide_history)
                        } else {
                            stringResource(R.string.btn_show_history, runtime.history.size)
                        },
                        color = AiVisionColors.AccentCyan,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }

                if (showHistory) {
                    val replayCd = stringResource(R.string.cd_replay_history_item)
                    runtime.history.take(6).forEach { entry ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                val meta = listOfNotNull(
                                    sourceLabel(entry.source),
                                    entry.backendLabel,
                                    formatTime(entry.timestampMs),
                                ).joinToString(" · ")
                                Text(
                                    text = meta,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = AiVisionColors.AccentCyan,
                                )
                                Text(
                                    text = entry.text,
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = AiVisionColors.TextPrimary,
                                )
                            }
                            IconButton(
                                onClick = { onSpeak(entry.text) },
                                modifier = Modifier.minimumInteractiveComponentSize(),
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.VolumeUp,
                                    contentDescription = replayCd,
                                    tint = AiVisionColors.AccentGold,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ConnectionStatusCard(
    uiState: MainUiState,
    hasNotifPermission: Boolean,
    onRequestNotifications: () -> Unit,
    onRequestScopes: () -> Unit,
) {
    val runtime = uiState.runtime
    AccessibleCard {
        val visorText = when (runtime.visorConnection) {
            VisorConnectionState.MISSING -> stringResource(R.string.status_visor_missing)
            VisorConnectionState.CONNECTING -> stringResource(R.string.status_visor_connecting)
            VisorConnectionState.CONNECTED -> stringResource(
                R.string.status_visor_connected,
                runtime.visorVersion.orEmpty(),
            )
            VisorConnectionState.DISCONNECTED -> stringResource(R.string.status_visor_disconnected)
            VisorConnectionState.ERROR -> stringResource(
                R.string.status_visor_error,
                runtime.connectionError.orEmpty(),
            )
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            val isOk = runtime.visorConnection == VisorConnectionState.CONNECTED
            Icon(
                imageVector = if (isOk) Icons.Filled.CheckCircle else Icons.Filled.Warning,
                contentDescription = null,
                tint = if (isOk) AiVisionColors.AccentGreen else AiVisionColors.AccentGold,
                modifier = Modifier.size(22.dp),
            )
            Text(
                text = visorText,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
                color = AiVisionColors.TextPrimary,
            )
        }

        val (aiBadgeLabel, aiBadgeAccent) = when {
            runtime.isGeminiLiveActive ->
                stringResource(R.string.ai_badge_gemini_live, uiState.settings.geminiLiveModel) to AiVisionColors.AccentGold
            uiState.settings.useExternalVlmOverride ->
                stringResource(R.string.ai_badge_external_vlm, uiState.settings.externalVlmModel) to AiVisionColors.AccentCyan
            uiState.aiCoreState is AiCoreState.Ready && !uiState.isScreenLocked ->
                stringResource(R.string.ai_badge_hybrid_aicore) to AiVisionColors.AccentGreen
            uiState.liteRtState is LiteRtState.Ready ->
                stringResource(R.string.ai_badge_hybrid_litert, uiState.liteRtState.modelFileName) to AiVisionColors.AccentGreen
            else ->
                stringResource(R.string.ai_badge_hybrid_ocr_only) to AiVisionColors.AccentWarn
        }
        MiniTag(label = aiBadgeLabel, accent = aiBadgeAccent)

        if (runtime.visorAssistantListening) {
            MiniTag(
                label = stringResource(
                    R.string.vdk_assistant_listening_active,
                    listeningStartLabel(runtime.visorAssistantListeningStart),
                ),
                accent = AiVisionColors.AccentGold,
            )
        }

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
                style = MaterialTheme.typography.bodyMedium,
                color = AiVisionColors.TextSecondary,
            )
            glasses.battery?.let { percent ->
                val batteryText = if (glasses.charging == true) {
                    stringResource(R.string.status_battery_charging, percent)
                } else {
                    stringResource(R.string.status_battery_percent, percent)
                }
                Text(
                    text = batteryText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = AiVisionColors.AccentCyan,
                    fontWeight = FontWeight.Medium,
                )
            }
        }

        if (runtime.visorInstalled) {
            val missingCore = runtime.missingCoreScopes
            val missingOptional = runtime.missingOptionalScopes
            when {
                missingCore.isNotEmpty() -> {
                    val missingNames = (missingCore + missingOptional).map { scopeDisplayName(it) }.joinToString(", ")
                    Text(
                        text = stringResource(R.string.scopes_missing_detail, missingNames),
                        style = MaterialTheme.typography.bodyMedium,
                        color = AiVisionColors.AccentGold,
                    )
                    Button(
                        onClick = onRequestScopes,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = AiVisionColors.AccentGold,
                            contentColor = AiVisionColors.OnAccent,
                        ),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 56.dp),
                    ) {
                        val totalMissing = missingCore.size + missingOptional.size
                        Text(
                            text = pluralStringResource(R.plurals.btn_grant_scopes, totalMissing, totalMissing),
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }

                missingOptional.isNotEmpty() -> {
                    val optionalNames = missingOptional.map { scopeDisplayName(it) }.joinToString(", ")
                    Text(
                        text = stringResource(R.string.scopes_optional_missing_detail, optionalNames),
                        style = MaterialTheme.typography.bodyMedium,
                        color = AiVisionColors.AccentCyan,
                    )
                    OutlinedButton(
                        onClick = onRequestScopes,
                        border = BorderStroke(1.5.dp, AiVisionColors.AccentCyan),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 52.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.btn_grant_optional_scopes),
                            color = AiVisionColors.AccentCyan,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }

                else -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = stringResource(R.string.scopes_all_granted),
                            style = MaterialTheme.typography.bodyMedium,
                            color = AiVisionColors.AccentGreen,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(
                            onClick = onRequestScopes,
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.btn_manage_scopes),
                                color = AiVisionColors.AccentCyan,
                            )
                        }
                    }
                }
            }
        }

        if (Build.VERSION.SDK_INT >= 33 && !hasNotifPermission) {
            Text(
                text = stringResource(R.string.notification_permission_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = AiVisionColors.TextSecondary,
            )
            OutlinedButton(
                onClick = onRequestNotifications,
                border = BorderStroke(1.5.dp, AiVisionColors.AccentCyan),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp),
            ) {
                Text(
                    text = stringResource(R.string.btn_allow_notifications),
                    color = AiVisionColors.AccentCyan,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
    }
}

@Composable
private fun LiveSettingsSection(
    settings: AppSettings,
    onSelectMode: (LiveAnalysisMode) -> Unit,
    onIntervalChange: (Float) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionHeading(text = stringResource(R.string.section_live_settings))

        AccessibleCard {
            Text(
                text = stringResource(R.string.live_mode_label),
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
                color = AiVisionColors.TextPrimary,
            )

            AccessibleRadioOption(
                title = stringResource(R.string.live_mode_ocr),
                description = stringResource(R.string.live_mode_ocr_desc),
                selected = settings.liveMode == LiveAnalysisMode.OCR,
                onClick = { onSelectMode(LiveAnalysisMode.OCR) },
            )

            AccessibleRadioOption(
                title = stringResource(R.string.live_mode_hybrid_vlm),
                description = stringResource(R.string.live_mode_hybrid_vlm_desc),
                selected = settings.liveMode == LiveAnalysisMode.HYBRID_VLM,
                onClick = { onSelectMode(LiveAnalysisMode.HYBRID_VLM) },
            )

            AccessibleRadioOption(
                title = stringResource(R.string.live_mode_translate_camera),
                description = stringResource(R.string.live_mode_translate_camera_desc, settings.targetLanguage.nativeName),
                selected = settings.liveMode == LiveAnalysisMode.LIVE_TRANSLATE_CAMERA,
                onClick = { onSelectMode(LiveAnalysisMode.LIVE_TRANSLATE_CAMERA) },
            )

            AccessibleRadioOption(
                title = stringResource(R.string.live_mode_gemini_live),
                description = stringResource(R.string.live_mode_gemini_live_desc),
                selected = settings.liveMode == LiveAnalysisMode.GEMINI_LIVE,
                onClick = { onSelectMode(LiveAnalysisMode.GEMINI_LIVE) },
            )

            AccessibleRadioOption(
                title = stringResource(R.string.live_mode_external_vlm),
                description = stringResource(R.string.live_mode_external_vlm_desc),
                selected = settings.liveMode == LiveAnalysisMode.EXTERNAL_VLM,
                onClick = { onSelectMode(LiveAnalysisMode.EXTERNAL_VLM) },
            )

            HorizontalDivider(color = AiVisionColors.Border)

            val intervalLabel = stringResource(R.string.live_interval_label, settings.liveIntervalSeconds)
            val intervalState = stringResource(R.string.live_interval_state, settings.liveIntervalSeconds)
            val decreaseCd = stringResource(R.string.cd_decrease_interval)
            val increaseCd = stringResource(R.string.cd_increase_interval)

            Text(
                text = intervalLabel,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
                color = AiVisionColors.TextPrimary,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                IconButton(
                    onClick = { onIntervalChange(settings.liveIntervalSeconds - 0.5f) },
                    enabled = settings.liveIntervalSeconds > AppSettings.MIN_LIVE_INTERVAL_SECONDS,
                    modifier = Modifier.minimumInteractiveComponentSize(),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Remove,
                        contentDescription = decreaseCd,
                        tint = AiVisionColors.AccentCyan,
                    )
                }

                Slider(
                    value = settings.liveIntervalSeconds,
                    onValueChange = { raw ->
                        val snapped = (raw * 2f).roundToInt() / 2f
                        onIntervalChange(snapped)
                    },
                    valueRange = AppSettings.MIN_LIVE_INTERVAL_SECONDS..AppSettings.MAX_LIVE_INTERVAL_SECONDS,
                    steps = 12,
                    colors = SliderDefaults.colors(
                        thumbColor = AiVisionColors.AccentGold,
                        activeTrackColor = AiVisionColors.AccentGold,
                        inactiveTrackColor = AiVisionColors.CardElevated,
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .semantics {
                            stateDescription = intervalState
                        },
                )

                IconButton(
                    onClick = { onIntervalChange(settings.liveIntervalSeconds + 0.5f) },
                    enabled = settings.liveIntervalSeconds < AppSettings.MAX_LIVE_INTERVAL_SECONDS,
                    modifier = Modifier.minimumInteractiveComponentSize(),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Add,
                        contentDescription = increaseCd,
                        tint = AiVisionColors.AccentCyan,
                    )
                }
            }
        }
    }
}

@Composable
private fun HandsFreeSettingsSection(
    settings: AppSettings,
    onGesturesToggle: (Boolean) -> Unit,
    onPhotoGestureChange: (GestureTrigger) -> Unit,
    onLiveGestureChange: (GestureTrigger) -> Unit,
    onHoldIntentActionChange: (HoldIntentAction) -> Unit,
    onDefaultPhotoModeChange: (PhotoAnalysisMode) -> Unit,
    onOcrVlmFallbackToggle: (Boolean) -> Unit,
    onPhoneTtsFallbackToggle: (Boolean) -> Unit,
    onAlwaysPhoneTtsToggle: (Boolean) -> Unit,
    onHapticToggle: (Boolean) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionHeading(text = stringResource(R.string.section_hands_free))

        AccessibleCard {
            AccessibleSwitchRow(
                title = stringResource(R.string.toggle_glasses_gestures),
                description = stringResource(R.string.toggle_glasses_gestures_desc),
                checked = settings.glassesGesturesEnabled,
                onCheckedChange = onGesturesToggle,
            )

            if (settings.glassesGesturesEnabled) {
                ChoiceChipRow(
                    label = stringResource(R.string.label_photo_gesture),
                    options = GestureTrigger.photoOptions,
                    selected = settings.photoGesture,
                    optionLabel = { gestureLabel(it) },
                    onSelect = onPhotoGestureChange,
                )

                ChoiceChipRow(
                    label = stringResource(R.string.label_default_photo_mode),
                    options = PhotoAnalysisMode.entries,
                    selected = settings.defaultPhotoMode,
                    optionLabel = { mode ->
                        when (mode) {
                            PhotoAnalysisMode.DESCRIBE_SCENE -> stringResource(R.string.btn_describe_scene)
                            PhotoAnalysisMode.READ_TEXT -> stringResource(R.string.btn_read_text)
                            PhotoAnalysisMode.TRANSLATE_TEXT -> stringResource(R.string.btn_translate_sign)
                        }
                    },
                    onSelect = onDefaultPhotoModeChange,
                )

                ChoiceChipRow(
                    label = stringResource(R.string.label_live_gesture),
                    options = GestureTrigger.liveOptions,
                    selected = settings.liveGesture,
                    optionLabel = { gestureLabel(it) },
                    onSelect = onLiveGestureChange,
                )
            }

            HorizontalDivider(color = AiVisionColors.Border)

            ChoiceChipRow(
                label = stringResource(R.string.label_visor_hold_intent),
                options = HoldIntentAction.entries,
                selected = settings.visorHoldIntentAction,
                optionLabel = { holdIntentActionLabel(it) },
                onSelect = onHoldIntentActionChange,
            )
            Text(
                text = stringResource(R.string.visor_hold_intent_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = AiVisionColors.TextSecondary,
            )

            HorizontalDivider(color = AiVisionColors.Border)

            AccessibleSwitchRow(
                title = stringResource(R.string.toggle_ocr_vlm_fallback),
                description = stringResource(R.string.toggle_ocr_vlm_fallback_desc),
                checked = settings.hdOcrVlmFallback,
                onCheckedChange = onOcrVlmFallbackToggle,
            )

            AccessibleSwitchRow(
                title = stringResource(R.string.toggle_phone_tts_fallback),
                description = stringResource(R.string.toggle_phone_tts_fallback_desc),
                checked = settings.phoneTtsFallback,
                onCheckedChange = onPhoneTtsFallbackToggle,
            )

            AccessibleSwitchRow(
                title = stringResource(R.string.toggle_always_phone_tts),
                description = stringResource(R.string.toggle_always_phone_tts_desc),
                checked = settings.alwaysSpeakOnPhone,
                onCheckedChange = onAlwaysPhoneTtsToggle,
            )

            AccessibleSwitchRow(
                title = stringResource(R.string.toggle_haptic_feedback),
                description = stringResource(R.string.toggle_haptic_feedback_desc),
                checked = settings.hapticFeedback,
                onCheckedChange = onHapticToggle,
            )
        }
    }
}

@Composable
private fun VoiceCommandsCard() {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionHeading(text = stringResource(R.string.section_voice_commands))
        AccessibleCard {
            Text(
                text = stringResource(R.string.voice_commands_intro),
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
                color = AiVisionColors.TextPrimary,
            )
            Text(
                text = stringResource(R.string.voice_cmd_describe),
                style = MaterialTheme.typography.bodyMedium,
                color = AiVisionColors.TextSecondary,
            )
            Text(
                text = stringResource(R.string.voice_cmd_read),
                style = MaterialTheme.typography.bodyMedium,
                color = AiVisionColors.TextSecondary,
            )
            Text(
                text = stringResource(R.string.voice_cmd_translate),
                style = MaterialTheme.typography.bodyMedium,
                color = AiVisionColors.TextSecondary,
            )
            Text(
                text = stringResource(R.string.voice_cmd_recall),
                style = MaterialTheme.typography.bodyMedium,
                color = AiVisionColors.TextSecondary,
            )
            Text(
                text = stringResource(R.string.voice_cmd_gemini_live),
                style = MaterialTheme.typography.bodyMedium,
                color = AiVisionColors.AccentGold,
            )
            Text(
                text = stringResource(R.string.voice_cmd_voice_translate),
                style = MaterialTheme.typography.bodyMedium,
                color = AiVisionColors.TextSecondary,
            )
            Text(
                text = stringResource(R.string.voice_cmd_live_start),
                style = MaterialTheme.typography.bodyMedium,
                color = AiVisionColors.TextSecondary,
            )
            Text(
                text = stringResource(R.string.voice_cmd_live_stop),
                style = MaterialTheme.typography.bodyMedium,
                color = AiVisionColors.TextSecondary,
            )
            Text(
                text = stringResource(R.string.voice_cmd_local_ai),
                style = MaterialTheme.typography.bodyMedium,
                color = AiVisionColors.AccentCyan,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CollapsibleExternalVlmSection(
    settings: AppSettings,
    feedback: ExternalVlmFeedbackState,
    onOverrideToggle: (Boolean) -> Unit,
    onSave: (String, String, String) -> Unit,
    onClearKey: () -> Unit,
    onTestConnection: (String, String) -> Unit,
) {
    var expanded by rememberSaveable { mutableStateOf(settings.useExternalVlmOverride) }
    var urlDraft by rememberSaveable(settings.externalVlmBaseUrl) { mutableStateOf(settings.externalVlmBaseUrl) }
    var modelDraft by rememberSaveable(settings.externalVlmModel) { mutableStateOf(settings.externalVlmModel) }
    var apiKeyDraft by remember { mutableStateOf("") }
    var showApiKey by remember { mutableStateOf(false) }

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
                    text = stringResource(R.string.section_external_vlm),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = AiVisionColors.TextPrimary,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = if (settings.useExternalVlmOverride) {
                        stringResource(R.string.external_vlm_status_on, settings.externalVlmModel)
                    } else {
                        stringResource(R.string.external_vlm_status_off)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (settings.useExternalVlmOverride) AiVisionColors.AccentWarn else AiVisionColors.AccentGreen,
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

            AccessibleSwitchRow(
                title = stringResource(R.string.toggle_external_vlm_override),
                description = stringResource(R.string.toggle_external_vlm_override_desc),
                checked = settings.useExternalVlmOverride,
                onCheckedChange = onOverrideToggle,
            )

            OutlinedTextField(
                value = urlDraft,
                onValueChange = { urlDraft = it },
                label = { Text(stringResource(R.string.field_vlm_url)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                colors = highContrastFieldColors(),
                modifier = Modifier.fillMaxWidth(),
            )

            OutlinedTextField(
                value = modelDraft,
                onValueChange = { modelDraft = it },
                label = { Text(stringResource(R.string.field_vlm_model)) },
                singleLine = true,
                colors = highContrastFieldColors(),
                modifier = Modifier.fillMaxWidth(),
            )

            val externalKeyVisibilityState = stringResource(
                if (showApiKey) R.string.state_key_visible else R.string.state_key_masked,
            )
            OutlinedTextField(
                value = apiKeyDraft,
                onValueChange = { apiKeyDraft = it },
                label = { Text(stringResource(R.string.field_vlm_api_key)) },
                placeholder = {
                    Text(
                        text = stringResource(R.string.field_vlm_api_key_placeholder),
                        color = AiVisionColors.TextSecondary,
                    )
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Password,
                    autoCorrectEnabled = false,
                ),
                visualTransformation = if (showApiKey) {
                    VisualTransformation.None
                } else {
                    PasswordVisualTransformation()
                },
                trailingIcon = {
                    IconButton(
                        onClick = { showApiKey = !showApiKey },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .semantics { stateDescription = externalKeyVisibilityState },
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

            if (settings.hasExternalApiKey) {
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
                        text = stringResource(R.string.api_key_saved_badge),
                        style = MaterialTheme.typography.bodyMedium,
                        color = AiVisionColors.AccentGreen,
                    )
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Button(
                    onClick = {
                        onSave(urlDraft, modelDraft, apiKeyDraft)
                        apiKeyDraft = ""
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AiVisionColors.AccentGold,
                        contentColor = AiVisionColors.OnAccent,
                    ),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.heightIn(min = 52.dp),
                ) {
                    Text(
                        text = stringResource(R.string.btn_save_vlm),
                        fontWeight = FontWeight.Bold,
                    )
                }

                OutlinedButton(
                    onClick = { onTestConnection(urlDraft, apiKeyDraft) },
                    border = BorderStroke(1.5.dp, AiVisionColors.AccentCyan),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.heightIn(min = 52.dp),
                ) {
                    Text(
                        text = stringResource(R.string.btn_test_vlm),
                        color = AiVisionColors.AccentCyan,
                        fontWeight = FontWeight.Bold,
                    )
                }

                if (settings.hasExternalApiKey) {
                    OutlinedButton(
                        onClick = {
                            apiKeyDraft = ""
                            onClearKey()
                        },
                        border = BorderStroke(1.dp, AiVisionColors.AccentDanger),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.heightIn(min = 52.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.btn_clear_api_key),
                            color = AiVisionColors.AccentDanger,
                        )
                    }
                }
            }

            val feedbackText = when (feedback) {
                ExternalVlmFeedbackState.Idle -> null
                ExternalVlmFeedbackState.Saved -> stringResource(R.string.vlm_settings_saved)
                ExternalVlmFeedbackState.KeyCleared -> stringResource(R.string.vlm_key_cleared)
                ExternalVlmFeedbackState.Testing -> stringResource(R.string.vlm_test_running)
                is ExternalVlmFeedbackState.TestReachable -> stringResource(R.string.vlm_test_ok, feedback.httpCode)
                is ExternalVlmFeedbackState.TestFailed -> stringResource(R.string.vlm_test_failed, feedback.reason)
            }
            if (feedbackText != null) {
                val feedbackColor = when (feedback) {
                    is ExternalVlmFeedbackState.TestFailed -> AiVisionColors.AccentDanger
                    ExternalVlmFeedbackState.Testing -> AiVisionColors.AccentCyan
                    else -> AiVisionColors.AccentGreen
                }
                Text(
                    text = feedbackText,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = feedbackColor,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        }
    }
}

@Composable
private fun liveAudioChannelLabel(channel: LiveAudioChannel): String = when (channel) {
    LiveAudioChannel.BLUETOOTH_HFP_CALL -> stringResource(R.string.live_audio_channel_hfp)
    LiveAudioChannel.GLASSES_VDK_TTS -> stringResource(R.string.live_audio_channel_vdk)
    LiveAudioChannel.BLUETOOTH_MEDIA_A2DP -> stringResource(R.string.live_audio_channel_a2dp)
    LiveAudioChannel.PHONE_SPEAKER -> stringResource(R.string.live_audio_channel_speaker)
}

@Composable
private fun sourceLabel(source: AnalysisSource): String = when (source) {
    AnalysisSource.OCR_PHOTO -> stringResource(R.string.source_ocr_photo)
    AnalysisSource.VLM_PHOTO -> stringResource(R.string.source_vlm_photo)
    AnalysisSource.TRANSLATE_PHOTO -> stringResource(R.string.source_translate_photo)
    AnalysisSource.OCR_LIVE -> stringResource(R.string.source_ocr_live)
    AnalysisSource.VLM_LIVE -> stringResource(R.string.source_vlm_live)
    AnalysisSource.TRANSLATE_LIVE -> stringResource(R.string.source_translate_live)
    AnalysisSource.TRANSLATE_VOICE -> stringResource(R.string.source_translate_voice)
    AnalysisSource.LIVE_PHOTO -> stringResource(R.string.source_live_photo)
    AnalysisSource.MEMORY_RECALL -> stringResource(R.string.source_memory_recall)
    AnalysisSource.GEMINI_LIVE -> stringResource(R.string.source_gemini_live)
    AnalysisSource.VOICE_AI -> stringResource(R.string.source_voice_ai)
    AnalysisSource.SYSTEM -> stringResource(R.string.source_system)
}

@Composable
private fun gestureLabel(trigger: GestureTrigger): String = when (trigger) {
    GestureTrigger.TOUCHPAD_TRIPLE_TAP -> stringResource(R.string.gesture_touchpad_triple_tap)
    GestureTrigger.TOUCHPAD_DOUBLE_TAP -> stringResource(R.string.gesture_touchpad_double_tap)
    GestureTrigger.ACTION_BUTTON_PRESS -> stringResource(R.string.gesture_action_button_press)
    GestureTrigger.TOUCHPAD_PALM_HOLD -> stringResource(R.string.gesture_touchpad_palm_hold)
    GestureTrigger.TOUCHPAD_TAP_HOLD -> stringResource(R.string.gesture_touchpad_tap_hold)
    GestureTrigger.ACTION_BUTTON_DOUBLE_PRESS -> stringResource(R.string.gesture_action_double_press)
}

@Composable
private fun holdIntentActionLabel(action: HoldIntentAction): String = when (action) {
    HoldIntentAction.DESCRIBE_SCENE -> stringResource(R.string.hold_intent_describe)
    HoldIntentAction.READ_TEXT -> stringResource(R.string.hold_intent_read)
    HoldIntentAction.TRANSLATE_PHOTO -> stringResource(R.string.hold_intent_translate)
    HoldIntentAction.TOGGLE_LIVE -> stringResource(R.string.hold_intent_toggle_live)
    HoldIntentAction.TOGGLE_GEMINI_LIVE -> stringResource(R.string.hold_intent_toggle_gemini_live)
    HoldIntentAction.OFF -> stringResource(R.string.hold_intent_off)
}

private val TIME_FORMATTER: DateTimeFormatter =
    DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.systemDefault())

private fun formatTime(epochMs: Long): String = TIME_FORMATTER.format(Instant.ofEpochMilli(epochMs))
