package com.visorapps.aivision.ui.components

import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.visorapps.aivision.R
import com.visorapps.aivision.astra.SceneSensitivity
import com.visorapps.aivision.astra.TargetLanguage
import com.visorapps.aivision.domain.AppLanguage
import com.visorapps.aivision.domain.AppSettings
import com.visorapps.aivision.domain.LiveAudioChannel
import com.visorapps.aivision.domain.SpeechOutputRoute
import com.visorapps.aivision.ui.theme.AccessibleSwitchRow
import com.visorapps.aivision.ui.theme.AiVisionColors
import com.visorapps.aivision.ui.theme.ChoiceChipRow
import com.visorapps.aivision.ui.theme.MiniTag
import com.visorapps.aivision.ui.theme.SectionCard

@Composable
fun AstraSettingsCard(
    settings: AppSettings,
    smartSkippedFrames: Int,
    onSmartFrameGatingToggle: (Boolean) -> Unit,
    onSceneSensitivityChange: (SceneSensitivity) -> Unit,
    onEarconsToggle: (Boolean) -> Unit,
    onStreamingSpeechToggle: (Boolean) -> Unit,
    onAutoPauseToggle: (Boolean) -> Unit,
    onTargetLanguageChange: (TargetLanguage) -> Unit,
    onAppLanguageChange: (AppLanguage) -> Unit,
    onSpeechOutputRouteChange: (SpeechOutputRoute) -> Unit,
    onLiveAudioChannelChange: (LiveAudioChannel) -> Unit,
) {
    SectionCard(
        title = stringResource(R.string.section_astra_settings),
        trailing = if (smartSkippedFrames > 0) {
            {
                MiniTag(
                    label = pluralStringResource(
                        R.plurals.astra_skipped_frames_badge,
                        smartSkippedFrames,
                        smartSkippedFrames,
                    ),
                    accent = AiVisionColors.AccentGreen,
                )
            }
        } else {
            null
        },
    ) {
        ChoiceChipRow(
            label = stringResource(R.string.label_app_language),
            options = AppLanguage.entries,
            selected = settings.appLanguage,
            optionLabel = { lang ->
                when (lang) {
                    AppLanguage.SYSTEM -> stringResource(R.string.app_language_system)
                    AppLanguage.FRENCH -> stringResource(R.string.app_language_french)
                    AppLanguage.ENGLISH -> stringResource(R.string.app_language_english)
                }
            },
            onSelect = onAppLanguageChange,
        )
        Text(
            text = stringResource(R.string.app_language_desc),
            style = MaterialTheme.typography.bodyMedium,
            color = AiVisionColors.TextSecondary,
        )

        HorizontalDivider(color = AiVisionColors.Border)

        AccessibleSwitchRow(
            title = stringResource(R.string.toggle_smart_frame_gating),
            description = stringResource(R.string.toggle_smart_frame_gating_desc),
            checked = settings.smartFrameGating,
            onCheckedChange = onSmartFrameGatingToggle,
        )

        if (settings.smartFrameGating) {
            ChoiceChipRow(
                label = stringResource(R.string.label_scene_sensitivity),
                options = SceneSensitivity.entries,
                selected = settings.sceneSensitivity,
                optionLabel = { sensitivity ->
                    when (sensitivity) {
                        SceneSensitivity.LOW -> stringResource(R.string.sensitivity_low)
                        SceneSensitivity.MEDIUM -> stringResource(R.string.sensitivity_medium)
                        SceneSensitivity.HIGH -> stringResource(R.string.sensitivity_high)
                    }
                },
                onSelect = onSceneSensitivityChange,
            )
        }

        HorizontalDivider(color = AiVisionColors.Border)

        AccessibleSwitchRow(
            title = stringResource(R.string.toggle_earcons),
            description = stringResource(R.string.toggle_earcons_desc),
            checked = settings.earconsEnabled,
            onCheckedChange = onEarconsToggle,
        )

        AccessibleSwitchRow(
            title = stringResource(R.string.toggle_streaming_speech),
            description = stringResource(R.string.toggle_streaming_speech_desc),
            checked = settings.streamingSentenceSpeech,
            onCheckedChange = onStreamingSpeechToggle,
        )

        AccessibleSwitchRow(
            title = stringResource(R.string.toggle_auto_pause_xr),
            description = stringResource(R.string.toggle_auto_pause_xr_desc),
            checked = settings.autoPauseUnwornOrThermal,
            onCheckedChange = onAutoPauseToggle,
        )

        HorizontalDivider(color = AiVisionColors.Border)

        ChoiceChipRow(
            label = stringResource(R.string.label_target_language),
            options = TargetLanguage.entries,
            selected = settings.targetLanguage,
            optionLabel = { lang -> "${lang.nativeName} (${lang.code.uppercase()})" },
            onSelect = onTargetLanguageChange,
        )

        HorizontalDivider(color = AiVisionColors.Border)

        ChoiceChipRow(
            label = stringResource(R.string.label_speech_output_route),
            options = SpeechOutputRoute.entries,
            selected = settings.speechOutputRoute,
            optionLabel = { route ->
                when (route) {
                    SpeechOutputRoute.AUTO_BLUETOOTH_FIRST -> stringResource(R.string.speech_route_bluetooth_first)
                    SpeechOutputRoute.GLASSES_VDK_FIRST -> stringResource(R.string.speech_route_vdk_first)
                }
            },
            onSelect = onSpeechOutputRouteChange,
        )

        ChoiceChipRow(
            label = stringResource(R.string.label_live_audio_channel),
            options = LiveAudioChannel.entries,
            selected = settings.liveAudioChannel,
            optionLabel = { channel ->
                when (channel) {
                    LiveAudioChannel.BLUETOOTH_HFP_CALL -> stringResource(R.string.live_audio_channel_hfp)
                    LiveAudioChannel.GLASSES_VDK_TTS -> stringResource(R.string.live_audio_channel_vdk)
                    LiveAudioChannel.BLUETOOTH_MEDIA_A2DP -> stringResource(R.string.live_audio_channel_a2dp)
                    LiveAudioChannel.PHONE_SPEAKER -> stringResource(R.string.live_audio_channel_speaker)
                }
            },
            onSelect = onLiveAudioChannelChange,
        )
    }
}
