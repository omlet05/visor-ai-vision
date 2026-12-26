package com.visorapps.aivision.ui

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.visorapps.aivision.R
import com.visorapps.aivision.domain.ModelPreset
import com.visorapps.aivision.domain.PreferredBackend
import com.visorapps.aivision.domain.RoutingPolicy
import com.visorapps.aivision.ui.components.AiCoreCard
import com.visorapps.aivision.ui.components.LiteRtLmCard
import com.visorapps.aivision.ui.components.QuickTestCard
import com.visorapps.aivision.ui.components.RoutingCard
import com.visorapps.aivision.ui.components.ServerCard
import com.visorapps.aivision.ui.components.VisorVdkCard
import com.visorapps.aivision.ui.theme.AiVisionColors

@Composable
fun LocalAiTab(
    uiState: MainUiState,
    hasNotifPermission: Boolean,
    onRequestNotifications: () -> Unit,
    onStartService: () -> Unit,
    onStopService: () -> Unit,
    onCopyUrl: (String) -> Unit,
    onApplyPort: (Int) -> Boolean,
    onSelectPolicy: (RoutingPolicy) -> Unit,
    onRefreshAiCore: () -> Unit,
    onDownloadAiCore: () -> Unit,
    onSelectBackend: (PreferredBackend) -> Unit,
    onImportFileClick: () -> Unit,
    onActivateModel: (String) -> Unit,
    onUnloadModel: () -> Unit,
    onDeleteModel: (String) -> Unit,
    onDownloadPreset: (ModelPreset, String?) -> Unit,
    onDownloadCustomUrl: (String, String?) -> Unit,
    onCancelTransfer: () -> Unit,
    onDismissTransferError: () -> Unit,
    onRunQuickTest: (String) -> Unit,
    onCancelQuickTest: () -> Unit,
    onRequestScopes: () -> Unit,
    onConnectVdk: () -> Unit,
    onDisconnectVdk: () -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item(key = "local_ai_header") {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = stringResource(R.string.tab_local_ai),
                    style = MaterialTheme.typography.headlineLarge,
                    color = AiVisionColors.TextPrimary,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = stringResource(R.string.app_tagline),
                    color = AiVisionColors.TextSecondary,
                    fontSize = 14.sp,
                )
            }
        }

        if (!hasNotifPermission && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            item(key = "notif_banner") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(AiVisionColors.AccentWarn.copy(alpha = 0.16f))
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = stringResource(R.string.notification_permission_hint),
                        color = AiVisionColors.AccentWarn,
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = onRequestNotifications,
                        modifier = Modifier.heightIn(min = 48.dp),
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

        item(key = "server") {
            ServerCard(
                serverState = uiState.serverState,
                configuredPort = uiState.settings.serverPort,
                onStartService = onStartService,
                onStopService = onStopService,
                onCopyUrl = onCopyUrl,
                onApplyPort = onApplyPort,
            )
        }

        item(key = "routing") {
            RoutingCard(
                policy = uiState.settings.routingPolicy,
                isScreenLocked = uiState.isScreenLocked,
                lastStats = uiState.lastStats,
                onSelectPolicy = onSelectPolicy,
            )
        }

        item(key = "aicore") {
            AiCoreCard(
                aiCoreState = uiState.aiCoreState,
                isScreenLocked = uiState.isScreenLocked,
                onRefresh = onRefreshAiCore,
                onDownload = onDownloadAiCore,
            )
        }

        item(key = "litert") {
            LiteRtLmCard(
                liteRtState = uiState.liteRtState,
                preferredBackend = uiState.settings.preferredBackend,
                installedModels = uiState.installedModels,
                presets = uiState.presets,
                transferState = uiState.transferState,
                onSelectBackend = onSelectBackend,
                onImportFileClick = onImportFileClick,
                onActivateModel = onActivateModel,
                onUnloadModel = onUnloadModel,
                onDeleteModel = onDeleteModel,
                onDownloadPreset = onDownloadPreset,
                onDownloadCustomUrl = onDownloadCustomUrl,
                onCancelTransfer = onCancelTransfer,
                onDismissTransferError = onDismissTransferError,
            )
        }

        item(key = "quick_test") {
            QuickTestCard(
                testState = uiState.quickTest,
                onRunPrompt = onRunQuickTest,
                onCancelPrompt = onCancelQuickTest,
            )
        }

        item(key = "visor_vdk") {
            VisorVdkCard(
                runtime = uiState.runtime,
                onRequestScopes = onRequestScopes,
                onConnect = onConnectVdk,
                onDisconnect = onDisconnectVdk,
            )
        }

        item(key = "bottom_spacer") {
            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}
