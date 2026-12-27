package com.visorapps.aivision.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.visorapps.aivision.R
import com.visorapps.aivision.domain.LiteRtState
import com.visorapps.aivision.domain.ModelFileEntry
import com.visorapps.aivision.domain.ModelPreset
import com.visorapps.aivision.domain.PreferredBackend
import com.visorapps.aivision.domain.TransferState
import com.visorapps.aivision.ui.theme.AiVisionColors
import com.visorapps.aivision.ui.theme.MiniTag
import com.visorapps.aivision.ui.theme.SectionCard
import com.visorapps.aivision.ui.theme.StatusPill
import com.visorapps.aivision.ui.theme.highContrastFieldColors
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LiteRtLmCard(
    liteRtState: LiteRtState,
    preferredBackend: PreferredBackend,
    installedModels: List<ModelFileEntry>,
    presets: List<ModelPreset>,
    transferState: TransferState,
    onSelectBackend: (PreferredBackend) -> Unit,
    onImportFileClick: () -> Unit,
    onActivateModel: (String) -> Unit,
    onUnloadModel: () -> Unit,
    onDeleteModel: (String) -> Unit,
    onDownloadPreset: (ModelPreset, String?) -> Unit,
    onDownloadCustomUrl: (String, String?) -> Unit,
    onCancelTransfer: () -> Unit,
    onDismissTransferError: () -> Unit,
) {
    var customUrl by rememberSaveable { mutableStateOf("") }
    // Ephemeral memory only (never saved to SavedStateHandle or disk).
    var bearerToken by remember { mutableStateOf("") }
    var showToken by remember { mutableStateOf(false) }
    var pendingDeleteFile by remember { mutableStateOf<String?>(null) }

    val (statusLabel, statusDot) = when (liteRtState) {
        LiteRtState.Idle -> stringResource(R.string.litert_status_idle) to AiVisionColors.TextFaint
        is LiteRtState.Loading -> stringResource(
            R.string.litert_status_loading,
            liteRtState.modelFileName,
            liteRtState.backendLabel,
        ) to AiVisionColors.AccentWarn
        is LiteRtState.Ready -> stringResource(
            R.string.litert_status_ready,
            liteRtState.modelFileName,
            liteRtState.activeBackend,
        ) to AiVisionColors.AccentGreen
        is LiteRtState.Error -> stringResource(R.string.litert_status_error, liteRtState.message) to AiVisionColors.AccentDanger
    }

    val isTransferActive = transferState is TransferState.Importing || transferState is TransferState.Downloading

    SectionCard(title = stringResource(R.string.litert_card_title)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            StatusPill(
                label = statusLabel,
                dotColor = statusDot,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (liteRtState is LiteRtState.Ready) {
                Spacer(Modifier.width(8.dp))
                TextButton(
                    onClick = onUnloadModel,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.litert_btn_unload), color = AiVisionColors.AccentCyan)
                }
            }
        }

        if (liteRtState is LiteRtState.Loading) {
            LinearProgressIndicator(
                color = AiVisionColors.AccentGold,
                trackColor = AiVisionColors.CardElevated,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = stringResource(R.string.litert_backend_label),
                color = AiVisionColors.TextSecondary,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
            )
            val backends = listOf(
                PreferredBackend.GPU to stringResource(R.string.litert_backend_gpu),
                PreferredBackend.CPU to stringResource(R.string.litert_backend_cpu),
            )
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                backends.forEachIndexed { idx, (backend, label) ->
                    SegmentedButton(
                        selected = preferredBackend == backend,
                        onClick = { onSelectBackend(backend) },
                        shape = SegmentedButtonDefaults.itemShape(idx, backends.size),
                        modifier = Modifier.heightIn(min = 48.dp),
                        label = {
                            Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 13.sp)
                        },
                    )
                }
            }
        }

        Button(
            onClick = onImportFileClick,
            enabled = !isTransferActive,
            colors = ButtonDefaults.buttonColors(
                containerColor = AiVisionColors.AccentCyan,
                contentColor = AiVisionColors.OnAccent,
            ),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp),
        ) {
            Icon(Icons.Filled.FolderOpen, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.litert_btn_import), fontWeight = FontWeight.Bold)
        }

        TransferBanner(
            transferState = transferState,
            onCancel = onCancelTransfer,
            onDismissError = onDismissTransferError,
        )

        HorizontalDivider(color = AiVisionColors.Border)
        Text(
            text = stringResource(R.string.litert_installed_title),
            color = AiVisionColors.TextPrimary,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
        )
        if (installedModels.isEmpty()) {
            Text(
                text = stringResource(R.string.litert_no_models),
                color = AiVisionColors.TextSecondary,
                fontSize = 14.sp,
                lineHeight = 20.sp,
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                installedModels.forEach { entry ->
                    val isLoaded = (liteRtState as? LiteRtState.Ready)?.modelFileName == entry.fileName
                    val isLoading = (liteRtState as? LiteRtState.Loading)?.modelFileName == entry.fileName
                    InstalledModelRow(
                        entry = entry,
                        isLoaded = isLoaded,
                        isLoading = isLoading,
                        onLoad = { onActivateModel(entry.fileName) },
                        onDelete = { pendingDeleteFile = entry.fileName },
                    )
                }
            }
        }

        HorizontalDivider(color = AiVisionColors.Border)
        OutlinedTextField(
            value = bearerToken,
            onValueChange = { bearerToken = it },
            label = { Text(stringResource(R.string.litert_token_hint)) },
            singleLine = true,
            visualTransformation = if (showToken) VisualTransformation.None else PasswordVisualTransformation(),
            trailingIcon = {
                IconButton(
                    onClick = { showToken = !showToken },
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = if (showToken) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                        contentDescription = stringResource(R.string.cd_toggle_token_visibility),
                        tint = AiVisionColors.TextSecondary,
                    )
                }
            },
            colors = highContrastFieldColors(),
            modifier = Modifier.fillMaxWidth(),
        )

        Text(
            text = stringResource(R.string.litert_presets_title),
            color = AiVisionColors.TextPrimary,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
        )
        Text(
            text = stringResource(R.string.litert_astra_recommendation),
            color = AiVisionColors.AccentCyan,
            fontSize = 13.sp,
            lineHeight = 19.sp,
        )
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            presets.forEach { preset ->
                val alreadyInstalled = installedModels.any { it.fileName == preset.fileName }
                PresetModelRow(
                    preset = preset,
                    alreadyInstalled = alreadyInstalled,
                    enabled = !isTransferActive,
                    onDownload = { onDownloadPreset(preset, bearerToken.takeIf { it.isNotBlank() }) },
                )
            }
        }

        HorizontalDivider(color = AiVisionColors.Border)
        Text(
            text = stringResource(R.string.litert_custom_url_title),
            color = AiVisionColors.TextPrimary,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
        )
        OutlinedTextField(
            value = customUrl,
            onValueChange = { customUrl = it },
            label = { Text(stringResource(R.string.litert_custom_url_hint)) },
            singleLine = true,
            colors = highContrastFieldColors(),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedButton(
            onClick = { onDownloadCustomUrl(customUrl, bearerToken.takeIf { it.isNotBlank() }) },
            enabled = !isTransferActive && customUrl.isNotBlank(),
            border = BorderStroke(1.5.dp, AiVisionColors.AccentCyan),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp),
        ) {
            Icon(Icons.Filled.CloudDownload, contentDescription = null, tint = AiVisionColors.AccentCyan, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text(
                text = stringResource(R.string.litert_btn_download),
                color = AiVisionColors.AccentCyan,
                fontWeight = FontWeight.Bold,
            )
        }
    }

    pendingDeleteFile?.let { fileName ->
        AlertDialog(
            onDismissRequest = { pendingDeleteFile = null },
            containerColor = AiVisionColors.Card,
            title = { Text(stringResource(R.string.litert_delete_confirm_title), color = AiVisionColors.TextPrimary) },
            text = { Text(stringResource(R.string.litert_delete_confirm_body, fileName), color = AiVisionColors.TextSecondary) },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingDeleteFile = null
                        onDeleteModel(fileName)
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.litert_confirm_delete), color = AiVisionColors.AccentDanger, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { pendingDeleteFile = null },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.litert_confirm_cancel), color = AiVisionColors.TextPrimary)
                }
            },
        )
    }
}

