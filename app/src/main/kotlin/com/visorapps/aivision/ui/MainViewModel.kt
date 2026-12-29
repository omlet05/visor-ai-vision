package com.visorapps.aivision.ui

import android.app.Application
import android.app.LocaleManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.LocaleList
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.macedonga.visor.kit.Visor
import com.macedonga.visor.kit.protocol.Scope
import com.visorapps.aivision.AiVisionApp
import com.visorapps.aivision.astra.SceneSensitivity
import com.visorapps.aivision.astra.TargetLanguage
import com.visorapps.aivision.domain.AiCoreState
import com.visorapps.aivision.domain.AppLanguage
import com.visorapps.aivision.domain.AppSettings
import com.visorapps.aivision.domain.ChatMessage
import com.visorapps.aivision.domain.ChatRequest
import com.visorapps.aivision.domain.ChatRole
import com.visorapps.aivision.domain.GestureTrigger
import com.visorapps.aivision.domain.HoldIntentAction
import com.visorapps.aivision.domain.InferenceStats
import com.visorapps.aivision.domain.LiteRtState
import com.visorapps.aivision.domain.LiveAnalysisMode
import com.visorapps.aivision.domain.LiveAudioChannel
import com.visorapps.aivision.domain.ModelFileEntry
import com.visorapps.aivision.domain.ModelPreset
import com.visorapps.aivision.domain.PhotoAnalysisMode
import com.visorapps.aivision.domain.PreferredBackend
import com.visorapps.aivision.domain.RoutingPolicy
import com.visorapps.aivision.domain.ServerState
import com.visorapps.aivision.domain.SpeechOutputRoute
import com.visorapps.aivision.domain.TransferState
import com.visorapps.aivision.domain.VisionRuntimeState
import com.visorapps.aivision.domain.VisorConnectionState
import com.visorapps.aivision.live.GeminiLivePersona
import com.visorapps.aivision.live.GeminiProbeResult
import com.visorapps.aivision.live.GeminiQuotaSnapshot
import com.visorapps.aivision.service.AiVisionService
import com.visorapps.aivision.speech.SpeechOut
import com.visorapps.aivision.vision.ConnectionTestResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class QuickTestState(
    val running: Boolean = false,
    val output: String = "",
    val error: String? = null,
)

sealed interface ExternalVlmFeedbackState {
    data object Idle : ExternalVlmFeedbackState
    data object Saved : ExternalVlmFeedbackState
    data object KeyCleared : ExternalVlmFeedbackState
    data object Testing : ExternalVlmFeedbackState
    data class TestReachable(val httpCode: Int) : ExternalVlmFeedbackState
    data class TestFailed(val reason: String) : ExternalVlmFeedbackState
}

sealed interface GeminiKeyFeedbackState {
    data object Idle : GeminiKeyFeedbackState
    data object Saved : GeminiKeyFeedbackState
    data object Cleared : GeminiKeyFeedbackState
}

sealed interface GeminiProbeState {
    data object Idle : GeminiProbeState
    data object Checking : GeminiProbeState
    data class Valid(
        val totalModels: Int,
        val liveModels: List<String>,
        val hasConfiguredModel: Boolean,
        val configuredModel: String,
        val handshakeOk: Boolean,
        val handshakeLatencyMs: Long?,
        val handshakeDetail: String?,
    ) : GeminiProbeState
    data class QuotaExceeded(val detail: String) : GeminiProbeState
    data class InvalidKey(val httpCode: Int) : GeminiProbeState
    data class Error(val reason: String) : GeminiProbeState
}

