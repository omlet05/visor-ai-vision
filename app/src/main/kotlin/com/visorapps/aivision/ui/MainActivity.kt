package com.visorapps.aivision.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.macedonga.visor.kit.RequestScopes
import com.macedonga.visor.kit.Visor
import com.visorapps.aivision.R
import com.visorapps.aivision.domain.VisionRuntimeState
import com.visorapps.aivision.ui.theme.AiVisionColors
import com.visorapps.aivision.ui.theme.AiVisionTheme
import kotlinx.coroutines.launch

private enum class AppTab {
    VISION,
    LOCAL_AI,
}

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        if (savedInstanceState == null) {
            viewModel.ensureServiceRunning()
        }

        setContent {
            AiVisionTheme {
                AiVisionRootScreen(viewModel = viewModel)
            }
        }
    }
}

@Composable
private fun AiVisionRootScreen(viewModel: MainViewModel) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    // Default landing tab = Vision for instant blind/low-vision accessibility!
    var activeTab by rememberSaveable { mutableStateOf(AppTab.VISION) }
    var hasNotifPermission by remember { mutableStateOf(checkNotificationPermission(context)) }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        hasNotifPermission = granted || checkNotificationPermission(context)
        if (hasNotifPermission) {
            viewModel.ensureServiceRunning()
        }
    }

    val importModelLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            viewModel.importModelFromUri(uri)
        }
    }

    val requestScopesLauncher = rememberLauncherForActivityResult(
        contract = RequestScopes(),
    ) { granted ->
        viewModel.onVdkScopesResult(granted)
    }

    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !hasNotifPermission) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasNotifPermission = checkNotificationPermission(context)
                viewModel.refreshAll()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val launchNotifications: () -> Unit = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    val launchScopes: () -> Unit = {
        if (Visor.isInstalled(context)) {
            try {
                requestScopesLauncher.launch(VisionRuntimeState.REQUIRED_SCOPES)
            } catch (_: ActivityNotFoundException) {
                scope.launch {
                    snackbarHostState.showSnackbar(
                        resources.getString(R.string.vdk_status_not_installed),
                    )
                }
            }
        } else {
            scope.launch {
                snackbarHostState.showSnackbar(
                    resources.getString(R.string.vdk_status_not_installed),
                )
            }
        }
    }

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .background(AiVisionColors.Background)
            .safeDrawingPadding(),
        containerColor = AiVisionColors.Background,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        bottomBar = {
            val visionCd = stringResource(R.string.cd_tab_vision)
            val localAiCd = stringResource(R.string.cd_tab_local_ai)
            NavigationBar(
                containerColor = AiVisionColors.Card,
                contentColor = AiVisionColors.TextPrimary,
            ) {
                NavigationBarItem(
                    selected = activeTab == AppTab.VISION,
                    onClick = { activeTab = AppTab.VISION },
                    icon = {
                        Icon(
                            imageVector = Icons.Filled.Visibility,
                            contentDescription = null,
                        )
                    },
                    label = {
                        Text(
                            text = stringResource(R.string.tab_vision),
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    },
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = AiVisionColors.OnAccent,
                        selectedTextColor = AiVisionColors.AccentGold,
                        indicatorColor = AiVisionColors.AccentGold,
                        unselectedIconColor = AiVisionColors.TextSecondary,
                        unselectedTextColor = AiVisionColors.TextSecondary,
                    ),
                    modifier = Modifier
                        .heightIn(min = 56.dp)
                        .semantics { contentDescription = visionCd },
                )

                NavigationBarItem(
                    selected = activeTab == AppTab.LOCAL_AI,
                    onClick = { activeTab = AppTab.LOCAL_AI },
                    icon = {
                        Icon(
                            imageVector = Icons.Filled.Memory,
                            contentDescription = null,
                        )
                    },
                    label = {
                        Text(
                            text = stringResource(R.string.tab_local_ai),
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    },
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = AiVisionColors.OnAccent,
                        selectedTextColor = AiVisionColors.AccentCyan,
                        indicatorColor = AiVisionColors.AccentCyan,
                        unselectedIconColor = AiVisionColors.TextSecondary,
                        unselectedTextColor = AiVisionColors.TextSecondary,
                    ),
                    modifier = Modifier
                        .heightIn(min = 56.dp)
                        .semantics { contentDescription = localAiCd },
                )
            }
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            when (activeTab) {
                AppTab.VISION -> VisionTab(
                    uiState = uiState,
                    hasNotifPermission = hasNotifPermission,
                    onRequestNotifications = launchNotifications,
                    onRequestScopes = launchScopes,
                    onEnableCaptureAudio = viewModel::enableGlassesCaptureAudio,
                    onTestGlassesAudio = viewModel::testGlassesAudio,
                    onTestLiveAudio = viewModel::testLiveAudioChannel,
                    onDescribeScene = viewModel::describeScene,
                    onReadText = viewModel::readText,
                    onTranslatePhoto = viewModel::translatePhoto,
                    onToggleLive = viewModel::toggleLiveVision,
                    onToggleGeminiLive = viewModel::toggleGeminiLive,
                    onStopGeminiLive = viewModel::stopGeminiLive,
                    onToggleVoiceTranslate = viewModel::toggleVoiceTranslate,
                    onTakeLiveHdPhoto = { viewModel.takeLiveHdPhoto() },
                    onSpeakAnnouncement = viewModel::speakAnnouncement,
                    onRecallMemory = viewModel::recallVisualMemory,
                    onClearMemory = viewModel::clearVisualMemory,
                    onSelectLiveMode = viewModel::setLiveMode,
                    onIntervalChange = viewModel::setLiveIntervalSeconds,
                    onAppLanguageChange = viewModel::setAppLanguage,
                    onSpeechOutputRouteChange = viewModel::setSpeechOutputRoute,
                    onLiveAudioChannelChange = viewModel::setLiveAudioChannel,
                    onSmartFrameGatingToggle = viewModel::setSmartFrameGating,
                    onSceneSensitivityChange = viewModel::setSceneSensitivity,
                    onEarconsToggle = viewModel::setEarconsEnabled,
                    onStreamingSpeechToggle = viewModel::setStreamingSentenceSpeech,
                    onAutoPauseToggle = viewModel::setAutoPauseUnwornOrThermal,
                    onTargetLanguageChange = viewModel::setTargetLanguage,
                    onSaveGeminiApiKey = viewModel::saveGeminiLiveApiKey,
                    onClearGeminiApiKey = viewModel::clearGeminiLiveApiKey,
                    onVerifyGeminiApiKey = viewModel::verifyGeminiApiKey,
                    onSelectGeminiDailyBudget = viewModel::setGeminiDailyTokenBudget,
                    onGeminiAutoFallbackBudgetToggle = viewModel::setGeminiAutoFallbackOnBudget,
                    onResetGeminiUsage = viewModel::resetGeminiUsageCounters,
                    onDismissGeminiQuotaError = viewModel::dismissGeminiQuotaError,
                    onSelectGeminiModel = viewModel::setGeminiLiveModel,
                    onSelectGeminiVoice = viewModel::setGeminiLiveVoice,
                    onSelectGeminiPersona = viewModel::setGeminiLivePersona,
                    onGeminiVisionToggle = viewModel::setGeminiLiveEnableVision,
                    onGeminiSearchToggle = viewModel::setGeminiLiveGoogleSearch,
                    onGeminiBargeInToggle = viewModel::setGeminiLiveBargeIn,
                    onGesturesToggle = viewModel::setGlassesGesturesEnabled,
                    onPhotoGestureChange = viewModel::setPhotoGesture,
                    onLiveGestureChange = viewModel::setLiveGesture,
                    onHoldIntentActionChange = viewModel::setVisorHoldIntentAction,
                    onDefaultPhotoModeChange = viewModel::setDefaultPhotoMode,
                    onOcrVlmFallbackToggle = viewModel::setHdOcrVlmFallback,
                    onPhoneTtsFallbackToggle = viewModel::setPhoneTtsFallback,
                    onAlwaysPhoneTtsToggle = viewModel::setAlwaysSpeakOnPhone,
                    onHapticToggle = viewModel::setHapticFeedback,
                    onExternalVlmOverrideToggle = viewModel::setUseExternalVlmOverride,
                    onSaveExternalVlm = viewModel::saveExternalVlmConfig,
                    onClearExternalKey = viewModel::clearExternalApiKey,
                    onTestExternalVlm = viewModel::testExternalVlmConnection,
                )

                AppTab.LOCAL_AI -> LocalAiTab(
                    uiState = uiState,
                    hasNotifPermission = hasNotifPermission,
                    onRequestNotifications = launchNotifications,
                    onStartService = {
                        if (!hasNotifPermission && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            launchNotifications()
                        }
                        viewModel.startService()
                    },
                    onStopService = viewModel::stopService,
                    onCopyUrl = { url ->
                        copyToClipboard(context, url)
                        scope.launch {
                            snackbarHostState.showSnackbar(
                                resources.getString(R.string.server_url_copied, url),
                            )
                        }
                    },
                    onApplyPort = viewModel::updatePort,
                    onSelectPolicy = viewModel::setRoutingPolicy,
                    onRefreshAiCore = viewModel::refreshAiCoreStatus,
                    onDownloadAiCore = viewModel::downloadAiCore,
                    onSelectBackend = viewModel::setPreferredBackend,
                    onImportFileClick = { importModelLauncher.launch(arrayOf("*/*")) },
                    onActivateModel = viewModel::activateModel,
                    onUnloadModel = viewModel::unloadModel,
                    onDeleteModel = viewModel::deleteModel,
                    onDownloadPreset = viewModel::downloadPreset,
                    onDownloadCustomUrl = viewModel::downloadCustomUrl,
                    onCancelTransfer = viewModel::cancelTransfer,
                    onDismissTransferError = viewModel::clearTransferError,
                    onRunQuickTest = viewModel::runQuickTest,
                    onCancelQuickTest = viewModel::cancelQuickTest,
                    onRequestScopes = launchScopes,
                    onConnectVdk = viewModel::connectVdk,
                    onDisconnectVdk = viewModel::disconnectVdk,
                )
            }
        }
    }
}

private fun checkNotificationPermission(context: Context): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
    return ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.POST_NOTIFICATIONS,
    ) == PackageManager.PERMISSION_GRANTED
}

private fun copyToClipboard(context: Context, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText("Visor AI Vision Server URL", text))
}