@Composable
private fun TransferBanner(
    transferState: TransferState,
    onCancel: () -> Unit,
    onDismissError: () -> Unit,
) {
    when (transferState) {
        TransferState.Idle -> Unit
        is TransferState.Importing -> {
            TransferProgressBox(
                title = stringResource(R.string.litert_transfer_importing, transferState.fileName),
                doneBytes = transferState.bytesCopied,
                totalBytes = transferState.totalBytes,
                onCancel = onCancel,
            )
        }
        is TransferState.Downloading -> {
            TransferProgressBox(
                title = stringResource(R.string.litert_transfer_downloading, transferState.fileName),
                doneBytes = transferState.bytesDownloaded,
                totalBytes = transferState.totalBytes,
                onCancel = onCancel,
            )
        }
        is TransferState.Error -> {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(AiVisionColors.AccentDanger.copy(alpha = 0.16f))
                    .padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = stringResource(R.string.litert_transfer_error, transferState.message),
                    color = AiVisionColors.AccentDanger,
                    fontSize = 13.sp,
                    modifier = Modifier.weight(1f),
                )
                IconButton(
                    onClick = onDismissError,
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = stringResource(R.string.litert_btn_cancel),
                        tint = AiVisionColors.AccentDanger,
                    )
                }
            }
        }
    }
}