data class MainUiState(
    val runtime: VisionRuntimeState = VisionRuntimeState(),
    val settings: AppSettings = AppSettings(),
    val serverState: ServerState = ServerState.Stopped,
    val isScreenLocked: Boolean = false,
    val aiCoreState: AiCoreState = AiCoreState.Checking,
    val liteRtState: LiteRtState = LiteRtState.Idle,
    val installedModels: List<ModelFileEntry> = emptyList(),
    val presets: List<ModelPreset> = emptyList(),
    val transferState: TransferState = TransferState.Idle,
    val lastStats: InferenceStats? = null,
    val quickTest: QuickTestState = QuickTestState(),
    val externalVlmFeedback: ExternalVlmFeedbackState = ExternalVlmFeedbackState.Idle,
    val geminiKeyFeedback: GeminiKeyFeedbackState = GeminiKeyFeedbackState.Idle,
    val geminiQuota: GeminiQuotaSnapshot = GeminiQuotaSnapshot(dayKey = "", monthKey = ""),
    val geminiProbeState: GeminiProbeState = GeminiProbeState.Idle,
)

private data class EngineSnapshot(
    val serverState: ServerState,
    val isScreenLocked: Boolean,
    val aiCoreState: AiCoreState,
    val liteRtState: LiteRtState,
    val lastStats: InferenceStats?,
)

private data class CatalogSnapshot(
    val installedModels: List<ModelFileEntry>,
    val transferState: TransferState,
)

private data class UiTransientSnapshot(
    val quickTest: QuickTestState,
    val externalVlmFeedback: ExternalVlmFeedbackState,
    val geminiKeyFeedback: GeminiKeyFeedbackState,
    val geminiQuota: GeminiQuotaSnapshot,
    val geminiProbeState: GeminiProbeState,
)

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val container = (application as AiVisionApp).container
    private val appContext = application.applicationContext

    private val quickTestState = MutableStateFlow(QuickTestState())
    private val externalVlmFeedback = MutableStateFlow<ExternalVlmFeedbackState>(ExternalVlmFeedbackState.Idle)
    private val geminiKeyFeedback = MutableStateFlow<GeminiKeyFeedbackState>(GeminiKeyFeedbackState.Idle)
    private val geminiProbeState = MutableStateFlow<GeminiProbeState>(GeminiProbeState.Idle)
    private var quickTestJob: Job? = null
    private var geminiProbeJob: Job? = null

    private val engineFlow = combine(
        container.openAiLocalServer.state,
        container.hybridRouter.isScreenLocked,
        container.aiCoreEngine.state,
        container.liteRtLmEngine.state,
        container.hybridRouter.lastStats,
    ) { server, locked, aiCore, liteRt, stats ->
        EngineSnapshot(server, locked, aiCore, liteRt, stats)
    }

    private val catalogFlow = combine(
        container.modelManager.installedModels,
        container.modelManager.transferState,
    ) { installed, transfer ->
        CatalogSnapshot(installed, transfer)
    }

    private val transientFlow = combine(
        quickTestState,
        externalVlmFeedback,
        geminiKeyFeedback,
        container.geminiQuotaStore.snapshot,
        geminiProbeState,
    ) { quickTest, extFeedback, geminiFeedback, quota, probe ->
        UiTransientSnapshot(quickTest, extFeedback, geminiFeedback, quota, probe)
    }

    val uiState: StateFlow<MainUiState> = combine(
        container.stateHolder.state,
        container.settingsStore.settings,
        engineFlow,
        catalogFlow,
        transientFlow,
    ) { runtime, settings, engine, catalog, transient ->
        MainUiState(
            runtime = runtime,
            settings = settings,
            serverState = engine.serverState,
            isScreenLocked = engine.isScreenLocked,
            aiCoreState = engine.aiCoreState,
            liteRtState = engine.liteRtState,
            installedModels = catalog.installedModels,
            presets = container.modelManager.presets,
            transferState = catalog.transferState,
            lastStats = engine.lastStats,
            quickTest = transient.quickTest,
            externalVlmFeedback = transient.externalVlmFeedback,
            geminiKeyFeedback = transient.geminiKeyFeedback,
            geminiQuota = transient.geminiQuota,
            geminiProbeState = transient.geminiProbeState,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = MainUiState(
            runtime = container.stateHolder.current,
            settings = container.settingsStore.current,
            presets = container.modelManager.presets,
            geminiQuota = container.geminiQuotaStore.current,
        ),
    )

    init {
        refreshAll()
    }

    fun refreshAll() {
        container.hybridRouter.refreshScreenState()
        container.geminiQuotaStore.refresh()
        val installed = Visor.isInstalled(appContext)
        val btAudioName = SpeechOut.detectConnectedBluetoothOutput(
            appContext.getSystemService(AudioManager::class.java),
        )?.productName?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        container.stateHolder.update { current ->
            current.copy(
                visorInstalled = installed,
                audioOutputDeviceName = btAudioName,
                visorConnection = if (!installed) {
                    VisorConnectionState.MISSING
                } else if (current.visorConnection == VisorConnectionState.MISSING) {
                    VisorConnectionState.DISCONNECTED
                } else {
                    current.visorConnection
                },
            )
        }
        viewModelScope.launch {
            container.aiCoreEngine.checkStatus()
        }
        viewModelScope.launch {
            container.modelManager.refreshInstalledModels()
        }
    }

    // --- Unified Service & Server Lifecycle ---

    fun ensureServiceRunning() {
        AiVisionService.start(appContext, AiVisionService.ACTION_START)
    }

    fun startService() {
        AiVisionService.start(appContext, AiVisionService.ACTION_START)
    }

    fun stopService() {
        AiVisionService.stop(appContext)
    }

    fun updatePort(newPort: Int): Boolean {
        val valid = container.settingsStore.setPort(newPort)
        if (valid && container.openAiLocalServer.isRunning) {
            AiVisionService.start(appContext, AiVisionService.ACTION_RESTART_SERVER)
        }
        return valid
    }

    // --- Vision, Astra Local & Gemini Live Actions ---

    fun describeScene() {
        AiVisionService.start(appContext, AiVisionService.ACTION_DESCRIBE_SCENE)
    }

    fun readText() {
        AiVisionService.start(appContext, AiVisionService.ACTION_READ_TEXT)
    }

    fun translatePhoto() {
        AiVisionService.start(appContext, AiVisionService.ACTION_TRANSLATE_PHOTO)
    }

    fun toggleLiveVision() {
        val runtime = container.stateHolder.current
        val action = if (runtime.isLiveRunning || runtime.isGeminiLiveActive) {
            AiVisionService.ACTION_STOP_LIVE
        } else {
            AiVisionService.ACTION_START_LIVE
        }
        AiVisionService.start(appContext, action)
    }

    fun toggleGeminiLive() {
        AiVisionService.start(appContext, AiVisionService.ACTION_TOGGLE_GEMINI_LIVE)
    }

    fun stopGeminiLive() {
        AiVisionService.start(appContext, AiVisionService.ACTION_STOP_GEMINI_LIVE)
    }

    fun toggleVoiceTranslate() {
        AiVisionService.start(appContext, AiVisionService.ACTION_TOGGLE_VOICE_TRANSLATE)
    }

    fun recallVisualMemory(query: String) {
        AiVisionService.start(appContext, AiVisionService.ACTION_RECALL_MEMORY) { intent ->
            intent.putExtra(AiVisionService.EXTRA_QUERY, query.trim())
        }
    }

    fun clearVisualMemory() {
        AiVisionService.start(appContext, AiVisionService.ACTION_CLEAR_MEMORY)
    }

    fun takeLiveHdPhoto(mode: PhotoAnalysisMode = container.settingsStore.current.defaultPhotoMode) {
        AiVisionService.start(appContext, AiVisionService.ACTION_TAKE_LIVE_PHOTO) { intent ->
            intent.putExtra(AiVisionService.EXTRA_PHOTO_MODE, mode.name)
        }
    }

    fun speakAnnouncement(text: String) {
        if (text.isBlank()) return
        AiVisionService.start(appContext, AiVisionService.ACTION_REPEAT_LAST) { intent ->
            intent.putExtra(AiVisionService.EXTRA_TEXT, text)
        }
    }

    fun enableGlassesCaptureAudio() {
        AiVisionService.start(appContext, AiVisionService.ACTION_ENABLE_CAPTURE_AUDIO)
    }

    fun testGlassesAudio() {
        AiVisionService.start(appContext, AiVisionService.ACTION_TEST_GLASSES_AUDIO)
    }

    fun testLiveAudioChannel() {
        AiVisionService.start(appContext, AiVisionService.ACTION_TEST_LIVE_AUDIO)
    }

    // --- Vision & Astra Local Settings ---

    fun setAppLanguage(language: AppLanguage) {
        container.settingsStore.setAppLanguage(language)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runCatching {
                val localeManager = appContext.getSystemService(LocaleManager::class.java)
                localeManager?.applicationLocales = if (language == AppLanguage.SYSTEM) {
                    LocaleList.getEmptyLocaleList()
                } else {
                    LocaleList.forLanguageTags(language.languageTag)
                }
            }
        }
    }

    fun setLiveMode(mode: LiveAnalysisMode) = container.settingsStore.setLiveMode(mode)
    fun setLiveIntervalSeconds(seconds: Float) = container.settingsStore.setLiveIntervalSeconds(seconds)
    fun setHdOcrVlmFallback(enabled: Boolean) = container.settingsStore.setHdOcrVlmFallback(enabled)
    fun setSpeechOutputRoute(route: SpeechOutputRoute) = container.settingsStore.setSpeechOutputRoute(route)
    fun setLiveAudioChannel(channel: LiveAudioChannel) = container.settingsStore.setLiveAudioChannel(channel)
    fun setPhoneTtsFallback(enabled: Boolean) = container.settingsStore.setPhoneTtsFallback(enabled)
    fun setAlwaysSpeakOnPhone(enabled: Boolean) = container.settingsStore.setAlwaysSpeakOnPhone(enabled)
    fun setHapticFeedback(enabled: Boolean) = container.settingsStore.setHapticFeedback(enabled)
    fun setGlassesGesturesEnabled(enabled: Boolean) = container.settingsStore.setGlassesGesturesEnabled(enabled)
    fun setPhotoGesture(trigger: GestureTrigger) = container.settingsStore.setPhotoGesture(trigger)
    fun setLiveGesture(trigger: GestureTrigger) = container.settingsStore.setLiveGesture(trigger)
    fun setVisorHoldIntentAction(action: HoldIntentAction) = container.settingsStore.setVisorHoldIntentAction(action)
    fun setDefaultPhotoMode(mode: PhotoAnalysisMode) = container.settingsStore.setDefaultPhotoMode(mode)

    fun setSmartFrameGating(enabled: Boolean) = container.settingsStore.setSmartFrameGating(enabled)
    fun setSceneSensitivity(sensitivity: SceneSensitivity) = container.settingsStore.setSceneSensitivity(sensitivity)
    fun setEarconsEnabled(enabled: Boolean) = container.settingsStore.setEarconsEnabled(enabled)
    fun setStreamingSentenceSpeech(enabled: Boolean) = container.settingsStore.setStreamingSentenceSpeech(enabled)
    fun setAutoPauseUnwornOrThermal(enabled: Boolean) = container.settingsStore.setAutoPauseUnwornOrThermal(enabled)
    fun setTargetLanguage(language: TargetLanguage) = container.settingsStore.setTargetLanguage(language)

    // --- Gemini Live Settings ---

    fun setGeminiLiveModel(model: String) = container.settingsStore.setGeminiLiveModel(model)
    fun setGeminiLiveVoice(voiceWireName: String) = container.settingsStore.setGeminiLiveVoice(voiceWireName)
    fun setGeminiLivePersona(persona: GeminiLivePersona) = container.settingsStore.setGeminiLivePersona(persona)
    fun setGeminiLiveEnableVision(enabled: Boolean) = container.settingsStore.setGeminiLiveEnableVision(enabled)
    fun setGeminiLiveGoogleSearch(enabled: Boolean) = container.settingsStore.setGeminiLiveGoogleSearch(enabled)
    fun setGeminiLiveBargeIn(enabled: Boolean) = container.settingsStore.setGeminiLiveBargeIn(enabled)

    fun saveGeminiLiveApiKey(rawKey: String) {
        val clean = rawKey.trim()
        if (clean.isEmpty()) return
        container.settingsStore.setGeminiLiveApiKey(clean)
        geminiKeyFeedback.value = GeminiKeyFeedbackState.Saved
        geminiProbeState.value = GeminiProbeState.Idle
    }

    fun clearGeminiLiveApiKey() {
        geminiProbeJob?.cancel()
        container.settingsStore.clearGeminiLiveApiKey()
        geminiKeyFeedback.value = GeminiKeyFeedbackState.Cleared
        geminiProbeState.value = GeminiProbeState.Idle
    }

    fun verifyGeminiApiKey() {
        geminiProbeJob?.cancel()
        geminiProbeJob = viewModelScope.launch {
            val apiKey = container.settingsStore.loadGeminiLiveApiKey().orEmpty().trim()
            if (apiKey.isEmpty()) {
                geminiProbeState.value = GeminiProbeState.Error("Gemini API key is missing")
                return@launch
            }
            val model = container.settingsStore.current.geminiLiveModel
            geminiProbeState.value = GeminiProbeState.Checking
            when (val result = container.geminiApiProbe.verifyApiKey(apiKey, model)) {
                is GeminiProbeResult.Valid -> {
                    if (result.handshakeOk) {
                        container.geminiQuotaStore.clearQuotaError()
                    }
                    geminiProbeState.value = GeminiProbeState.Valid(
                        totalModels = result.totalModels,
                        liveModels = result.liveModels,
                        hasConfiguredModel = result.hasConfiguredModel,
                        configuredModel = model,
                        handshakeOk = result.handshakeOk,
                        handshakeLatencyMs = result.handshakeLatencyMs,
                        handshakeDetail = result.handshakeDetail,
                    )
                }
                is GeminiProbeResult.QuotaExceeded -> {
                    container.geminiQuotaStore.recordQuotaError(result.detail)
                    geminiProbeState.value = GeminiProbeState.QuotaExceeded(result.detail)
                }
                is GeminiProbeResult.InvalidKey -> {
                    geminiProbeState.value = GeminiProbeState.InvalidKey(result.httpCode)
                }
                is GeminiProbeResult.Error -> {
                    geminiProbeState.value = GeminiProbeState.Error(result.reason)
                }
            }
        }
    }

    fun setGeminiDailyTokenBudget(tokens: Long) {
        container.geminiQuotaStore.setDailyTokenBudget(tokens)
    }

    fun setGeminiAutoFallbackOnBudget(enabled: Boolean) {
        container.geminiQuotaStore.setAutoFallbackOnDailyBudget(enabled)
    }

    fun resetGeminiUsageCounters() {
        container.geminiQuotaStore.resetUsageCounters()
    }

    fun dismissGeminiQuotaError() {
        container.geminiQuotaStore.clearQuotaError()
    }

    // --- Optional External VLM Override ---

    fun setUseExternalVlmOverride(enabled: Boolean) =
        container.settingsStore.setUseExternalVlmOverride(enabled)

    fun saveExternalVlmConfig(baseUrl: String, model: String, newApiKey: String) {
        container.settingsStore.updateExternalVlmConfig(baseUrl, model, newApiKey)
        externalVlmFeedback.value = ExternalVlmFeedbackState.Saved
    }

    fun clearExternalApiKey() {
        container.settingsStore.clearExternalApiKey()
        externalVlmFeedback.value = ExternalVlmFeedbackState.KeyCleared
    }

    fun testExternalVlmConnection(baseUrl: String, pendingApiKey: String) {
        viewModelScope.launch {
            externalVlmFeedback.value = ExternalVlmFeedbackState.Testing
            val keyToUse = pendingApiKey.trim().ifEmpty { container.settingsStore.loadExternalApiKey().orEmpty() }
            val result = container.externalVlmClient.testConnection(
                baseUrl = baseUrl.trim().ifEmpty { AppSettings.DEFAULT_EXTERNAL_VLM_URL },
                apiKey = keyToUse.ifEmpty { null },
            )
            externalVlmFeedback.value = when (result) {
                is ConnectionTestResult.Reachable -> ExternalVlmFeedbackState.TestReachable(result.httpCode)
                is ConnectionTestResult.Failed -> ExternalVlmFeedbackState.TestFailed(result.reason)
            }
        }
    }

    // --- Local AI Routing, AICore & Model Manager ---

    fun setRoutingPolicy(policy: RoutingPolicy) {
        container.settingsStore.setRoutingPolicy(policy)
    }

    fun setPreferredBackend(backend: PreferredBackend) {
        if (container.settingsStore.current.preferredBackend == backend) return
        container.settingsStore.setPreferredBackend(backend)
        viewModelScope.launch {
            container.modelManager.reloadActiveModelWithCurrentBackend()
        }
    }

    fun refreshAiCoreStatus() {
        container.hybridRouter.refreshScreenState()
        viewModelScope.launch {
            container.aiCoreEngine.checkStatus()
        }
    }

    fun downloadAiCore() {
        container.aiCoreEngine.startDownload()
    }

    fun importModelFromUri(uri: Uri) {
        container.modelManager.startImportFromUri(uri)
    }

    fun downloadPreset(preset: ModelPreset, bearerToken: String?) {
        container.modelManager.startDownloadFromUrl(
            url = preset.url,
            preferredFileName = preset.fileName,
            bearerToken = bearerToken,
        )
    }

    fun downloadCustomUrl(url: String, bearerToken: String?) {
        container.modelManager.startDownloadFromUrl(
            url = url,
            preferredFileName = null,
            bearerToken = bearerToken,
        )
    }

    fun cancelTransfer() {
        container.modelManager.cancelActiveTransfer()
    }

    fun clearTransferError() {
        container.modelManager.clearTransferError()
    }

    fun activateModel(fileName: String) {
        viewModelScope.launch {
            container.modelManager.activateModel(fileName)
        }
    }

    fun unloadModel() {
        viewModelScope.launch {
            container.modelManager.unloadActiveModel()
        }
    }

    fun deleteModel(fileName: String) {
        viewModelScope.launch {
            container.modelManager.deleteModel(fileName)
        }
    }

    // --- Quick Test Prompt ---

    fun runQuickTest(prompt: String) {
        val trimmed = prompt.trim()
        if (trimmed.isEmpty()) return
        quickTestJob?.cancel()
        quickTestState.value = QuickTestState(running = true, output = "", error = null)
        quickTestJob = viewModelScope.launch {
            val sb = StringBuilder()
            try {
                container.hybridRouter.streamCompletion(
                    ChatRequest(
                        messages = listOf(ChatMessage(ChatRole.USER, trimmed)),
                        stream = true,
                        maxTokens = 256,
                    ),
                ).collect { chunk ->
                    sb.append(chunk)
                    quickTestState.value = QuickTestState(running = true, output = sb.toString(), error = null)
                }
                quickTestState.value = QuickTestState(running = false, output = sb.toString(), error = null)
            } catch (e: CancellationException) {
                quickTestState.value = QuickTestState(running = false, output = sb.toString(), error = null)
                throw e
            } catch (e: Exception) {
                quickTestState.value = QuickTestState(
                    running = false,
                    output = sb.toString(),
                    error = e.message ?: "Inference failed",
                )
            }
        }
    }

    fun cancelQuickTest() {
        quickTestJob?.cancel()
        quickTestJob = null
        quickTestState.value = quickTestState.value.copy(running = false)
    }

    // --- Visor VDK Connection & Scopes ---

    fun connectVdk() {
        AiVisionService.start(appContext, AiVisionService.ACTION_CONNECT_VDK)
    }

    fun disconnectVdk() {
        AiVisionService.start(appContext, AiVisionService.ACTION_DISCONNECT_VDK)
    }

    fun onVdkScopesResult(granted: Set<Scope>) {
        container.stateHolder.update { it.copy(grantedScopes = granted) }
        AiVisionService.start(appContext, AiVisionService.ACTION_REFRESH_SCOPES)
    }
}