@Composable
private fun TransferProgressBox(
    title: String,
    doneBytes: Long,
    totalBytes: Long?,
    onCancel: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(AiVisionColors.CardElevated)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = title,
                color = AiVisionColors.TextPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            TextButton(
                onClick = onCancel,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.litert_btn_cancel), color = AiVisionColors.AccentDanger, fontWeight = FontWeight.Bold)
            }
        }

        if (totalBytes != null && totalBytes > 0L) {
            val fraction = (doneBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
            val pct = (fraction * 100f).toInt()
            LinearProgressIndicator(
                progress = { fraction },
                color = AiVisionColors.AccentCyan,
                trackColor = AiVisionColors.Background,
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                text = stringResource(
                    R.string.litert_transfer_progress,
                    formatBytes(doneBytes),
                    formatBytes(totalBytes),
                    pct,
                ),
                color = AiVisionColors.TextSecondary,
                fontSize = 13.sp,
            )
        } else {
            LinearProgressIndicator(
                color = AiVisionColors.AccentCyan,
                trackColor = AiVisionColors.Background,
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                text = stringResource(R.string.litert_transfer_progress_unknown, formatBytes(doneBytes)),
                color = AiVisionColors.TextSecondary,
                fontSize = 13.sp,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun InstalledModelRow(
    entry: ModelFileEntry,
    isLoaded: Boolean,
    isLoading: Boolean,
    onLoad: () -> Unit,
    onDelete: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(AiVisionColors.CardElevated)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = entry.fileName,
                color = AiVisionColors.TextPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                MiniTag(label = formatBytes(entry.sizeBytes), accent = AiVisionColors.TextSecondary)
                if (entry.supportsVision == true) {
                    MiniTag(label = stringResource(R.string.litert_vision_badge), accent = AiVisionColors.AccentCyan)
                } else if (entry.supportsVision == false) {
                    MiniTag(label = stringResource(R.string.litert_text_badge), accent = AiVisionColors.TextSecondary)
                }
            }
        }

        if (isLoaded) {
            MiniTag(label = stringResource(R.string.litert_btn_active), accent = AiVisionColors.AccentGreen)
        } else {
            OutlinedButton(
                onClick = onLoad,
                enabled = !isLoading,
                border = BorderStroke(1.dp, AiVisionColors.AccentCyan),
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.litert_btn_load), color = AiVisionColors.AccentCyan, fontWeight = FontWeight.Bold)
            }
        }

        IconButton(
            onClick = onDelete,
            modifier = Modifier.size(48.dp),
        ) {
            Icon(
                imageVector = Icons.Filled.Delete,
                contentDescription = stringResource(R.string.cd_delete_model, entry.fileName),
                tint = AiVisionColors.AccentDanger,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PresetModelRow(
    preset: ModelPreset,
    alreadyInstalled: Boolean,
    enabled: Boolean,
    onDownload: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(AiVisionColors.Background)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = preset.displayName,
                color = AiVisionColors.TextPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                MiniTag(label = preset.approximateSizeLabel, accent = AiVisionColors.TextSecondary)
                MiniTag(
                    label = stringResource(
                        if (preset.supportsVision) R.string.litert_vision_badge else R.string.litert_text_badge,
                    ),
                    accent = if (preset.supportsVision) AiVisionColors.AccentCyan else AiVisionColors.TextSecondary,
                )
                MiniTag(
                    label = stringResource(
                        if (preset.requiresHfToken) R.string.litert_gated_badge else R.string.litert_public_badge,
                    ),
                    accent = if (preset.requiresHfToken) AiVisionColors.AccentWarn else AiVisionColors.AccentGreen,
                )
            }
        }

        IconButton(
            onClick = onDownload,
            enabled = enabled && !alreadyInstalled,
            modifier = Modifier.size(48.dp),
        ) {
            Icon(
                imageVector = Icons.Filled.CloudDownload,
                contentDescription = stringResource(R.string.cd_download_preset, preset.displayName),
                tint = when {
                    alreadyInstalled -> AiVisionColors.AccentGreen
                    enabled -> AiVisionColors.AccentGold
                    else -> AiVisionColors.TextFaint
                },
            )
        }
    }
}

private fun formatBytes(bytes: Long): String {
    val kb = 1024.0
    val mb = kb * 1024.0
    val gb = mb * 1024.0
    return when {
        bytes >= gb -> String.format(Locale.US, "%.2f GB", bytes / gb)
        bytes >= mb -> String.format(Locale.US, "%.0f MB", bytes / mb)
        bytes >= kb -> String.format(Locale.US, "%.0f KB", bytes / kb)
        else -> "$bytes B"
    }
}
