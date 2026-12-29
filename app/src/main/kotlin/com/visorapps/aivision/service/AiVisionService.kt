package com.visorapps.aivision.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.macedonga.visor.kit.KitException
import com.macedonga.visor.kit.LiveAudioDecoder
import com.macedonga.visor.kit.LiveVideoDecoder
import com.macedonga.visor.kit.Visor
import com.macedonga.visor.kit.VisorState
import com.macedonga.visor.kit.VoiceLaunch
import com.macedonga.visor.kit.protocol.ErrorCode
import com.macedonga.visor.kit.protocol.GlassesInput
import com.macedonga.visor.kit.protocol.GlassesStatus
import com.macedonga.visor.kit.protocol.Link
import com.macedonga.visor.kit.protocol.LiveConfig
import com.macedonga.visor.kit.protocol.LiveQuality
import com.macedonga.visor.kit.protocol.Scope
import com.macedonga.visor.kit.protocol.ThermalLevel
import com.macedonga.visor.kit.protocol.ToolCall
import com.macedonga.visor.kit.protocol.Topics
import com.macedonga.visor.kit.protocol.VoiceRequest
import com.visorapps.aivision.AiVisionApp
import com.visorapps.aivision.AppContainer
import com.visorapps.aivision.R
import com.visorapps.aivision.astra.Earcon
import com.visorapps.aivision.astra.TargetLanguage
import com.visorapps.aivision.astra.VisualMemoryStore
import com.visorapps.aivision.astra.YuvSceneChangeDetector
import com.visorapps.aivision.domain.ActiveOperation
import com.visorapps.aivision.domain.AiCoreState
import com.visorapps.aivision.domain.AnalysisSource
import com.visorapps.aivision.domain.AppSettings
import com.visorapps.aivision.domain.ChatMessage
import com.visorapps.aivision.domain.ChatRequest
import com.visorapps.aivision.domain.ChatRole
import com.visorapps.aivision.domain.GlassesSnapshot
import com.visorapps.aivision.domain.HoldIntentAction
import com.visorapps.aivision.domain.ImageUtils
import com.visorapps.aivision.domain.LiteRtState
import com.visorapps.aivision.domain.LiveAnalysisMode
import com.visorapps.aivision.domain.LiveAudioChannel
import com.visorapps.aivision.domain.PhotoAnalysisMode
import com.visorapps.aivision.domain.ServerState
import com.visorapps.aivision.domain.VisorConnectionState
import com.visorapps.aivision.live.GeminiLiveClient
import com.visorapps.aivision.live.GeminiLiveConfig
import com.visorapps.aivision.live.GeminiLiveState
import com.visorapps.aivision.live.GeminiLiveStats
import com.visorapps.aivision.live.LiveAudioPlayout
import com.visorapps.aivision.speech.SpeechDeduplicator
import com.visorapps.aivision.speech.SpeechOut
import com.visorapps.aivision.ui.MainActivity
import com.visorapps.aivision.vision.CapturedYuvFrame
import com.visorapps.aivision.vision.HdVisionOutcome
import com.visorapps.aivision.vision.VisionPrompts
import com.visorapps.aivision.vision.YuvFrameConverter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Single unified Android 17-safe ForegroundService (`specialUse`: `visor_ai_vision_service`) owning:
 * 1. The loopback OpenAI-compatible HTTP server (`127.0.0.1:8765/v1`), screen lock observer,
 *    AICore checks, and saved `.litertlm` model auto-load.
 * 2. One unified [Visor] VDK connection managing core scopes (`CAMERA`, `INPUTS`, `VOICE`, `STATE`)
 *    plus graceful optional scopes (`MOTION`, `ASSISTANT`, `MICROPHONE`).
 * 3. Astra Local (Smart Frame Gating + Gyro, Episodic Visual Memory, Streaming Speech, Earcons,
 *    Camera & Voice Live Translate, Android XR wear/thermal/battery guardrails) AND
 *    Gemini Live / Astra Cloud full-duplex bidirectional audio+video with automatic Astra Local fallback.
 */
class AiVisionService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private lateinit var container: AppContainer
    private lateinit var speechOut: SpeechOut

    private val deduplicator = SpeechDeduplicator()
    private val sceneChangeDetector = YuvSceneChangeDetector()
    private val visorFlow = MutableStateFlow<Visor?>(null)
    private val liveLifecycleMutex = Mutex()

    private var connectionJob: Job? = null
    private var streamSupervisorJob: Job? = null
    @Volatile
    private var bootstrapJob: Job? = null
    @Volatile
    private var notificationObserverJob: Job? = null
    @Volatile
    private var earconSettingsJob: Job? = null
    @Volatile
    private var memoryObserverJob: Job? = null
    @Volatile
    private var liveJob: Job? = null
    @Volatile
    private var geminiLiveJob: Job? = null
    @Volatile
    private var voiceTranslateJob: Job? = null
    @Volatile
    private var fallbackJob: Job? = null
    private var receiverRegistered = false
    private var tapAndHoldReceiverRegistered = false
    private var audioDeviceCallbackRegistered = false
    private var audioManager: AudioManager? = null

    private val audioDeviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            refreshAudioOutputRouteState()
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            refreshAudioOutputRouteState()
        }
    }
    private val initialized = AtomicBoolean(false)
    private val stopping = AtomicBoolean(false)

    private val activeGeminiClient = AtomicReference<GeminiLiveClient?>(null)

    private val captureInFlight = AtomicBoolean(false)
    private val liveAnalysisInFlight = AtomicBoolean(false)
    private val liveStoppedByUser = AtomicBoolean(false)
    private val liveVlmFallbackNotified = AtomicBoolean(false)
    private val geminiStoppedByUser = AtomicBoolean(false)
    private val geminiFrameEncodingInFlight = AtomicBoolean(false)
    private val lastGeminiVideoEncodeMs = AtomicLong(0L)
    private val lastPhotoGestureMs = AtomicLong(0L)
    private val lastLiveGestureMs = AtomicLong(0L)
    private val lastHoldIntentMs = AtomicLong(0L)

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            container.hybridRouter.refreshScreenState()
        }
    }

    private val tapAndHoldReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (stopping.get()) return
            if (intent.action != VISOR_TAP_AND_HOLD_ACTION) return
            handleVisorTapAndHoldBroadcast()
        }
    }

    override fun onCreate() {
        super.onCreate()
        container = (application as AiVisionApp).container
        speechOut = SpeechOut(this, container.communicationAudioRouter)
        audioManager = getSystemService(AudioManager::class.java)
        createNotificationChannel()
    }

    private fun ensureServiceStarted() {
        if (stopping.get() || !initialized.compareAndSet(false, true)) return

        registerScreenReceiver()
        registerTapAndHoldReceiver()
        registerAudioDeviceCallback()
        refreshAudioOutputRouteState()
        container.stateHolder.update { it.copy(isServiceRunning = true) }

        // Preload earcons off the main thread and keep enable state synced with settings.
        serviceScope.launch(Dispatchers.IO) {
            if (stopping.get()) return@launch
            container.earconPlayer.isEnabled = container.settingsStore.current.earconsEnabled
            container.earconPlayer.preloadAll()
        }
        earconSettingsJob?.cancel()
        earconSettingsJob = serviceScope.launch {
            container.settingsStore.settings.collect { settings ->
                container.earconPlayer.isEnabled = settings.earconsEnabled
            }
        }

        // Mirror VisualMemoryStore entries reactively into VisionRuntimeState.
        memoryObserverJob?.cancel()
        memoryObserverJob = serviceScope.launch {
            container.visualMemoryStore.entries.collect { entries ->
                container.stateHolder.update {
                    it.copy(
                        memoryCount = entries.size,
                        recentMemories = entries.take(5),
                    )
                }
            }
        }

        // Keep the single persistent notification synchronized with server, model, and live states.
        notificationObserverJob?.cancel()
        notificationObserverJob = serviceScope.launch {
            combine(
                container.openAiLocalServer.state,
                container.liteRtLmEngine.state,
                container.stateHolder.state,
                container.settingsStore.settings,
            ) { server, liteRt, runtime, settings ->
                NotificationSnapshot(
                    serverState = server,
                    liteRtState = liteRt,
                    isLiveRunning = runtime.isLiveRunning,
                    isGeminiLiveActive = runtime.isGeminiLiveActive,
                    voiceTranslateActive = runtime.voiceTranslateActive,
                    isBusyCapture = runtime.isBusyCapture,
                    liveMode = settings.liveMode,
                )
            }
                .distinctUntilChanged()
                .collect {
                    if (!stopping.get()) {
                        updateNotification()
                    }
                }
        }

        bootstrapLocalAiEngines()
        if (container.settingsStore.current.vdkAutoConnect) {
            startVisorConnectionLoop()
        } else {
            refreshVisorInstalledState()
        }
    }

    private fun stopServiceCleanly(startId: Int? = null) {
        stopping.set(true)
        initialized.set(false)
        bootstrapJob?.cancel()
        bootstrapJob = null
        notificationObserverJob?.cancel()
        notificationObserverJob = null
        earconSettingsJob?.cancel()
        earconSettingsJob = null
        memoryObserverJob?.cancel()
        memoryObserverJob = null
        unregisterScreenReceiver()
        unregisterTapAndHoldReceiver()
        unregisterAudioDeviceCallback()
        runCatching { stopAllLiveModesImmediate() }
        runCatching { disconnectVisorInternal() }
        runCatching { container.communicationAudioRouter.releaseAll() }
        container.stopOpenAiServerAsync()
        runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
        runCatching { getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID) }
        container.stateHolder.update {
            it.copy(
                isServiceRunning = false,
                isLiveRunning = false,
                voiceTranslateActive = false,
                visorAssistantListening = false,
                visorAssistantListeningStart = null,
                supportsListeningTopic = false,
                geminiLiveState = GeminiLiveState.Idle,
                activeOperation = ActiveOperation.IDLE,
                visorConnection = VisorConnectionState.DISCONNECTED,
            )
        }
        if (startId != null) {
            stopSelf(startId)
        } else {
            stopSelf()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP_SERVICE) {
            stopServiceCleanly(startId)
            return START_NOT_STICKY
        }

        stopping.set(false)
        promoteToForeground()
        ensureServiceStarted()

        when (intent?.action) {
            ACTION_START, null -> {
                bootstrapLocalAiEngines()
                if (container.settingsStore.current.vdkAutoConnect && connectionJob?.isActive != true) {
                    startVisorConnectionLoop()
                }
            }

            ACTION_RESTART_SERVER -> {
                serviceScope.launch {
                    val port = container.settingsStore.current.serverPort
                    container.openAiLocalServer.stop()
                    container.openAiLocalServer.start(port)
                }
            }

            ACTION_CONNECT_VDK -> {
                container.settingsStore.setVdkAutoConnect(true)
                if (connectionJob?.isActive != true) {
                    startVisorConnectionLoop()
                }
            }

            ACTION_DISCONNECT_VDK -> {
                container.settingsStore.setVdkAutoConnect(false)
                serviceScope.launch(Dispatchers.IO) {
                    stopAllLiveModesSuspend()
                    disconnectVisorInternal()
                }
            }

            ACTION_DESCRIBE_SCENE -> {
                serviceScope.launch { captureAndAnalyze(PhotoAnalysisMode.DESCRIBE_SCENE) }
            }

            ACTION_READ_TEXT -> {
                serviceScope.launch { captureAndAnalyze(PhotoAnalysisMode.READ_TEXT) }
            }

            ACTION_TRANSLATE_PHOTO -> {
                serviceScope.launch { captureAndAnalyze(PhotoAnalysisMode.TRANSLATE_TEXT) }
            }

            ACTION_START_LIVE -> {
                serviceScope.launch {
                    if (container.settingsStore.current.liveMode == LiveAnalysisMode.GEMINI_LIVE) {
                        startGeminiLive()
                    } else {
                        startLiveVision()
                    }
                }
            }

            ACTION_STOP_LIVE -> {
                serviceScope.launch { stopAllLiveWithAnnouncement() }
            }

            ACTION_TOGGLE_LIVE -> {
                serviceScope.launch { toggleLiveVision() }
            }

            ACTION_START_GEMINI_LIVE -> {
                serviceScope.launch { startGeminiLive() }
            }

            ACTION_STOP_GEMINI_LIVE -> {
                serviceScope.launch { stopGeminiLive(announce = true) }
            }

            ACTION_TOGGLE_GEMINI_LIVE -> {
                serviceScope.launch { toggleGeminiLive() }
            }

            ACTION_START_VOICE_TRANSLATE -> {
                serviceScope.launch { startVoiceLiveTranslate() }
            }

            ACTION_STOP_VOICE_TRANSLATE -> {
                serviceScope.launch { stopVoiceLiveTranslate(announce = true) }
            }

            ACTION_TOGGLE_VOICE_TRANSLATE -> {
                serviceScope.launch { toggleVoiceLiveTranslate() }
            }

            ACTION_RECALL_MEMORY -> {
                val query = intent.getStringExtra(EXTRA_QUERY).orEmpty()
                serviceScope.launch { recallVisualMemory(query, voiceRequest = null) }
            }

            ACTION_CLEAR_MEMORY -> {
                container.visualMemoryStore.clear()
            }

            ACTION_TAKE_LIVE_PHOTO -> {
                val modeName = intent.getStringExtra(EXTRA_PHOTO_MODE)
                val mode = PhotoAnalysisMode.entries.firstOrNull { it.name == modeName }
                    ?: container.settingsStore.current.defaultPhotoMode
                serviceScope.launch { captureAndAnalyze(mode) }
            }

            ACTION_REPEAT_LAST -> {
                val text = intent.getStringExtra(EXTRA_TEXT)
                    ?: container.stateHolder.current.lastAnnouncement
                if (text.isNotBlank() && !isGeminiLiveSessionActive()) {
                    serviceScope.launch {
                        speechOut.speak(visorFlow.value, text, container.settingsStore.current)
                    }
                }
            }

            ACTION_REFRESH_SCOPES -> {
                refreshAudioOutputRouteState()
                serviceScope.launch {
                    if (visorFlow.value == null && Visor.isInstalled(this@AiVisionService)) {
                        container.settingsStore.setVdkAutoConnect(true)
                        if (connectionJob?.isActive != true) startVisorConnectionLoop()
                    } else {
                        refreshScopesOnceAfterUserConsent()
                    }
                }
            }

            ACTION_ENABLE_CAPTURE_AUDIO -> {
                serviceScope.launch { handleEnableCaptureAudioAction() }
            }

            ACTION_TEST_GLASSES_AUDIO -> {
                serviceScope.launch { handleTestGlassesAudioAction() }
            }

            ACTION_TEST_LIVE_AUDIO -> {
                serviceScope.launch { handleTestLiveAudioAction() }
            }

            ACTION_HANDLE_VOICE_REQUEST -> {
                val rawJson = intent.getStringExtra(VoiceLaunch.EXTRA_REQUEST)
                val request = rawJson?.let {
                    VoiceLaunch.request(
                        Intent(VoiceLaunch.ACTION).putExtra(VoiceLaunch.EXTRA_REQUEST, it),
                    )
                }
                if (request != null) {
                    serviceScope.launch { handleExternalVoiceRequest(request) }
                }
            }
        }

        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        stopping.set(true)
        initialized.set(false)
        bootstrapJob?.cancel()
        bootstrapJob = null
        notificationObserverJob?.cancel()
        notificationObserverJob = null
        earconSettingsJob?.cancel()
        earconSettingsJob = null
        memoryObserverJob?.cancel()
        memoryObserverJob = null
        unregisterScreenReceiver()
        unregisterTapAndHoldReceiver()
        unregisterAudioDeviceCallback()
        runCatching { stopAllLiveModesImmediate() }
        runCatching { disconnectVisorInternal() }
        runCatching { container.communicationAudioRouter.releaseAll() }
        runCatching { container.earconPlayer.releaseTracks() }
        container.stopOpenAiServerAsync()
        runCatching { speechOut.close() }
        serviceScope.cancel()
        runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
        runCatching { getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID) }
        container.stateHolder.update {
            it.copy(
                isServiceRunning = false,
                isLiveRunning = false,
                voiceTranslateActive = false,
                visorAssistantListening = false,
                visorAssistantListeningStart = null,
                supportsListeningTopic = false,
                geminiLiveState = GeminiLiveState.Idle,
                activeOperation = ActiveOperation.IDLE,
                visorConnection = VisorConnectionState.DISCONNECTED,
            )
        }
        super.onDestroy()
    }

    // -------------------------------------------------------------------------
    // Local AI server & engine bootstrap
    // -------------------------------------------------------------------------

    private fun bootstrapLocalAiEngines() {
        if (stopping.get()) return
        if (bootstrapJob?.isActive == true) return
        bootstrapJob = serviceScope.launch {
            if (stopping.get()) return@launch
            launch {
                if (!stopping.get() && !container.openAiLocalServer.isRunning) {
                    container.openAiLocalServer.start(container.settingsStore.current.serverPort)
                }
            }
            launch {
                if (stopping.get()) return@launch
                container.hybridRouter.refreshScreenState()
                container.aiCoreEngine.checkStatus()
            }
            launch {
                if (stopping.get()) return@launch
                container.modelManager.autoLoadSavedModel()
            }
        }
    }

    // -------------------------------------------------------------------------
    // Single Visor VDK connection & streams (Core + Optional Scopes)
    // -------------------------------------------------------------------------

    private fun refreshVisorInstalledState() {
        val installed = Visor.isInstalled(this)
        container.stateHolder.update {
            it.copy(
                visorInstalled = installed,
                visorConnection = if (installed) VisorConnectionState.DISCONNECTED else VisorConnectionState.MISSING,
            )
        }
    }

    private fun disconnectVisorInternal() {
        streamSupervisorJob?.cancel()
        streamSupervisorJob = null
        connectionJob?.cancel()
        connectionJob = null
        visorFlow.getAndUpdate { null }?.close()
        val installed = Visor.isInstalled(this)
        container.stateHolder.update {
            it.copy(
                visorInstalled = installed,
                visorConnection = if (installed) VisorConnectionState.DISCONNECTED else VisorConnectionState.MISSING,
                glasses = null,
                visorAssistantListening = false,
                visorAssistantListeningStart = null,
                supportsListeningTopic = false,
            )
        }
    }

    private fun startVisorConnectionLoop() {
        connectionJob?.cancel()
        connectionJob = serviceScope.launch {
            var backoffMs = INITIAL_RECONNECT_MS
            while (isActive) {
                if (!Visor.isInstalled(this@AiVisionService)) {
                    container.stateHolder.update {
                        it.copy(
                            visorInstalled = false,
                            visorConnection = VisorConnectionState.MISSING,
                            visorVersion = null,
                            glasses = null,
                            grantedScopes = emptySet(),
                        )
                    }
                    delay(VISOR_MISSING_POLL_MS)
                    continue
                }

                container.stateHolder.update {
                    it.copy(
                        visorInstalled = true,
                        visorConnection = VisorConnectionState.CONNECTING,
                        connectionError = null,
                    )
                }

                val visor = try {
                    Visor.connect(this@AiVisionService)
                } catch (e: KitException) {
                    Log.w(TAG, "Visor connect failed: ${e.code}")
                    container.stateHolder.update {
                        it.copy(
                            visorConnection = if (e.code == ErrorCode.VISOR_MISSING) {
                                VisorConnectionState.MISSING
                            } else {
                                VisorConnectionState.ERROR
                            },
                            connectionError = e.code.id,
                        )
                    }
                    delay(backoffMs)
                    backoffMs = (backoffMs * 2).coerceAtMost(MAX_RECONNECT_MS)
                    continue
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Visor connect unexpected error: ${e.javaClass.simpleName}")
                    container.stateHolder.update {
                        it.copy(
                            visorConnection = VisorConnectionState.ERROR,
                            connectionError = e.javaClass.simpleName,
                        )
                    }
                    delay(backoffMs)
                    backoffMs = (backoffMs * 2).coerceAtMost(MAX_RECONNECT_MS)
                    continue
                }

                backoffMs = INITIAL_RECONNECT_MS
                visorFlow.value = visor
                var lastAppliedOpenKey: OpenSessionKey? = null

                try {
                    // INVARIANT: Never call visor.scopes() inside visor.state.collect!
                    // VisorState.Open is a regular class; KitClient.hello() pushes a new instance.
                    // Always read welcome.granted & welcome.topics directly and deduplicate by
                    // (visorVersion, granted, topics).
                    visor.state.collect { state ->
                        when (state) {
                            is VisorState.Open -> {
                                val scopes = state.welcome.granted.toSet()
                                val topics = state.welcome.topics.toSet()
                                val openKey = OpenSessionKey(state.welcome.visor, scopes, topics)
                                if (openKey == lastAppliedOpenKey &&
                                    container.stateHolder.current.visorConnection == VisorConnectionState.CONNECTED
                                ) {
                                    return@collect
                                }
                                val streamsChanged = lastAppliedOpenKey == null ||
                                    lastAppliedOpenKey?.granted != scopes ||
                                    lastAppliedOpenKey?.topics != topics
                                lastAppliedOpenKey = openKey
                                val supportsListening = Topics.ASSISTANT_LISTENING.name in topics
                                refreshAudioOutputRouteState()
                                container.stateHolder.update {
                                    it.copy(
                                        visorInstalled = true,
                                        visorConnection = VisorConnectionState.CONNECTED,
                                        visorVersion = state.welcome.visor,
                                        grantedScopes = scopes,
                                        supportsListeningTopic = supportsListening,
                                        connectionError = null,
                                    )
                                }
                                if (streamsChanged) {
                                    startActiveStreams(visor, scopes, topics)
                                }
                            }

                            is VisorState.Connecting -> {
                                container.stateHolder.update {
                                    it.copy(visorConnection = VisorConnectionState.CONNECTING)
                                }
                            }

                            is VisorState.Closed -> {
                                container.stateHolder.update {
                                    it.copy(
                                        visorConnection = VisorConnectionState.DISCONNECTED,
                                        visorAssistantListening = false,
                                        visorAssistantListeningStart = null,
                                        supportsListeningTopic = false,
                                        connectionError = state.error?.code?.id,
                                    )
                                }
                                throw SessionClosedSignal()
                            }
                        }
                    }
                } catch (_: SessionClosedSignal) {
                    // Reconnect cleanly after backoff.
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Visor session monitor ended: ${e.javaClass.simpleName}")
                } finally {
                    streamSupervisorJob?.cancel()
                    stopAllLiveModesImmediate()
                    if (visorFlow.value === visor) {
                        visorFlow.value = null
                    }
                    runCatching { visor.close() }
                }

                delay(backoffMs)
                backoffMs = (backoffMs * 2).coerceAtMost(MAX_RECONNECT_MS)
            }
        }
    }

    /**
     * Triggered ONCE after an explicit user [com.macedonga.visor.kit.RequestScopes] callback.
     * `visor.scopes()` invokes `KitClient.hello()`, which pushes the updated Welcome into
     * `visor.state` once; our deduplicated collector restarts streams ONLY if scopes changed.
     */
    private suspend fun refreshScopesOnceAfterUserConsent(targetVisor: Visor? = visorFlow.value) {
        val visor = targetVisor ?: return
        val granted = runCatching { visor.scopes() }.getOrElse { return }
        container.stateHolder.update { it.copy(grantedScopes = granted) }
    }

    private fun startActiveStreams(visor: Visor, granted: Set<Scope>, topics: Set<String>) {
        streamSupervisorJob?.cancel()
        streamSupervisorJob = serviceScope.launch {
            if (Scope.STATE in granted) {
                launch { collectGlassesStatus(visor) }
            }
            if (Scope.INPUTS in granted) {
                launch { collectGlassesInputs(visor) }
            }
            if (Scope.VOICE in granted) {
                launch { collectVoiceRequests(visor) }
            }
            // Optional Astra Local gyro stream (gracefully skipped if Scope.MOTION not granted).
            if (Scope.MOTION in granted) {
                launch { collectGlassesMotion(visor) }
            }
            // Optional Visor Assistant tool bridge (gracefully skipped if Scope.ASSISTANT not granted).
            if (Scope.ASSISTANT in granted) {
                launch { collectAssistantTools(visor) }
            }
            // Optional Visor 4.3.0+ assistant.listening stream (gracefully skipped on Visor < 4.3.0
            // when Topics.ASSISTANT_LISTENING is absent or Scope.LISTENING is not granted).
            if (Scope.LISTENING in granted && Topics.ASSISTANT_LISTENING.name in topics) {
                launch { collectAssistantListening(visor) }
            } else {
                container.stateHolder.update {
                    it.copy(visorAssistantListening = false, visorAssistantListeningStart = null)
                }
            }
            // Optional Glasses Settings (music_concurrency_enabled / audio_playback_during_capture_enabled).
            if (Scope.SETTINGS in granted) {
                launch { readGlassesCaptureAudioState(visor) }
                launch { collectGlassesCaptureAudioChanges(visor) }
            } else {
                container.stateHolder.update { it.copy(glassesCaptureAudioEnabled = null) }
            }
        }
    }

    private suspend fun collectAssistantListening(visor: Visor) {
        val tracker = AssistantListeningTracker()
        try {
            visor.assistant.listening
                .catch { e ->
                    Log.w(TAG, "assistant.listening stream ended: ${(e as? KitException)?.code ?: e.javaClass.simpleName}")
                }
                .collect { event ->
                    val update = tracker.onEvent(
                        id = event.id,
                        open = event.open,
                        startId = event.start.id,
                    )
                    container.stateHolder.update {
                        it.copy(
                            visorAssistantListening = update.isListening,
                            visorAssistantListeningStart = update.activeStartId,
                        )
                    }
                    if (update.shouldStopSpeech) {
                        speechOut.stop()
                    }
                    if (update.shouldStopCompetingLive) {
                        Log.i(
                            TAG,
                            "Visor native Live AI listening started (id=${event.id}); pausing competing live modes",
                        )
                        serviceScope.launch { stopAllLiveModesSuspend() }
                    }
                }
        } finally {
            tracker.reset()
            container.stateHolder.update {
                it.copy(visorAssistantListening = false, visorAssistantListeningStart = null)
            }
        }
    }

    private fun registerAudioDeviceCallback() {
        if (audioDeviceCallbackRegistered) return
        runCatching {
            audioManager?.registerAudioDeviceCallback(audioDeviceCallback, null)
            audioDeviceCallbackRegistered = true
        }
    }

    private fun unregisterAudioDeviceCallback() {
        if (!audioDeviceCallbackRegistered) return
        runCatching { audioManager?.unregisterAudioDeviceCallback(audioDeviceCallback) }
        audioDeviceCallbackRegistered = false
    }

    private fun refreshAudioOutputRouteState() {
        val btName = speechOut.activeBluetoothDeviceName()
        container.stateHolder.update { it.copy(audioOutputDeviceName = btName) }
    }

    private suspend fun readGlassesCaptureAudioState(visor: Visor): Boolean? {
        if (Scope.SETTINGS !in container.stateHolder.current.grantedScopes) {
            container.stateHolder.update { it.copy(glassesCaptureAudioEnabled = null) }
            return null
        }
        val music = runCatching { visor.settings.get(KEY_MUSIC_CONCURRENCY) }.getOrNull()
        val playback = runCatching { visor.settings.get(KEY_AUDIO_PLAYBACK_DURING_CAPTURE) }.getOrNull()
        val musicVal = music?.value?.let { it.equals("true", ignoreCase = true) }
        val playbackVal = playback?.value?.let { it.equals("true", ignoreCase = true) }
        val effective = when {
            musicVal != null && playbackVal != null -> musicVal && playbackVal
            musicVal != null -> musicVal
            playbackVal != null -> playbackVal
            else -> null
        }
        container.stateHolder.update { it.copy(glassesCaptureAudioEnabled = effective) }
        return effective
    }

    private suspend fun collectGlassesCaptureAudioChanges(visor: Visor) {
        visor.settings.changes(CAPTURE_AUDIO_SETTING_KEYS)
            .catch { e ->
                Log.w(TAG, "settings.changes stream ended: ${(e as? KitException)?.code ?: e.javaClass.simpleName}")
            }
            .collect {
                readGlassesCaptureAudioState(visor)
            }
    }

    private enum class CaptureAudioResult {
        ENABLED,
        NOT_CONNECTED,
        READ_ONLY,
        FAILED,
    }

    /**
     * Meta smart glasses mute Bluetooth A2DP during live video unless `music_concurrency_enabled`
     * / `audio_playback_during_capture_enabled` are true. When [Scope.SETTINGS] is granted, checks
     * and enables both writable settings so Live Vision and Gemini Live remain audible in glasses.
     */
    private suspend fun ensureGlassesCaptureAudioAllowed(visor: Visor): CaptureAudioResult {
        if (Scope.SETTINGS !in container.stateHolder.current.grantedScopes) {
            container.stateHolder.update { it.copy(glassesCaptureAudioEnabled = null) }
            return CaptureAudioResult.FAILED
        }
        var sawNotConnected = false
        var sawAnySetting = false
        var sawWritableSetting = false
        var sawWriteError = false

        for (key in CAPTURE_AUDIO_SETTING_KEYS) {
            val current = try {
                visor.settings.get(key)
            } catch (e: CancellationException) {
                throw e
            } catch (e: KitException) {
                if (e.code == ErrorCode.NOT_CONNECTED) sawNotConnected = true
                Log.w(TAG, "settings.get($key) failed: code=${e.code.id}, reason=${e.reason}")
                null
            } catch (e: Exception) {
                Log.w(TAG, "settings.get($key) failed: ${e.javaClass.simpleName}")
                null
            } ?: continue

            sawAnySetting = true
            val isTrue = current.value?.equals("true", ignoreCase = true) == true
            if (current.writable) {
                sawWritableSetting = true
            }
            if (!isTrue && current.writable) {
                try {
                    visor.settings.set(key, true)
                    Log.i(TAG, "Enabled glasses setting $key=true for live audio concurrency")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: KitException) {
                    if (e.code == ErrorCode.NOT_CONNECTED) sawNotConnected = true
                    sawWriteError = true
                    Log.w(TAG, "settings.set($key, true) failed: code=${e.code.id}, reason=${e.reason}")
                } catch (e: Exception) {
                    sawWriteError = true
                    Log.w(TAG, "settings.set($key, true) failed: ${e.javaClass.simpleName}")
                }
            }
        }

        if (sawNotConnected) {
            return CaptureAudioResult.NOT_CONNECTED
        }
        val stateAfter = readGlassesCaptureAudioState(visor)
        return when {
            stateAfter == true -> CaptureAudioResult.ENABLED
            sawAnySetting && !sawWritableSetting && !sawWriteError -> CaptureAudioResult.READ_ONLY
            else -> CaptureAudioResult.FAILED
        }
    }

    private suspend fun handleEnableCaptureAudioAction() {
        refreshAudioOutputRouteState()
        val settings = container.settingsStore.current
        val visor = visorFlow.value
        if (visor == null) {
            val msg = getString(R.string.spoken_visor_missing)
            container.earconPlayer.play(Earcon.ALERT)
            container.stateHolder.update {
                it.copy(captureAudioFeedback = msg, captureAudioFeedbackIsError = true)
            }
            container.stateHolder.recordAnnouncement(msg, AnalysisSource.SYSTEM, addToHistory = false)
            if (!isGeminiLiveSessionActive()) speechOut.speak(null, msg, settings)
            return
        }
        if (Scope.SETTINGS !in container.stateHolder.current.grantedScopes) {
            val msg = getString(R.string.spoken_scope_settings_missing)
            container.earconPlayer.play(Earcon.ALERT)
            container.stateHolder.update {
                it.copy(captureAudioFeedback = msg, captureAudioFeedbackIsError = true)
            }
            container.stateHolder.recordAnnouncement(msg, AnalysisSource.SYSTEM, addToHistory = false)
            if (!isGeminiLiveSessionActive()) speechOut.speak(visor, msg, settings)
            return
        }
        val outcome = withTimeoutOrNull(SETTINGS_RPC_TIMEOUT_MS) {
            ensureGlassesCaptureAudioAllowed(visor)
        } ?: CaptureAudioResult.FAILED

        val (msg, isError) = when (outcome) {
            CaptureAudioResult.ENABLED -> {
                container.earconPlayer.play(Earcon.CAPTURE)
                getString(R.string.spoken_capture_audio_enabled) to false
            }
            CaptureAudioResult.NOT_CONNECTED -> {
                container.earconPlayer.play(Earcon.ALERT)
                getString(R.string.capture_audio_feedback_not_connected) to true
            }
            CaptureAudioResult.READ_ONLY -> {
                container.earconPlayer.play(Earcon.ALERT)
                getString(R.string.capture_audio_feedback_read_only) to true
            }
            CaptureAudioResult.FAILED -> {
                container.earconPlayer.play(Earcon.ALERT)
                getString(R.string.spoken_capture_audio_failed) to true
            }
        }
        container.stateHolder.update {
            it.copy(captureAudioFeedback = msg, captureAudioFeedbackIsError = isError)
        }
        container.stateHolder.recordAnnouncement(msg, AnalysisSource.SYSTEM, addToHistory = false)
        if (!isGeminiLiveSessionActive()) {
            speechOut.speak(visor, msg, settings)
        }
    }

    private suspend fun handleTestGlassesAudioAction() {
        refreshAudioOutputRouteState()
        val routeLabel = speechOut.describeActiveAudioRoute(this)
        val msg = getString(R.string.spoken_audio_test_message, routeLabel)
        container.earconPlayer.play(Earcon.CAPTURE)
        container.stateHolder.recordAnnouncement(msg, AnalysisSource.SYSTEM, addToHistory = false)
        if (!isGeminiLiveSessionActive()) {
            speechOut.speak(visorFlow.value, msg, container.settingsStore.current)
        }
    }

    private suspend fun handleTestLiveAudioAction() {
        refreshAudioOutputRouteState()
        val settings = container.settingsStore.current
        val channelName = liveChannelDisplayName(settings.liveAudioChannel)
        val msg = getString(R.string.spoken_live_audio_test_message, channelName)
        container.stateHolder.recordAnnouncement(msg, AnalysisSource.SYSTEM, addToHistory = false)
        if (!isGeminiLiveSessionActive()) {
            speechOut.speak(
                visor = visorFlow.value,
                text = msg,
                settings = settings,
                interruptPhoneTts = true,
                isLiveCameraActive = true,
            )
            speechOut.lastUsedLiveRouteLabel?.let { route ->
                container.stateHolder.update { it.copy(activeLiveAudioRoute = route) }
            }
        }
    }

    private fun liveChannelDisplayName(channel: LiveAudioChannel): String = when (channel) {
        LiveAudioChannel.BLUETOOTH_HFP_CALL -> getString(R.string.live_audio_channel_hfp)
        LiveAudioChannel.GLASSES_VDK_TTS -> getString(R.string.live_audio_channel_vdk)
        LiveAudioChannel.BLUETOOTH_MEDIA_A2DP -> getString(R.string.live_audio_channel_a2dp)
        LiveAudioChannel.PHONE_SPEAKER -> getString(R.string.live_audio_channel_speaker)
    }

    private suspend fun collectGlassesStatus(visor: Visor) {
        var previousLink: Link? = container.stateHolder.current.glasses?.link
        visor.glasses.status
            .catch { e ->
                Log.w(TAG, "glasses.status stream ended: ${(e as? KitException)?.code ?: e.javaClass.simpleName}")
            }
            .collect { status ->
                val reconnectedToGlasses = previousLink != Link.CONNECTED && status.link == Link.CONNECTED
                previousLink = status.link

                // Privacy: NEVER copy, store, or log status.serial.
                val displayName = status.name?.takeIf { it.isNotBlank() }
                    ?: status.model?.takeIf { it.isNotBlank() }
                container.stateHolder.update {
                    it.copy(
                        glasses = GlassesSnapshot(
                            paired = status.paired,
                            link = status.link,
                            displayName = displayName,
                            battery = status.battery,
                            charging = status.charging,
                            worn = status.worn,
                            folded = status.folded,
                            thermal = status.thermal,
                            throttling = status.throttling,
                        ),
                    )
                }
                if (reconnectedToGlasses) {
                    refreshAudioOutputRouteState()
                    val runtime = container.stateHolder.current
                    if (Scope.SETTINGS in runtime.grantedScopes && runtime.glassesCaptureAudioEnabled != true) {
                        serviceScope.launch {
                            val result = withTimeoutOrNull(SETTINGS_RPC_TIMEOUT_MS) {
                                ensureGlassesCaptureAudioAllowed(visor)
                            }
                            if (result == CaptureAudioResult.ENABLED) {
                                container.stateHolder.update {
                                    it.copy(
                                        captureAudioFeedback = getString(R.string.spoken_capture_audio_enabled),
                                        captureAudioFeedbackIsError = false,
                                    )
                                }
                            }
                        }
                    }
                }
                enforceXrGuardrailIfNeeded(status)
            }
    }

    /**
     * Android XR Wear-State & Thermal/Battery Guardrail:
     * Automatically pauses active Live Vision, Gemini Live, or Voice Translate when the glasses
     * are taken off, folded, overheating, or critically low on battery.
     */
    private fun enforceXrGuardrailIfNeeded(status: GlassesStatus) {
        val settings = container.settingsStore.current
        if (!settings.autoPauseUnwornOrThermal) return

        val runtime = container.stateHolder.current
        val anyLiveActive = runtime.isLiveRunning ||
            runtime.isGeminiLiveActive ||
            runtime.voiceTranslateActive ||
            liveJob?.isActive == true ||
            geminiLiveJob?.isActive == true ||
            voiceTranslateJob?.isActive == true
        if (!anyLiveActive) return

        val pauseReason = evaluateXrPauseReason(status) ?: return
        serviceScope.launch {
            pauseAllLiveForXrGuardrail(pauseReason)
        }
    }

    private suspend fun pauseAllLiveForXrGuardrail(pauseReason: String) {
        val didPause = liveLifecycleMutex.withLock {
            val runtime = container.stateHolder.current
            val anyLiveActive = runtime.isLiveRunning ||
                runtime.isGeminiLiveActive ||
                runtime.voiceTranslateActive ||
                liveJob?.isActive == true ||
                geminiLiveJob?.isActive == true ||
                voiceTranslateJob?.isActive == true
            if (!anyLiveActive) return@withLock false

            Log.i(TAG, "XR safety guardrail triggered: $pauseReason")
            stopAllLiveModesUnlocked()
            container.stateHolder.update { it.copy(livePausedReason = pauseReason) }
            true
        }
        if (!didPause) return

        val settings = container.settingsStore.current
        container.earconPlayer.play(Earcon.ALERT)
        val spoken = getString(R.string.spoken_xr_guardrail_paused, pauseReason)
        container.stateHolder.recordAnnouncement(spoken, AnalysisSource.SYSTEM, addToHistory = false)
        speechOut.cueError(settings.hapticFeedback)
        speechOut.speak(visorFlow.value, spoken, settings)
    }

    private fun evaluateXrPauseReason(status: GlassesStatus): String? =
        evaluateXrPauseReasonValues(
            folded = status.folded,
            worn = status.worn,
            thermal = status.thermal,
            battery = status.battery,
            charging = status.charging,
        )

    private fun evaluateXrPauseReasonFromSnapshot(glasses: GlassesSnapshot?): String? {
        if (glasses == null) return null
        return evaluateXrPauseReasonValues(
            folded = glasses.folded,
            worn = glasses.worn,
            thermal = glasses.thermal,
            battery = glasses.battery,
            charging = glasses.charging,
        )
    }

    private fun evaluateXrPauseReasonValues(
        folded: Boolean?,
        worn: Boolean?,
        thermal: ThermalLevel?,
        battery: Int?,
        charging: Boolean?,
    ): String? {
        if (folded == true) {
            return getString(R.string.guardrail_reason_folded)
        }
        if (worn == false) {
            return getString(R.string.guardrail_reason_unworn)
        }
        if (thermal == ThermalLevel.SEVERE ||
            thermal == ThermalLevel.CRITICAL ||
            thermal == ThermalLevel.SHUTDOWN
        ) {
            return getString(R.string.guardrail_reason_thermal)
        }
        if (battery != null && battery <= CRITICAL_BATTERY_PERCENT && charging != true) {
            return getString(R.string.guardrail_reason_low_battery, battery)
        }
        return null
    }

    private suspend fun checkXrGuardrailBeforeStart(settings: AppSettings): Boolean {
        if (!settings.autoPauseUnwornOrThermal) return true
        val reason = evaluateXrPauseReasonFromSnapshot(container.stateHolder.current.glasses) ?: return true
        Log.i(TAG, "Blocked live start due to XR safety guardrail: $reason")
        container.earconPlayer.play(Earcon.ALERT)
        speechOut.cueError(settings.hapticFeedback)
        container.stateHolder.update { it.copy(livePausedReason = reason) }
        val spoken = getString(R.string.spoken_xr_guardrail_paused, reason)
        container.stateHolder.recordAnnouncement(spoken, AnalysisSource.SYSTEM, addToHistory = false)
        speechOut.speak(visorFlow.value, spoken, settings)
        return false
    }

    private suspend fun collectGlassesMotion(visor: Visor) {
        visor.glasses.motion(MOTION_RATE_HZ)
            .catch { e ->
                Log.w(TAG, "glasses.motion stream ended: ${(e as? KitException)?.code ?: e.javaClass.simpleName}")
            }
            .collect { sample ->
                sceneChangeDetector.onMotionSample(sample)
            }
    }

    private suspend fun collectAssistantTools(visor: Visor) {
        visor.assistant.tools(AssistantToolsRegistry.SPECS)
            .catch { e ->
                Log.w(TAG, "assistant.tools stream ended: ${(e as? KitException)?.code ?: e.javaClass.simpleName}")
            }
            .collect { call ->
                serviceScope.launch {
                    handleAssistantToolCall(visor, call)
                }
            }
    }

    private suspend fun handleAssistantToolCall(visor: Visor, call: ToolCall) {
        try {
            val result = withTimeoutOrNull(ASSISTANT_TOOL_TIMEOUT_MS) {
                when (call.tool) {
                    AssistantToolsRegistry.TOOL_RECALL_MEMORY -> {
                        val query = AssistantToolsRegistry.extractStringArg(call, "query")
                        if (query.isNullOrBlank()) {
                            Result.failure(
                                IllegalArgumentException("Missing required 'query' argument for vision_recall_memory"),
                            )
                        } else {
                            val recall = container.visualMemoryStore.recallAnswer(
                                query = query,
                                hybridRouter = container.hybridRouter,
                                languageTag = container.settingsStore.current.appLanguage.resolveLocale().language,
                            )
                            Result.success(recall.answer)
                        }
                    }

                    AssistantToolsRegistry.TOOL_DESCRIBE_NOW -> {
                        val mode = AssistantToolsRegistry.extractPhotoMode(call)
                        capturePhotoForAssistantTool(visor, mode, targetLanguageOverride = null)
                    }

                    AssistantToolsRegistry.TOOL_TRANSLATE_NOW -> {
                        val target = AssistantToolsRegistry.extractTargetLanguage(
                            call,
                            container.settingsStore.current.targetLanguage,
                        )
                        capturePhotoForAssistantTool(visor, PhotoAnalysisMode.TRANSLATE_TEXT, target)
                    }

                    else -> Result.failure(IllegalArgumentException("Unknown tool: ${call.tool}"))
                }
            }

            if (result == null) {
                runCatching { visor.assistant.fail(call, getString(R.string.spoken_local_ai_timeout)) }
            } else if (result.isSuccess) {
                runCatching { visor.assistant.answer(call, result.getOrThrow()) }
            } else {
                val reason = result.exceptionOrNull()?.message ?: "Tool execution failed"
                runCatching { visor.assistant.fail(call, reason) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Assistant tool ${call.tool} failed: ${e.javaClass.simpleName}")
            runCatching { visor.assistant.fail(call, e.message ?: "Tool execution failed") }
        }
    }

    private suspend fun capturePhotoForAssistantTool(
        visor: Visor,
        mode: PhotoAnalysisMode,
        targetLanguageOverride: TargetLanguage?,
    ): Result<String> {
        if (!captureInFlight.compareAndSet(false, true)) {
            return Result.failure(IllegalStateException(getString(R.string.spoken_busy_try_again)))
        }
        val wasLive = container.stateHolder.current.isLiveRunning || container.stateHolder.current.isGeminiLiveActive
        return try {
            if (Scope.CAMERA !in container.stateHolder.current.grantedScopes) {
                return Result.failure(IllegalStateException(getString(R.string.spoken_scope_camera_missing)))
            }
            container.earconPlayer.play(Earcon.CAPTURE)
            val bitmap = captureDecodedHdBitmap(visor, wasLive)
                ?: return Result.failure(IllegalStateException(getString(R.string.spoken_photo_no_uri)))
            when (
                val outcome = container.visionAnalyzer.analyzeHdPhoto(
                    bitmap = bitmap,
                    mode = mode,
                    fromLivePhoto = wasLive,
                    isVoiceTriggered = true,
                    targetLanguageOverride = targetLanguageOverride,
                    onStageChanged = { stage ->
                        container.stateHolder.update { it.copy(activeOperation = stage) }
                    },
                    onStreamSentence = null,
                )
            ) {
                is HdVisionOutcome.Spoken -> {
                    container.stateHolder.recordAnnouncement(
                        text = outcome.text,
                        source = outcome.source,
                        backendLabel = outcome.backendLabel,
                        addToHistory = outcome.source != AnalysisSource.SYSTEM,
                    )
                    if (outcome.isError) Result.failure(IllegalStateException(outcome.text))
                    else Result.success(outcome.text)
                }
            }
        } finally {
            captureInFlight.set(false)
            restoreIdleOrLiveOperation()
        }
    }

    private suspend fun collectGlassesInputs(visor: Visor) {
        visor.glasses.inputs
            .catch { e ->
                Log.w(TAG, "glasses.inputs stream ended: ${(e as? KitException)?.code ?: e.javaClass.simpleName}")
            }
            .collect { input ->
                handleGlassesInput(input)
            }
    }

    private fun handleGlassesInput(input: GlassesInput) {
        val settings = container.settingsStore.current
        if (!settings.glassesGesturesEnabled) return

        val now = SystemClock.elapsedRealtime()
        val photoTrigger = settings.photoGesture
        val liveTrigger = settings.liveGesture

        if (input.source == photoTrigger.source && input.action == photoTrigger.action) {
            val prev = lastPhotoGestureMs.get()
            if (now - prev >= GESTURE_DEBOUNCE_MS && lastPhotoGestureMs.compareAndSet(prev, now)) {
                serviceScope.launch { captureAndAnalyze(settings.defaultPhotoMode) }
            }
            return
        }

        if (input.source == liveTrigger.source && input.action == liveTrigger.action) {
            val prev = lastLiveGestureMs.get()
            if (now - prev >= GESTURE_DEBOUNCE_MS && lastLiveGestureMs.compareAndSet(prev, now)) {
                serviceScope.launch { toggleLiveVision() }
            }
        }
    }

    private suspend fun collectVoiceRequests(visor: Visor) {
        visor.voice.requests(VoiceCommandRouter.PHRASES)
            .catch { e ->
                Log.w(TAG, "voice.requests stream ended: ${(e as? KitException)?.code ?: e.javaClass.simpleName}")
            }
            .collect { request ->
                serviceScope.launch {
                    handleVoiceRequest(visor, request)
                }
            }
    }

    private suspend fun handleExternalVoiceRequest(request: VoiceRequest) {
        val intent = VoiceCommandRouter.classify(request)
        val visor = visorFlow.value ?: withTimeoutOrNull(VOICE_COLD_CONNECT_TIMEOUT_MS) {
            visorFlow.first { it != null }
        }

        if (intent == VoiceIntent.LOCAL_AI_QUERY) {
            handleLocalAiVoiceQuery(visor, request)
            return
        }
        if (intent == VoiceIntent.RECALL_MEMORY) {
            recallVisualMemory(request.text, voiceRequest = request)
            return
        }

        if (visor == null) {
            val msg = getString(R.string.spoken_visor_missing)
            container.earconPlayer.play(Earcon.ALERT)
            container.stateHolder.recordAnnouncement(msg, AnalysisSource.SYSTEM, backendLabel = null)
            speechOut.speak(null, msg, container.settingsStore.current)
            return
        }
        handleVoiceRequest(visor, request)
    }

    private suspend fun handleVoiceRequest(visor: Visor, request: VoiceRequest) {
        when (VoiceCommandRouter.classify(request)) {
            VoiceIntent.LOCAL_AI_QUERY -> handleLocalAiVoiceQuery(visor, request)

            VoiceIntent.RECALL_MEMORY -> recallVisualMemory(request.text, voiceRequest = request)

            VoiceIntent.TRANSLATE_PHOTO -> captureAndAnalyze(PhotoAnalysisMode.TRANSLATE_TEXT, voiceRequest = request)

            VoiceIntent.START_GEMINI_LIVE -> {
                if (container.stateHolder.current.isGeminiLiveActive) {
                    val msg = getString(R.string.spoken_gemini_live_already_running)
                    speechOut.replyToVoiceRequest(visor, request, msg, container.settingsStore.current)
                } else {
                    val msg = getString(R.string.spoken_gemini_live_starting)
                    speechOut.replyToVoiceRequest(visor, request, msg, container.settingsStore.current)
                    startGeminiLive()
                }
            }

            VoiceIntent.START_VOICE_TRANSLATE -> {
                if (container.stateHolder.current.voiceTranslateActive) {
                    val msg = getString(R.string.spoken_voice_translate_already_running)
                    speechOut.replyToVoiceRequest(visor, request, msg, container.settingsStore.current)
                } else {
                    val lang = container.settingsStore.current.targetLanguage.nativeName
                    val msg = getString(R.string.spoken_voice_translate_started, lang)
                    speechOut.replyToVoiceRequest(visor, request, msg, container.settingsStore.current)
                    startVoiceLiveTranslate(announceStart = false)
                }
            }

            VoiceIntent.STOP_LIVE -> {
                container.earconPlayer.play(Earcon.LIVE_STOP)
                stopAllLiveModesSuspend()
                val msg = getString(R.string.spoken_live_stopped)
                container.stateHolder.recordAnnouncement(msg, AnalysisSource.SYSTEM, addToHistory = false)
                speechOut.replyToVoiceRequest(visor, request, msg, container.settingsStore.current)
            }

            VoiceIntent.START_LIVE -> {
                if (container.settingsStore.current.liveMode == LiveAnalysisMode.GEMINI_LIVE) {
                    val msg = getString(R.string.spoken_gemini_live_starting)
                    speechOut.replyToVoiceRequest(visor, request, msg, container.settingsStore.current)
                    startGeminiLive()
                } else if (container.stateHolder.current.isLiveRunning) {
                    val msg = getString(R.string.spoken_live_already_running)
                    speechOut.replyToVoiceRequest(visor, request, msg, container.settingsStore.current)
                } else {
                    val msg = liveStartSpokenMessage(container.settingsStore.current.liveMode)
                    speechOut.replyToVoiceRequest(visor, request, msg, container.settingsStore.current)
                    startLiveVision(announceStart = false)
                }
            }

            VoiceIntent.READ_TEXT -> {
                captureAndAnalyze(PhotoAnalysisMode.READ_TEXT, voiceRequest = request)
            }

            VoiceIntent.DESCRIBE_SCENE -> {
                captureAndAnalyze(PhotoAnalysisMode.DESCRIBE_SCENE, voiceRequest = request)
            }
        }
    }

    private suspend fun handleLocalAiVoiceQuery(visor: Visor?, request: VoiceRequest) {
        val prompt = VoiceCommandRouter.extractLocalAiPrompt(request.text)
        activeGeminiClient.get()?.takeIf { container.stateHolder.current.isGeminiLiveActive }?.let { liveClient ->
            if (prompt.isNotBlank()) {
                liveClient.sendTextPrompt(prompt)
            }
            return
        }
        container.earconPlayer.play(Earcon.THINKING)
        try {
            val result = withTimeoutOrNull(VOICE_AI_TIMEOUT_MS) {
                container.hybridRouter.completeWithMetadata(
                    ChatRequest(
                        messages = listOf(ChatMessage(ChatRole.USER, prompt)),
                        systemPrompt = VOICE_AI_SYSTEM_PROMPT,
                        stream = false,
                        maxTokens = 256,
                    ),
                )
            }
            if (result != null && result.text.isNotBlank()) {
                val cleaned = VisionPrompts.cleanForSpeech(result.text)
                deliverOutput(
                    visor = visor,
                    voiceRequest = request,
                    text = cleaned,
                    source = AnalysisSource.VOICE_AI,
                    backendLabel = result.backendLabel,
                    isError = false,
                )
            } else {
                val msg = getString(R.string.spoken_local_ai_timeout)
                deliverOutput(visor, request, msg, AnalysisSource.SYSTEM, backendLabel = null, isError = true)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val msg = e.message?.takeIf { it.isNotBlank() }
                ?: getString(R.string.error_no_backend_ready)
            deliverOutput(visor, request, msg, AnalysisSource.SYSTEM, backendLabel = null, isError = true)
        }
    }

    // -------------------------------------------------------------------------
    // Visual Memory Recall
    // -------------------------------------------------------------------------

    private suspend fun recallVisualMemory(query: String, voiceRequest: VoiceRequest?) {
        val appLanguage = container.settingsStore.current.appLanguage
        activeGeminiClient.get()?.takeIf { container.stateHolder.current.isGeminiLiveActive }?.let { liveClient ->
            val prompt = query.trim().ifEmpty {
                if (appLanguage.isFrench()) {
                    "Qu'est-ce que j'ai vu récemment ? Utilise vision_recall_memory."
                } else {
                    "What did I see recently? Use vision_recall_memory."
                }
            }
            liveClient.sendTextPrompt(prompt)
            return
        }
        container.earconPlayer.play(Earcon.THINKING)
        val visor = visorFlow.value
        val result = container.visualMemoryStore.recallAnswer(
            query = query,
            hybridRouter = container.hybridRouter,
            languageTag = appLanguage.resolveLocale().language,
        )
        deliverOutput(
            visor = visor,
            voiceRequest = voiceRequest,
            text = result.answer,
            source = AnalysisSource.MEMORY_RECALL,
            backendLabel = result.backendLabel ?: getString(R.string.memory_backend_local_log),
            isError = false,
        )
    }

    // -------------------------------------------------------------------------
    // Mode 1: HD Photo Analysis / Translation (with Streaming Sentence Delivery)
    // -------------------------------------------------------------------------

    private suspend fun captureAndAnalyze(
        mode: PhotoAnalysisMode,
        voiceRequest: VoiceRequest? = null,
    ) {
        val settings = container.settingsStore.current
        if (!captureInFlight.compareAndSet(false, true)) {
            val busyMsg = getString(R.string.spoken_busy_try_again)
            if (!isGeminiLiveSessionActive()) {
                if (voiceRequest != null) {
                    speechOut.replyToVoiceRequest(visorFlow.value, voiceRequest, busyMsg, settings)
                } else {
                    speechOut.speak(visorFlow.value, busyMsg, settings)
                }
            }
            return
        }

        // Zero-silence audio UX: play earcon immediately BEFORE async camera IPC!
        container.earconPlayer.play(
            if (mode == PhotoAnalysisMode.TRANSLATE_TEXT) Earcon.TRANSLATE else Earcon.CAPTURE,
        )

        val visor = visorFlow.value
        val wasLive = container.stateHolder.current.isLiveRunning || container.stateHolder.current.isGeminiLiveActive
        try {
            if (visor == null) {
                val msg = getString(R.string.spoken_visor_missing)
                deliverOutput(null, voiceRequest, msg, AnalysisSource.SYSTEM, backendLabel = null, isError = true)
                return
            }

            if (Scope.CAMERA !in container.stateHolder.current.grantedScopes) {
                val freshScopes = runCatching { visor.scopes() }.getOrDefault(emptySet())
                container.stateHolder.update { it.copy(grantedScopes = freshScopes) }
                if (Scope.CAMERA !in freshScopes) {
                    val msg = getString(R.string.spoken_scope_camera_missing)
                    deliverOutput(visor, voiceRequest, msg, AnalysisSource.SYSTEM, backendLabel = null, isError = true)
                    return
                }
            }

            speechOut.cueCaptureStart(settings.hapticFeedback)
            container.stateHolder.update { it.copy(activeOperation = ActiveOperation.CAPTURING_PHOTO) }

            val bitmap = try {
                captureDecodedHdBitmap(visor, wasLive)
            } catch (e: KitException) {
                val errMsg = when (e.code) {
                    ErrorCode.SCOPE_DENIED -> getString(R.string.spoken_scope_camera_missing)
                    ErrorCode.NOT_CONNECTED -> getString(R.string.spoken_glasses_not_connected)
                    else -> getString(R.string.spoken_photo_failed, e.reason ?: e.code.id)
                }
                deliverOutput(visor, voiceRequest, errMsg, AnalysisSource.SYSTEM, backendLabel = null, isError = true)
                return
            }

            if (bitmap == null) {
                val msg = getString(R.string.spoken_photo_no_uri)
                deliverOutput(visor, voiceRequest, msg, AnalysisSource.SYSTEM, backendLabel = null, isError = true)
                return
            }

            var isFirstStreamedSentence = true
            val streamCallback: (suspend (String) -> Unit)? =
                if (voiceRequest == null &&
                    !isGeminiLiveSessionActive() &&
                    settings.streamingSentenceSpeech &&
                    mode == PhotoAnalysisMode.DESCRIBE_SCENE
                ) {
                    { sentence ->
                        if (!isGeminiLiveSessionActive() && !container.stateHolder.current.visorAssistantListening) {
                            val flush = isFirstStreamedSentence
                            isFirstStreamedSentence = false
                            speechOut.speak(visor, sentence, container.settingsStore.current, interruptPhoneTts = flush)
                        }
                    }
                } else {
                    null
                }

            when (
                val outcome = container.visionAnalyzer.analyzeHdPhoto(
                    bitmap = bitmap,
                    mode = mode,
                    fromLivePhoto = wasLive,
                    isVoiceTriggered = voiceRequest != null,
                    onStageChanged = { stage ->
                        if (stage == ActiveOperation.ANALYZING_VLM) {
                            container.earconPlayer.play(Earcon.THINKING)
                        } else if (stage == ActiveOperation.TRANSLATING) {
                            container.earconPlayer.play(Earcon.TRANSLATE)
                        }
                        container.stateHolder.update { it.copy(activeOperation = stage) }
                    },
                    onStreamSentence = streamCallback,
                )
            ) {
                is HdVisionOutcome.Spoken -> {
                    if (outcome.alreadySpokenViaStreaming) {
                        speechOut.cueSuccess(settings.hapticFeedback)
                        container.stateHolder.recordAnnouncement(
                            text = outcome.text,
                            source = outcome.source,
                            backendLabel = outcome.backendLabel,
                            addToHistory = true,
                        )
                    } else {
                        deliverOutput(
                            visor = visor,
                            voiceRequest = voiceRequest,
                            text = outcome.text,
                            source = outcome.source,
                            backendLabel = outcome.backendLabel,
                            isError = outcome.isError,
                        )
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "HD capture/analysis error: ${e.javaClass.simpleName}")
            val msg = getString(R.string.spoken_photo_failed, e.javaClass.simpleName)
            deliverOutput(visor, voiceRequest, msg, AnalysisSource.SYSTEM, backendLabel = null, isError = true)
        } finally {
            captureInFlight.set(false)
            restoreIdleOrLiveOperation()
        }
    }

    private suspend fun captureDecodedHdBitmap(visor: Visor, wasLive: Boolean): Bitmap? {
        val uriString = if (wasLive) {
            visor.camera.takeLivePhoto().uri
        } else {
            visor.camera.takePhoto().uri
        }
        if (uriString.isNullOrBlank()) return null
        return withContext(Dispatchers.IO) {
            ImageUtils.decodeBitmapFromUri(this@AiVisionService, uriString, HD_OCR_MAX_DIM)
        }
    }

    private suspend fun deliverOutput(
        visor: Visor?,
        voiceRequest: VoiceRequest?,
        text: String,
        source: AnalysisSource,
        backendLabel: String?,
        isError: Boolean,
    ) {
        val settings = container.settingsStore.current
        if (isError) {
            container.earconPlayer.play(Earcon.ALERT)
            speechOut.cueError(settings.hapticFeedback)
        } else {
            speechOut.cueSuccess(settings.hapticFeedback)
        }
        container.stateHolder.recordAnnouncement(
            text = text,
            source = source,
            backendLabel = backendLabel,
            addToHistory = source != AnalysisSource.SYSTEM,
        )
        // Avoid talking over Gemini Live's full-duplex LiveAudioPlayout stream or Visor's open mic.
        if (isGeminiLiveSessionActive()) return
        if (voiceRequest == null && container.stateHolder.current.visorAssistantListening) return
        if (voiceRequest != null) {
            speechOut.replyToVoiceRequest(visor, voiceRequest, text, settings)
        } else {
            speechOut.speak(visor, text, settings)
        }
    }

    private fun isGeminiLiveSessionActive(): Boolean =
        container.stateHolder.current.isGeminiLiveActive || activeGeminiClient.get() != null

    // -------------------------------------------------------------------------
    // Mode 2: Astra Local Real-Time Live Vision (Smart Frame Gating + OCR/VLM/Translate)
    // -------------------------------------------------------------------------

    private suspend fun toggleLiveVision() = liveLifecycleMutex.withLock {
        val runtime = container.stateHolder.current
        if (runtime.isLiveRunning || runtime.isGeminiLiveActive || liveJob?.isActive == true || geminiLiveJob?.isActive == true) {
            stopAllLiveWithAnnouncementUnlocked()
        } else if (container.settingsStore.current.liveMode == LiveAnalysisMode.GEMINI_LIVE) {
            startGeminiLiveUnlocked()
        } else {
            startLiveVisionUnlocked(announceStart = true)
        }
    }

    private suspend fun toggleGeminiLive() = liveLifecycleMutex.withLock {
        if (container.stateHolder.current.isGeminiLiveActive || geminiLiveJob?.isActive == true) {
            stopGeminiLiveUnlockedWithAnnouncement(announce = true)
        } else {
            startGeminiLiveUnlocked()
        }
    }

    private suspend fun toggleVoiceLiveTranslate() = liveLifecycleMutex.withLock {
        if (container.stateHolder.current.voiceTranslateActive || voiceTranslateJob?.isActive == true) {
            stopVoiceLiveTranslateUnlockedWithAnnouncement(announce = true)
        } else {
            startVoiceLiveTranslateUnlocked(announceStart = true)
        }
    }

    private suspend fun startLiveVision(
        announceStart: Boolean = true,
        overrideMode: LiveAnalysisMode? = null,
    ) = liveLifecycleMutex.withLock {
        startLiveVisionUnlocked(announceStart = announceStart, overrideMode = overrideMode)
    }

    private suspend fun startLiveVisionUnlocked(
        announceStart: Boolean = true,
        overrideMode: LiveAnalysisMode? = null,
    ) {
        if (liveJob?.isActive == true) return
        stopGeminiLiveUnlocked(resetState = true)

        val settings = container.settingsStore.current
        val effectiveMode = overrideMode ?: settings.liveMode
        if (effectiveMode == LiveAnalysisMode.GEMINI_LIVE) {
            startGeminiLiveUnlocked()
            return
        }

        if (!checkXrGuardrailBeforeStart(settings)) return

        val visor = visorFlow.value
        if (visor == null) {
            val msg = getString(R.string.spoken_visor_missing)
            container.earconPlayer.play(Earcon.ALERT)
            speechOut.cueError(settings.hapticFeedback)
            container.stateHolder.recordAnnouncement(msg, AnalysisSource.SYSTEM, addToHistory = false)
            speechOut.speak(null, msg, settings)
            return
        }

        if (Scope.CAMERA !in container.stateHolder.current.grantedScopes) {
            val freshScopes = runCatching { visor.scopes() }.getOrDefault(emptySet())
            container.stateHolder.update { it.copy(grantedScopes = freshScopes) }
            if (Scope.CAMERA !in freshScopes) {
                val msg = getString(R.string.spoken_scope_camera_missing)
                container.earconPlayer.play(Earcon.ALERT)
                speechOut.cueError(settings.hapticFeedback)
                container.stateHolder.recordAnnouncement(msg, AnalysisSource.SYSTEM, addToHistory = false)
                speechOut.speak(visor, msg, settings)
                return
            }
        }

        refreshAudioOutputRouteState()
        if (Scope.SETTINGS in container.stateHolder.current.grantedScopes) {
            withTimeoutOrNull(SETTINGS_RPC_TIMEOUT_MS) {
                ensureGlassesCaptureAudioAllowed(visor)
            }
        }

        container.earconPlayer.play(Earcon.LIVE_START)
        liveStoppedByUser.set(false)
        liveAnalysisInFlight.set(false)
        liveVlmFallbackNotified.set(false)
        deduplicator.reset()
        sceneChangeDetector.reset()

        speechOut.cueLiveStarted(settings.hapticFeedback)
        container.stateHolder.update {
            it.copy(
                isLiveRunning = true,
                activeOperation = ActiveOperation.LIVE_STARTING,
                liveFrameCount = 0,
                liveAnalysisCount = 0,
                smartSkippedFrames = 0,
                livePausedReason = null,
            )
        }

        if (announceStart) {
            val startMsg = liveStartSpokenMessage(effectiveMode)
            container.stateHolder.recordAnnouncement(startMsg, AnalysisSource.SYSTEM, addToHistory = false)
            serviceScope.launch { speechOut.speak(visor, startMsg, container.settingsStore.current) }
        }

        val job = serviceScope.launch(Dispatchers.Default, start = CoroutineStart.LAZY) {
            runLocalLiveStream(visor, overrideMode)
        }
        liveJob = job
        job.start()
    }

    private fun liveStartSpokenMessage(mode: LiveAnalysisMode): String = when (mode) {
        LiveAnalysisMode.OCR -> getString(R.string.spoken_live_started_ocr)
        LiveAnalysisMode.LIVE_TRANSLATE_CAMERA -> getString(
            R.string.spoken_live_started_translate,
            container.settingsStore.current.targetLanguage.nativeName,
        )
        else -> getString(R.string.spoken_live_started_vlm)
    }

    private suspend fun stopAllLiveWithAnnouncement() = liveLifecycleMutex.withLock {
        stopAllLiveWithAnnouncementUnlocked()
    }

    private suspend fun stopAllLiveWithAnnouncementUnlocked() {
        val runtime = container.stateHolder.current
        val wasRunning = runtime.isLiveRunning ||
            runtime.isGeminiLiveActive ||
            runtime.voiceTranslateActive ||
            liveJob?.isActive == true ||
            geminiLiveJob?.isActive == true ||
            voiceTranslateJob?.isActive == true
        stopAllLiveModesUnlocked()
        if (wasRunning) {
            val settings = container.settingsStore.current
            container.earconPlayer.play(Earcon.LIVE_STOP)
            speechOut.cueLiveStopped(settings.hapticFeedback)
            val msg = getString(R.string.spoken_live_stopped)
            container.stateHolder.recordAnnouncement(msg, AnalysisSource.SYSTEM, addToHistory = false)
            speechOut.speak(visorFlow.value, msg, settings)
        }
    }

    private suspend fun stopAllLiveModesSuspend() = liveLifecycleMutex.withLock {
        stopAllLiveModesUnlocked()
    }

    private suspend fun stopAllLiveModesUnlocked() {
        cancelFallbackJob()
        stopLiveVisionUnlocked()
        stopGeminiLiveUnlocked(resetState = true)
        stopVoiceTranslateUnlocked()
    }

    /** Non-suspending teardown for [onDestroy] and session-disconnect `finally` blocks. */
    private fun stopAllLiveModesImmediate() {
        cancelFallbackJob()
        liveStoppedByUser.set(true)
        geminiStoppedByUser.set(true)
        activeGeminiClient.getAndSet(null)?.close()
        liveJob?.cancel()
        liveJob = null
        geminiLiveJob?.cancel()
        geminiLiveJob = null
        voiceTranslateJob?.cancel()
        voiceTranslateJob = null
        liveAnalysisInFlight.set(false)
        geminiFrameEncodingInFlight.set(false)
        sceneChangeDetector.reset()
        container.stateHolder.update {
            it.copy(
                isLiveRunning = false,
                voiceTranslateActive = false,
                activeLiveAudioRoute = null,
                geminiLiveState = GeminiLiveState.Idle,
                activeOperation = if (captureInFlight.get()) it.activeOperation else ActiveOperation.IDLE,
            )
        }
    }

    private fun cancelFallbackJob() {
        val pendingFallback = fallbackJob
        fallbackJob = null
        pendingFallback?.cancel()
    }

    private suspend fun stopLiveVisionUnlocked() {
        liveStoppedByUser.set(true)
        val previous = liveJob
        liveJob = null
        previous?.cancelAndJoin()
        liveAnalysisInFlight.set(false)
        sceneChangeDetector.reset()
        container.stateHolder.update {
            it.copy(
                isLiveRunning = false,
                activeOperation = if (captureInFlight.get()) it.activeOperation else ActiveOperation.IDLE,
            )
        }
    }

    private suspend fun runLocalLiveStream(visor: Visor, modeOverride: LiveAnalysisMode?) {
        val myJob = currentCoroutineContext()[Job]
        val config = LiveConfig {
            quality = LiveQuality.LOW
            frameRate = 7
            audio = false
        }
        var localFrameCount = 0

        try {
            coroutineScope {
                val frameScope = this
                LiveVideoDecoder { image, _ ->
                    // Runs synchronously on decoder thread; image is only valid until this callback returns.
                    val frameCount = ++localFrameCount
                    if (frameCount == 1 || frameCount % 10 == 0) {
                        container.stateHolder.update {
                            it.copy(
                                liveFrameCount = frameCount,
                                activeOperation = if (captureInFlight.get()) {
                                    it.activeOperation
                                } else {
                                    ActiveOperation.LIVE_RUNNING
                                },
                            )
                        }
                    }

                    if (captureInFlight.get() || liveAnalysisInFlight.get()) return@LiveVideoDecoder
                    if (image.format != ImageFormat.YUV_420_888) return@LiveVideoDecoder
                    val planes = image.planes
                    if (planes.size < 3) return@LiveVideoDecoder

                    val crop = image.cropRect
                    val cropLeft = (crop.left.coerceAtLeast(0)) and 1.inv()
                    val cropTop = (crop.top.coerceAtLeast(0)) and 1.inv()
                    val rawWidth = (crop.width().coerceAtMost(image.width - cropLeft)) and 1.inv()
                    val rawHeight = (crop.height().coerceAtMost(image.height - cropTop)) and 1.inv()
                    if (rawWidth <= 0 || rawHeight <= 0) return@LiveVideoDecoder

                    val now = SystemClock.elapsedRealtime()
                    val currentSettings = container.settingsStore.current
                    val yPlane = planes[0]
                    // Zero-allocation Y-plane pre-gating before copying full NV21/chroma arrays.
                    val decision = sceneChangeDetector.evaluateYPlane(
                        yBuffer = yPlane.buffer,
                        rowStride = yPlane.rowStride,
                        pixelStride = yPlane.pixelStride,
                        cropLeft = cropLeft,
                        cropTop = cropTop,
                        width = rawWidth,
                        height = rawHeight,
                        nowMs = now,
                        minIntervalMs = currentSettings.liveIntervalMs,
                        smartGatingEnabled = currentSettings.smartFrameGating,
                        sensitivity = currentSettings.sceneSensitivity,
                    )

                    if (!decision.shouldAnalyze) {
                        if (decision.reason == YuvSceneChangeDetector.TriggerReason.SKIPPED_STATIC ||
                            decision.reason == YuvSceneChangeDetector.TriggerReason.SKIPPED_MOVING
                        ) {
                            container.stateHolder.update {
                                it.copy(smartSkippedFrames = it.smartSkippedFrames + 1)
                            }
                        }
                        return@LiveVideoDecoder
                    }

                    if (!liveAnalysisInFlight.compareAndSet(false, true)) return@LiveVideoDecoder
                    val extracted = try {
                        YuvFrameConverter.extractFrame(image)
                    } catch (_: Exception) {
                        null
                    }
                    if (extracted == null) {
                        liveAnalysisInFlight.set(false)
                        return@LiveVideoDecoder
                    }
                    sceneChangeDetector.markAnalyzed(extracted, now)

                    frameScope.launch(Dispatchers.Default) {
                        try {
                            processLiveFrame(visor, extracted, modeOverride)
                        } finally {
                            liveAnalysisInFlight.set(false)
                        }
                    }
                }.use { decoder ->
                    visor.camera.live(config)
                        .flowOn(Dispatchers.Default)
                        .collect { sample ->
                            decoder.decode(sample)
                        }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: KitException) {
            if (!liveStoppedByUser.get()) {
                val reason = localizedLiveFailureReason(e)
                val msg = getString(R.string.spoken_live_ended_reason, reason)
                container.earconPlayer.play(Earcon.ALERT)
                speechOut.cueError(container.settingsStore.current.hapticFeedback)
                container.stateHolder.recordAnnouncement(msg, AnalysisSource.SYSTEM, addToHistory = false)
                speechOut.speak(visorFlow.value, msg, container.settingsStore.current)
            }
        } catch (e: Exception) {
            if (!liveStoppedByUser.get()) {
                Log.w(TAG, "Live stream error: ${e.javaClass.simpleName}")
                val msg = getString(R.string.spoken_live_ended_reason, getString(R.string.reason_generic))
                container.earconPlayer.play(Earcon.ALERT)
                speechOut.cueError(container.settingsStore.current.hapticFeedback)
                container.stateHolder.recordAnnouncement(msg, AnalysisSource.SYSTEM, addToHistory = false)
                speechOut.speak(visorFlow.value, msg, container.settingsStore.current)
            }
        } finally {
            if (liveJob === myJob) {
                liveJob = null
                liveAnalysisInFlight.set(false)
                container.stateHolder.update {
                    it.copy(
                        isLiveRunning = false,
                        activeLiveAudioRoute = if (it.isGeminiLiveActive) it.activeLiveAudioRoute else null,
                        activeOperation = when {
                            captureInFlight.get() -> it.activeOperation
                            it.isGeminiLiveActive -> ActiveOperation.GEMINI_LIVE_RUNNING
                            else -> ActiveOperation.IDLE
                        },
                    )
                }
            }
        }
    }

    private suspend fun processLiveFrame(
        visor: Visor,
        frame: CapturedYuvFrame,
        modeOverride: LiveAnalysisMode?,
    ) {
        val settings = container.settingsStore.current
        container.stateHolder.update { it.copy(liveAnalysisCount = it.liveAnalysisCount + 1) }

        val outcome = container.visionAnalyzer.analyzeLiveFrame(frame, modeOverride)
        if (outcome.vlmFallbackTriggered) {
            if (liveVlmFallbackNotified.compareAndSet(false, true)) {
                val notice = getString(R.string.spoken_live_vlm_fallback_notice)
                container.earconPlayer.play(Earcon.ALERT)
                container.stateHolder.recordAnnouncement(notice, AnalysisSource.SYSTEM, addToHistory = false)
                if (!container.stateHolder.current.visorAssistantListening) {
                    speechOut.speak(visor, notice, settings, isLiveCameraActive = true)
                }
            }
        } else if (outcome.source == AnalysisSource.VLM_LIVE) {
            liveVlmFallbackNotified.set(false)
        }

        // Stay silent while Visor 4.3.0+ assistant mic is actively listening.
        if (container.stateHolder.current.visorAssistantListening) return

        val spoken = outcome.text
        if (!spoken.isNullOrBlank() && deduplicator.shouldSpeak(spoken)) {
            if (outcome.source == AnalysisSource.TRANSLATE_LIVE) {
                container.earconPlayer.play(Earcon.TRANSLATE)
            }
            container.stateHolder.recordAnnouncement(
                text = spoken,
                source = outcome.source,
                backendLabel = outcome.backendLabel,
            )
            speechOut.speak(
                visor = visor,
                text = spoken,
                settings = settings,
                interruptPhoneTts = false,
                isLiveCameraActive = true,
            )
            speechOut.lastUsedLiveRouteLabel?.let { route ->
                container.stateHolder.update { it.copy(activeLiveAudioRoute = route) }
            }
        }
    }

    // -------------------------------------------------------------------------
    // Mode 3: Gemini Live (Astra Cloud) Full-Duplex Audio + Video
    // -------------------------------------------------------------------------

    private suspend fun startGeminiLive() = liveLifecycleMutex.withLock {
        startGeminiLiveUnlocked()
    }

    private suspend fun startGeminiLiveUnlocked() {
        if (geminiLiveJob?.isActive == true) return
        cancelFallbackJob()
        stopLiveVisionUnlocked()
        stopVoiceTranslateUnlocked()
        // Never allow Android TTS to talk over Gemini LiveAudioPlayout.
        speechOut.stop()

        val settings = container.settingsStore.current
        if (!checkXrGuardrailBeforeStart(settings)) return

        val quotaSnapshot = container.geminiQuotaStore.refresh()
        if (quotaSnapshot.autoFallbackOnDailyBudget && quotaSnapshot.isDailyBudgetExceeded) {
            val fallbackMode = pickLocalFallbackMode()
            val msg = getString(R.string.spoken_gemini_daily_budget_reached)
            container.earconPlayer.play(Earcon.ALERT)
            speechOut.cueError(settings.hapticFeedback)
            container.stateHolder.recordAnnouncement(msg, AnalysisSource.SYSTEM, addToHistory = false)
            speechOut.speak(visorFlow.value, msg, settings)
            startLiveVisionUnlocked(announceStart = false, overrideMode = fallbackMode)
            return
        }

        val apiKey = container.settingsStore.loadGeminiLiveApiKey().orEmpty().trim()
        if (apiKey.isEmpty()) {
            val msg = getString(R.string.spoken_gemini_live_no_api_key)
            container.earconPlayer.play(Earcon.ALERT)
            speechOut.cueError(settings.hapticFeedback)
            container.stateHolder.recordAnnouncement(msg, AnalysisSource.SYSTEM, addToHistory = false)
            speechOut.speak(visorFlow.value, msg, settings)
            return
        }

        val visor = visorFlow.value
        if (visor == null) {
            val msg = getString(R.string.spoken_visor_missing)
            container.earconPlayer.play(Earcon.ALERT)
            speechOut.cueError(settings.hapticFeedback)
            container.stateHolder.recordAnnouncement(msg, AnalysisSource.SYSTEM, addToHistory = false)
            speechOut.speak(null, msg, settings)
            return
        }

        if (Scope.CAMERA !in container.stateHolder.current.grantedScopes) {
            val freshScopes = runCatching { visor.scopes() }.getOrDefault(emptySet())
            container.stateHolder.update { it.copy(grantedScopes = freshScopes) }
            if (Scope.CAMERA !in freshScopes) {
                val msg = getString(R.string.spoken_scope_camera_missing)
                container.earconPlayer.play(Earcon.ALERT)
                speechOut.cueError(settings.hapticFeedback)
                container.stateHolder.recordAnnouncement(msg, AnalysisSource.SYSTEM, addToHistory = false)
                speechOut.speak(visor, msg, settings)
                return
            }
        }

        refreshAudioOutputRouteState()
        if (Scope.SETTINGS in container.stateHolder.current.grantedScopes) {
            withTimeoutOrNull(SETTINGS_RPC_TIMEOUT_MS) {
                ensureGlassesCaptureAudioAllowed(visor)
            }
        }

        container.earconPlayer.play(Earcon.LIVE_START)
        speechOut.cueLiveStarted(settings.hapticFeedback)
        geminiStoppedByUser.set(false)
        geminiFrameEncodingInFlight.set(false)
        lastGeminiVideoEncodeMs.set(0L)

        container.stateHolder.update {
            it.copy(
                activeOperation = ActiveOperation.GEMINI_LIVE_RUNNING,
                geminiLiveState = GeminiLiveState.Connecting,
                geminiLiveTranscript = null,
                geminiLiveStats = GeminiLiveStats(),
                livePausedReason = null,
            )
        }

        val job = serviceScope.launch(Dispatchers.Default, start = CoroutineStart.LAZY) {
            runGeminiLiveSession(visor, apiKey, settings)
        }
        geminiLiveJob = job
        job.start()
    }

    private suspend fun stopGeminiLive(announce: Boolean) = liveLifecycleMutex.withLock {
        stopGeminiLiveUnlockedWithAnnouncement(announce)
    }

    private suspend fun stopGeminiLiveUnlockedWithAnnouncement(announce: Boolean) {
        val wasRunning = container.stateHolder.current.isGeminiLiveActive || geminiLiveJob?.isActive == true
        cancelFallbackJob()
        stopGeminiLiveUnlocked(resetState = true)
        if (wasRunning && announce) {
            val settings = container.settingsStore.current
            container.earconPlayer.play(Earcon.LIVE_STOP)
            speechOut.cueLiveStopped(settings.hapticFeedback)
            val msg = getString(R.string.spoken_gemini_live_stopped)
            container.stateHolder.recordAnnouncement(msg, AnalysisSource.SYSTEM, addToHistory = false)
            speechOut.speak(visorFlow.value, msg, settings)
        }
    }

    private suspend fun stopGeminiLiveUnlocked(resetState: Boolean) {
        geminiStoppedByUser.set(true)
        activeGeminiClient.getAndSet(null)?.close()
        val previous = geminiLiveJob
        geminiLiveJob = null
        previous?.cancelAndJoin()
        geminiFrameEncodingInFlight.set(false)
        if (resetState) {
            container.stateHolder.update {
                it.copy(
                    geminiLiveState = GeminiLiveState.Idle,
                    activeOperation = if (captureInFlight.get()) it.activeOperation else ActiveOperation.IDLE,
                )
            }
        }
    }

    private suspend fun runGeminiLiveSession(
        visor: Visor,
        apiKey: String,
        settings: AppSettings,
    ) {
        val myJob = currentCoroutineContext()[Job]
        val systemLang = settings.appLanguage.englishName()
        val liveConfig = GeminiLiveConfig(
            apiKey = apiKey,
            model = settings.geminiLiveModel,
            voice = settings.geminiLiveVoice,
            persona = settings.geminiLivePersona,
            targetLanguageName = settings.targetLanguage.englishName,
            enableVision = settings.geminiLiveEnableVision,
            enableGoogleSearch = settings.geminiLiveGoogleSearch,
            bargeInEnabled = settings.geminiLiveBargeIn,
            systemLanguageName = systemLang,
        )

        val fallbackRequested = AtomicBoolean(false)
        val quotaExceededHit = AtomicBoolean(false)
        val budgetExceededHit = AtomicBoolean(false)
        val backendTag = "Gemini Live (${liveConfig.model})"
        val liveChannel = settings.liveAudioChannel
        val useVdkTtsOutput = liveChannel == LiveAudioChannel.GLASSES_VDK_TTS
        val vdkSentenceQueue = if (useVdkTtsOutput) Channel<String>(Channel.UNLIMITED) else null
        var sessionStartedRecorded = false
        var lastDurationFlushElapsedMs = 0L

        if (useVdkTtsOutput) {
            container.stateHolder.update {
                it.copy(activeLiveAudioRoute = getString(R.string.live_route_vdk_tts))
            }
        }

        val client = GeminiLiveClient(
            config = liveConfig,
            playout = LiveAudioPlayout(
                context = applicationContext,
                liveAudioChannel = liveChannel,
                commRouter = container.communicationAudioRouter,
                onActiveRouteChanged = { route ->
                    container.stateHolder.update { it.copy(activeLiveAudioRoute = route) }
                },
            ),
            onToolCall = { name, argsJson ->
                if (name == GeminiLiveClient.TOOL_VISION_RECALL_MEMORY) {
                    val parsedArgs = runCatching { JSONObject(argsJson) }.getOrNull()
                    val query = parsedArgs?.optString("query").orEmpty().trim().take(512)
                    val limit = (parsedArgs?.optInt("limit", VisualMemoryStore.DEFAULT_SEARCH_LIMIT)
                        ?: VisualMemoryStore.DEFAULT_SEARCH_LIMIT).coerceIn(1, 10)
                    val context = container.visualMemoryStore.formatContextForRecall(
                        query = query,
                        maxEntries = limit,
                        languageTag = container.settingsStore.current.appLanguage.resolveLocale().language,
                    )
                    if (context.isBlank()) {
                        "No recent visual observations are stored in memory yet." to false
                    } else {
                        context to false
                    }
                } else {
                    "Unsupported tool: $name" to true
                }
            },
            onTurnFinished = { transcript ->
                val summary = transcript.assistantText.ifBlank { transcript.userText }
                if (summary.isNotBlank()) {
                    container.visualMemoryStore.record(
                        description = summary,
                        mode = "GEMINI_LIVE",
                        backendLabel = backendTag,
                    )
                    container.stateHolder.recordAnnouncement(
                        text = summary,
                        source = AnalysisSource.GEMINI_LIVE,
                        backendLabel = backendTag,
                    )
                }
            },
            onOutputSentence = if (vdkSentenceQueue != null) {
                { sentence ->
                    vdkSentenceQueue.trySend(sentence)
                }
            } else {
                null
            },
            onBargeIn = {
                if (vdkSentenceQueue != null) {
                    while (vdkSentenceQueue.tryReceive().isSuccess) {
                        // Discard queued VDK sentences immediately on barge-in.
                    }
                    speechOut.stop()
                }
                serviceScope.launch(Dispatchers.IO) {
                    container.earconPlayer.play(Earcon.BARGE_IN)
                }
            },
            onUsageReported = { promptDelta, responseDelta, _, totalDelta ->
                val updatedQuota = container.geminiQuotaStore.recordTokens(
                    promptDelta = promptDelta,
                    responseDelta = responseDelta,
                    totalDelta = totalDelta,
                )
                if (updatedQuota.autoFallbackOnDailyBudget &&
                    updatedQuota.isDailyBudgetExceeded &&
                    !geminiStoppedByUser.get() &&
                    fallbackRequested.compareAndSet(false, true)
                ) {
                    budgetExceededHit.set(true)
                    Log.i(TAG, "Gemini Live daily token budget reached; falling back to Astra Local")
                    fallbackJob = serviceScope.launch {
                        triggerGeminiLiveFallbackToAstraLocal(
                            customMessage = getString(R.string.spoken_gemini_daily_budget_reached),
                        )
                    }
                }
            },
            onQuotaExceeded = { reason ->
                quotaExceededHit.set(true)
                container.geminiQuotaStore.recordQuotaError(reason)
                Log.w(TAG, "Gemini Live quota/rate limit exceeded: $reason")
            },
            onSessionFallbackNeeded = { reason ->
                if (!geminiStoppedByUser.get() && fallbackRequested.compareAndSet(false, true)) {
                    Log.w(TAG, "Gemini Live fallback requested: $reason")
                    val customMsg = when {
                        budgetExceededHit.get() -> getString(R.string.spoken_gemini_daily_budget_reached)
                        quotaExceededHit.get() -> getString(R.string.spoken_gemini_quota_exceeded_fallback)
                        else -> null
                    }
                    fallbackJob = serviceScope.launch {
                        triggerGeminiLiveFallbackToAstraLocal(customMessage = customMsg)
                    }
                }
            },
        )
        activeGeminiClient.set(client)

        val cameraConfig = LiveConfig {
            quality = LiveQuality.LOW
            frameRate = 7
            audio = true
        }

        try {
            coroutineScope {
                val sessionScope = this

                // Mirror Gemini Live state, live transcripts, telemetry, and duration into state/quota.
                // Cancelled explicitly in finally so a clean visor.camera.live() EOF never hangs coroutineScope.
                val mirrorJobs = mutableListOf(
                    launch {
                        client.state.collect { state ->
                            container.stateHolder.update { it.copy(geminiLiveState = state) }
                        }
                    },
                    launch {
                        client.currentTranscript.collect { transcript ->
                            container.stateHolder.update { it.copy(geminiLiveTranscript = transcript) }
                        }
                    },
                    launch {
                        client.stats.collect { stats ->
                            container.stateHolder.update { it.copy(geminiLiveStats = stats) }
                        }
                    },
                )
                if (vdkSentenceQueue != null) {
                    mirrorJobs.add(
                        launch {
                            for (sentence in vdkSentenceQueue) {
                                val cleaned = VisionPrompts.cleanForSpeech(sentence)
                                if (cleaned.isNotBlank()) {
                                    speechOut.speak(
                                        visor = visor,
                                        text = cleaned,
                                        settings = container.settingsStore.current,
                                        interruptPhoneTts = false,
                                        isLiveCameraActive = true,
                                    )
                                    speechOut.lastUsedLiveRouteLabel?.let { route ->
                                        container.stateHolder.update { it.copy(activeLiveAudioRoute = route) }
                                    }
                                }
                            }
                        },
                    )
                }

                try {
                    client.start()
                    sessionStartedRecorded = true
                    lastDurationFlushElapsedMs = SystemClock.elapsedRealtime()
                    container.geminiQuotaStore.recordSessionStarted()
                    mirrorJobs.add(
                        launch {
                            while (isActive) {
                                delay(GEMINI_DURATION_FLUSH_INTERVAL_MS)
                                val nowElapsed = SystemClock.elapsedRealtime()
                                val deltaSec = ((nowElapsed - lastDurationFlushElapsedMs) / 1_000L).coerceAtLeast(0L)
                                if (deltaSec > 0L) {
                                    lastDurationFlushElapsedMs = nowElapsed
                                    container.geminiQuotaStore.recordSessionDurationSeconds(deltaSec)
                                }
                            }
                        },
                    )

                    LiveVideoDecoder { image, _ ->
                        if (!liveConfig.enableVision) return@LiveVideoDecoder
                        val now = SystemClock.elapsedRealtime()
                        if (now - lastGeminiVideoEncodeMs.get() < GEMINI_VIDEO_ENCODE_INTERVAL_MS) return@LiveVideoDecoder
                        if (!geminiFrameEncodingInFlight.compareAndSet(false, true)) return@LiveVideoDecoder

                        val extracted = try {
                            YuvFrameConverter.extractFrame(image)
                        } catch (_: Exception) {
                            null
                        }
                        if (extracted == null) {
                            geminiFrameEncodingInFlight.set(false)
                            return@LiveVideoDecoder
                        }
                        lastGeminiVideoEncodeMs.set(now)
                        // Encode JPEG off the live decoder thread so glasses audio decoding stays glitch-free.
                        sessionScope.launch(Dispatchers.Default) {
                            try {
                                val jpeg = YuvFrameConverter.toJpeg(
                                    frame = extracted,
                                    maxDimension = GEMINI_VIDEO_MAX_DIM,
                                    quality = GEMINI_VIDEO_JPEG_QUALITY,
                                )
                                client.updateLatestVideoFrame(jpeg)
                            } finally {
                                geminiFrameEncodingInFlight.set(false)
                            }
                        }
                    }.use { videoDecoder ->
                        LiveAudioDecoder { samples, sampleRate, channels, _ ->
                            client.pushGlassesAudio(samples, sampleRate, channels)
                        }.use { audioDecoder ->
                            visor.camera.live(cameraConfig)
                                .flowOn(Dispatchers.Default)
                                .collect { sample ->
                                    videoDecoder.decode(sample)
                                    audioDecoder.decode(sample)
                                }
                        }
                    }
                } finally {
                    mirrorJobs.forEach { it.cancel() }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: KitException) {
            if (!geminiStoppedByUser.get() && !fallbackRequested.get()) {
                val reason = localizedLiveFailureReason(e)
                val msg = getString(R.string.spoken_live_ended_reason, reason)
                container.earconPlayer.play(Earcon.ALERT)
                speechOut.cueError(container.settingsStore.current.hapticFeedback)
                container.stateHolder.recordAnnouncement(msg, AnalysisSource.SYSTEM, addToHistory = false)
                speechOut.speak(visorFlow.value, msg, container.settingsStore.current)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Gemini Live session ended: ${e.javaClass.simpleName}")
            if (!geminiStoppedByUser.get() && fallbackRequested.compareAndSet(false, true)) {
                val customMsg = when {
                    budgetExceededHit.get() -> getString(R.string.spoken_gemini_daily_budget_reached)
                    quotaExceededHit.get() -> getString(R.string.spoken_gemini_quota_exceeded_fallback)
                    else -> null
                }
                fallbackJob = serviceScope.launch { triggerGeminiLiveFallbackToAstraLocal(customMessage = customMsg) }
            }
        } finally {
            if (sessionStartedRecorded && lastDurationFlushElapsedMs > 0L) {
                val remainingSec = ((SystemClock.elapsedRealtime() - lastDurationFlushElapsedMs) / 1_000L).coerceAtLeast(0L)
                if (remainingSec > 0L) {
                    container.geminiQuotaStore.recordSessionDurationSeconds(remainingSec)
                }
            }
            vdkSentenceQueue?.close()
            activeGeminiClient.compareAndSet(client, null)
            runCatching { client.close() }
            if (geminiLiveJob === myJob) {
                geminiLiveJob = null
                geminiFrameEncodingInFlight.set(false)
                if (!fallbackRequested.get()) {
                    container.stateHolder.update {
                        it.copy(
                            activeLiveAudioRoute = if (it.isLiveRunning) it.activeLiveAudioRoute else null,
                            geminiLiveState = if (it.geminiLiveState is GeminiLiveState.Error) it.geminiLiveState else GeminiLiveState.Idle,
                            activeOperation = when {
                                captureInFlight.get() -> it.activeOperation
                                it.isLiveRunning -> ActiveOperation.LIVE_RUNNING
                                else -> ActiveOperation.IDLE
                            },
                        )
                    }
                }
            }
        }
    }

    private suspend fun triggerGeminiLiveFallbackToAstraLocal(
        customMessage: String? = null,
    ) = liveLifecycleMutex.withLock {
        val currentFallback = currentCoroutineContext()[Job]
        try {
            if (geminiStoppedByUser.get()) return@withLock
            stopGeminiLiveUnlocked(resetState = true)
            val settings = container.settingsStore.current
            container.earconPlayer.play(Earcon.ALERT)
            speechOut.cueError(settings.hapticFeedback)

            val fallbackMode = pickLocalFallbackMode()
            val msg = customMessage ?: if (fallbackMode == LiveAnalysisMode.HYBRID_VLM) {
                getString(R.string.spoken_gemini_live_fallback_hybrid)
            } else {
                getString(R.string.spoken_gemini_live_fallback_ocr)
            }
            container.stateHolder.recordAnnouncement(msg, AnalysisSource.SYSTEM, addToHistory = false)
            speechOut.speak(visorFlow.value, msg, settings)

            startLiveVisionUnlocked(announceStart = false, overrideMode = fallbackMode)
        } finally {
            if (fallbackJob === currentFallback) {
                fallbackJob = null
            }
        }
    }

    private fun pickLocalFallbackMode(): LiveAnalysisMode {
        val aiCoreReady = container.aiCoreEngine.state.value is AiCoreState.Ready &&
            !container.hybridRouter.isScreenLocked.value
        val liteRtVisionReady = (container.liteRtLmEngine.state.value as? LiteRtState.Ready)?.supportsVision == true
        return if (aiCoreReady || liteRtVisionReady) {
            LiveAnalysisMode.HYBRID_VLM
        } else {
            LiveAnalysisMode.OCR
        }
    }

    // -------------------------------------------------------------------------
    // Mode 4: Offline Voice Live Translate (Scope.MICROPHONE -> voice.transcripts)
    // -------------------------------------------------------------------------

    private suspend fun startVoiceLiveTranslate(announceStart: Boolean = true) = liveLifecycleMutex.withLock {
        startVoiceLiveTranslateUnlocked(announceStart = announceStart)
    }

    private suspend fun startVoiceLiveTranslateUnlocked(announceStart: Boolean = true) {
        if (voiceTranslateJob?.isActive == true) return
        stopGeminiLiveUnlocked(resetState = true)

        val settings = container.settingsStore.current
        if (!checkXrGuardrailBeforeStart(settings)) return

        val visor = visorFlow.value
        if (visor == null) {
            val msg = getString(R.string.spoken_visor_missing)
            container.earconPlayer.play(Earcon.ALERT)
            container.stateHolder.recordAnnouncement(msg, AnalysisSource.SYSTEM, addToHistory = false)
            speechOut.speak(null, msg, settings)
            return
        }

        if (Scope.MICROPHONE !in container.stateHolder.current.grantedScopes) {
            val msg = getString(R.string.spoken_scope_microphone_missing)
            container.earconPlayer.play(Earcon.ALERT)
            speechOut.cueError(settings.hapticFeedback)
            container.stateHolder.recordAnnouncement(msg, AnalysisSource.SYSTEM, addToHistory = false)
            speechOut.speak(visor, msg, settings)
            return
        }

        container.earconPlayer.play(Earcon.TRANSLATE)
        container.stateHolder.update {
            it.copy(
                voiceTranslateActive = true,
                livePausedReason = null,
            )
        }

        if (announceStart) {
            val msg = getString(R.string.spoken_voice_translate_started, settings.targetLanguage.nativeName)
            container.stateHolder.recordAnnouncement(msg, AnalysisSource.SYSTEM, addToHistory = false)
            serviceScope.launch { speechOut.speak(visor, msg, container.settingsStore.current) }
        }

        val job = serviceScope.launch(Dispatchers.Default, start = CoroutineStart.LAZY) {
            runVoiceLiveTranslate(visor)
        }
        voiceTranslateJob = job
        job.start()
    }

    private suspend fun runVoiceLiveTranslate(visor: Visor) {
        val myJob = currentCoroutineContext()[Job]
        try {
            visor.voice.transcripts()
                .catch { e ->
                    Log.w(TAG, "voice.transcripts ended: ${(e as? KitException)?.code ?: e.javaClass.simpleName}")
                    val msg = getString(R.string.spoken_voice_translate_ended)
                    container.earconPlayer.play(Earcon.ALERT)
                    container.stateHolder.recordAnnouncement(msg, AnalysisSource.SYSTEM, addToHistory = false)
                    speechOut.speak(visorFlow.value, msg, container.settingsStore.current)
                }
                .collect { transcript ->
                    if (transcript.partial || transcript.text.isBlank()) return@collect
                    if (container.stateHolder.current.visorAssistantListening) return@collect
                    val target = container.settingsStore.current.targetLanguage
                    container.earconPlayer.play(Earcon.TRANSLATE)
                    val sentenceFlow = container.liveTranslator.translateSpoken(
                        utterance = transcript.text,
                        target = target,
                        hybridRouter = container.hybridRouter,
                    )
                    val spoken = try {
                        speechOut.speakStreaming(
                            visor = visor,
                            sentences = sentenceFlow,
                            settings = container.settingsStore.current,
                            flushFirst = true,
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w(TAG, "Voice translate failed: ${e.javaClass.simpleName}")
                        ""
                    }
                    if (spoken.isNotBlank()) {
                        val backend = container.hybridRouter.lastStats.value?.backendLabel ?: "Hybrid AI"
                        container.stateHolder.recordAnnouncement(
                            text = spoken,
                            source = AnalysisSource.TRANSLATE_VOICE,
                            backendLabel = backend,
                        )
                    }
                }
        } finally {
            if (voiceTranslateJob === myJob) {
                voiceTranslateJob = null
                container.stateHolder.update { it.copy(voiceTranslateActive = false) }
            }
        }
    }

    private suspend fun stopVoiceLiveTranslate(announce: Boolean) = liveLifecycleMutex.withLock {
        stopVoiceLiveTranslateUnlockedWithAnnouncement(announce)
    }

    private suspend fun stopVoiceLiveTranslateUnlockedWithAnnouncement(announce: Boolean) {
        val wasActive = container.stateHolder.current.voiceTranslateActive || voiceTranslateJob?.isActive == true
        stopVoiceTranslateUnlocked()
        if (wasActive && announce) {
            val settings = container.settingsStore.current
            container.earconPlayer.play(Earcon.LIVE_STOP)
            val msg = getString(R.string.spoken_voice_translate_stopped)
            container.stateHolder.recordAnnouncement(msg, AnalysisSource.SYSTEM, addToHistory = false)
            speechOut.speak(visorFlow.value, msg, settings)
        }
    }

    private suspend fun stopVoiceTranslateUnlocked() {
        val previous = voiceTranslateJob
        voiceTranslateJob = null
        previous?.cancelAndJoin()
        container.stateHolder.update { it.copy(voiceTranslateActive = false) }
    }

    private fun restoreIdleOrLiveOperation() {
        container.stateHolder.update {
            it.copy(
                activeOperation = when {
                    it.isGeminiLiveActive -> ActiveOperation.GEMINI_LIVE_RUNNING
                    it.isLiveRunning -> ActiveOperation.LIVE_RUNNING
                    else -> ActiveOperation.IDLE
                },
            )
        }
    }

    private fun localizedLiveFailureReason(e: KitException): String {
        if (e.code == ErrorCode.NOT_CONNECTED) return getString(R.string.reason_not_connected)
        if (e.code == ErrorCode.VISOR_GONE) return getString(R.string.reason_visor_gone)
        return when (e.reason) {
            "in_case" -> getString(R.string.reason_in_case)
            "wifi_off" -> getString(R.string.reason_wifi_off)
            "wifi_direct_denied" -> getString(R.string.reason_wifi_direct_denied)
            "wifi_busy" -> getString(R.string.reason_wifi_busy)
            "vpn" -> getString(R.string.reason_vpn)
            "stopped" -> getString(R.string.reason_stopped)
            else -> getString(R.string.reason_generic)
        }
    }

    // -------------------------------------------------------------------------
    // Screen lock/unlock receiver & unified foreground notification
    // -------------------------------------------------------------------------

    private fun registerScreenReceiver() {
        if (receiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        ContextCompat.registerReceiver(
            this,
            screenReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        receiverRegistered = true
    }

    private fun unregisterScreenReceiver() {
        if (!receiverRegistered) return
        runCatching { unregisterReceiver(screenReceiver) }
        receiverRegistered = false
    }

    private fun registerTapAndHoldReceiver() {
        if (tapAndHoldReceiverRegistered) return
        val filter = IntentFilter(VISOR_TAP_AND_HOLD_ACTION)
        ContextCompat.registerReceiver(
            this,
            tapAndHoldReceiver,
            filter,
            ContextCompat.RECEIVER_EXPORTED,
        )
        tapAndHoldReceiverRegistered = true
    }

    private fun unregisterTapAndHoldReceiver() {
        if (!tapAndHoldReceiverRegistered) return
        runCatching { unregisterReceiver(tapAndHoldReceiver) }
        tapAndHoldReceiverRegistered = false
    }

    private fun handleVisorTapAndHoldBroadcast() {
        if (stopping.get()) return
        val action = container.settingsStore.current.visorHoldIntentAction
        if (action == HoldIntentAction.OFF) return

        val now = SystemClock.elapsedRealtime()
        val prev = lastHoldIntentMs.get()
        if (now - prev < GESTURE_DEBOUNCE_MS || !lastHoldIntentMs.compareAndSet(prev, now)) {
            return
        }

        Log.i(TAG, "Received Visor TAP_AND_HOLD broadcast -> $action")
        serviceScope.launch {
            when (action) {
                HoldIntentAction.DESCRIBE_SCENE -> captureAndAnalyze(PhotoAnalysisMode.DESCRIBE_SCENE)
                HoldIntentAction.READ_TEXT -> captureAndAnalyze(PhotoAnalysisMode.READ_TEXT)
                HoldIntentAction.TRANSLATE_PHOTO -> captureAndAnalyze(PhotoAnalysisMode.TRANSLATE_TEXT)
                HoldIntentAction.TOGGLE_LIVE -> toggleLiveVision()
                HoldIntentAction.TOGGLE_GEMINI_LIVE -> toggleGeminiLive()
                HoldIntentAction.OFF -> Unit
            }
        }
    }

    private fun createNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notif_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = getString(R.string.notif_channel_desc)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun promoteToForeground() {
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(), fgsType)
    }

    private fun updateNotification() {
        if (stopping.get() || !initialized.get()) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        manager.notify(NOTIFICATION_ID, buildNotification())
    }

    private fun buildNotification(): Notification {
        val ui = container.stateHolder.current
        val settings = container.settingsStore.current
        val serverState = container.openAiLocalServer.state.value
        val liteRtState = container.liteRtLmEngine.state.value

        val modelLabel = when (liteRtState) {
            is LiteRtState.Ready -> liteRtState.modelFileName
            is LiteRtState.Loading -> getString(R.string.litert_status_loading, liteRtState.modelFileName, liteRtState.backendLabel)
            else -> getString(R.string.litert_status_idle)
        }

        val anyLiveActive = ui.isLiveRunning || ui.isGeminiLiveActive || ui.voiceTranslateActive

        val title = when {
            ui.isBusyCapture -> getString(R.string.notif_title_busy)
            ui.isGeminiLiveActive -> getString(R.string.notif_title_gemini_live)
            ui.voiceTranslateActive -> getString(R.string.notif_title_voice_translate)
            ui.isLiveRunning -> getString(R.string.notif_title_live)
            else -> getString(R.string.notif_title_idle)
        }

        val serverSummary = when (serverState) {
            is ServerState.Running -> serverState.baseUrl
            is ServerState.Error -> getString(R.string.server_status_error, serverState.message)
            else -> getString(R.string.server_status_stopped)
        }

        val body = when {
            ui.isGeminiLiveActive -> getString(R.string.notif_body_gemini_live, settings.geminiLiveModel)
            ui.voiceTranslateActive -> getString(R.string.notif_body_voice_translate, settings.targetLanguage.nativeName)
            ui.isLiveRunning && settings.liveMode == LiveAnalysisMode.OCR ->
                getString(R.string.notif_body_live_ocr, serverSummary)
            ui.isLiveRunning && settings.liveMode == LiveAnalysisMode.LIVE_TRANSLATE_CAMERA ->
                getString(R.string.notif_body_live_translate, settings.targetLanguage.nativeName)
            ui.isLiveRunning ->
                getString(R.string.notif_body_live_vlm, serverSummary)
            serverState is ServerState.Running ->
                getString(R.string.notif_body_running, serverState.baseUrl, modelLabel)
            serverState is ServerState.Starting ->
                getString(R.string.notif_body_starting)
            else -> serverSummary
        }

        val openPending = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        val describePending = servicePendingIntent(1, ACTION_DESCRIBE_SCENE, foreground = true)
        val livePending = servicePendingIntent(
            2,
            if (anyLiveActive) ACTION_STOP_LIVE else ACTION_START_LIVE,
            foreground = !anyLiveActive,
        )
        val stopPending = servicePendingIntent(3, ACTION_STOP_SERVICE, foreground = false)

        val liveLabel = if (anyLiveActive) {
            getString(R.string.notif_action_live_stop)
        } else {
            getString(R.string.notif_action_live_start)
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_aivision)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(openPending)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .addAction(0, getString(R.string.notif_action_describe), describePending)
            .addAction(0, liveLabel, livePending)
            .addAction(0, getString(R.string.notif_action_stop), stopPending)
            .build()
    }

    private fun servicePendingIntent(
        requestCode: Int,
        action: String,
        foreground: Boolean = false,
    ): PendingIntent {
        val intent = Intent(this, AiVisionService::class.java).setAction(action)
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        return if (foreground) {
            PendingIntent.getForegroundService(this, requestCode, intent, flags)
        } else {
            PendingIntent.getService(this, requestCode, intent, flags)
        }
    }

    private data class OpenSessionKey(
        val visorVersion: String,
        val granted: Set<Scope>,
        val topics: Set<String>,
    )

    private data class NotificationSnapshot(
        val serverState: ServerState,
        val liteRtState: LiteRtState,
        val isLiveRunning: Boolean,
        val isGeminiLiveActive: Boolean,
        val voiceTranslateActive: Boolean,
        val isBusyCapture: Boolean,
        val liveMode: LiveAnalysisMode,
    )

    private class SessionClosedSignal : Exception()

    companion object {
        private const val TAG = "AiVisionService"
        private const val CHANNEL_ID = "visor_ai_vision_service"
        private const val NOTIFICATION_ID = 8765

        private const val HD_OCR_MAX_DIM = 1600
        private const val GEMINI_VIDEO_MAX_DIM = 640
        private const val GEMINI_VIDEO_JPEG_QUALITY = 75
        private const val GEMINI_VIDEO_ENCODE_INTERVAL_MS = 950L
        private const val GEMINI_DURATION_FLUSH_INTERVAL_MS = 15_000L

        private const val MOTION_RATE_HZ = 10
        private const val CRITICAL_BATTERY_PERCENT = 10

        private const val VOICE_AI_TIMEOUT_MS = 17_000L
        private const val ASSISTANT_TOOL_TIMEOUT_MS = 13_500L
        private const val VOICE_COLD_CONNECT_TIMEOUT_MS = 6_000L
        private const val SETTINGS_RPC_TIMEOUT_MS = 2_500L

        private const val KEY_MUSIC_CONCURRENCY = "music_concurrency_enabled"
        private const val KEY_AUDIO_PLAYBACK_DURING_CAPTURE = "audio_playback_during_capture_enabled"
        private val CAPTURE_AUDIO_SETTING_KEYS = listOf(
            KEY_MUSIC_CONCURRENCY,
            KEY_AUDIO_PLAYBACK_DURING_CAPTURE,
        )

        private const val GESTURE_DEBOUNCE_MS = 1_200L
        private const val INITIAL_RECONNECT_MS = 1_500L
        private const val MAX_RECONNECT_MS = 15_000L
        private const val VISOR_MISSING_POLL_MS = 10_000L

        private const val VOICE_AI_SYSTEM_PROMPT =
            "You are a concise on-device assistant speaking through smart glasses. " +
                "Reply in the user's language in 1 to 3 clear spoken sentences with no Markdown formatting."

        const val ACTION_START = "com.visorapps.aivision.action.START"
        const val ACTION_RESTART_SERVER = "com.visorapps.aivision.action.RESTART_SERVER"
        const val ACTION_CONNECT_VDK = "com.visorapps.aivision.action.CONNECT_VDK"
        const val ACTION_DISCONNECT_VDK = "com.visorapps.aivision.action.DISCONNECT_VDK"
        const val ACTION_DESCRIBE_SCENE = "com.visorapps.aivision.action.DESCRIBE_SCENE"
        const val ACTION_READ_TEXT = "com.visorapps.aivision.action.READ_TEXT"
        const val ACTION_TRANSLATE_PHOTO = "com.visorapps.aivision.action.TRANSLATE_PHOTO"
        const val ACTION_START_LIVE = "com.visorapps.aivision.action.START_LIVE"
        const val ACTION_STOP_LIVE = "com.visorapps.aivision.action.STOP_LIVE"
        const val ACTION_TOGGLE_LIVE = "com.visorapps.aivision.action.TOGGLE_LIVE"
        const val ACTION_START_GEMINI_LIVE = "com.visorapps.aivision.action.START_GEMINI_LIVE"
        const val ACTION_STOP_GEMINI_LIVE = "com.visorapps.aivision.action.STOP_GEMINI_LIVE"
        const val ACTION_TOGGLE_GEMINI_LIVE = "com.visorapps.aivision.action.TOGGLE_GEMINI_LIVE"
        const val ACTION_START_VOICE_TRANSLATE = "com.visorapps.aivision.action.START_VOICE_TRANSLATE"
        const val ACTION_STOP_VOICE_TRANSLATE = "com.visorapps.aivision.action.STOP_VOICE_TRANSLATE"
        const val ACTION_TOGGLE_VOICE_TRANSLATE = "com.visorapps.aivision.action.TOGGLE_VOICE_TRANSLATE"
        const val ACTION_RECALL_MEMORY = "com.visorapps.aivision.action.RECALL_MEMORY"
        const val ACTION_CLEAR_MEMORY = "com.visorapps.aivision.action.CLEAR_MEMORY"
        const val ACTION_TAKE_LIVE_PHOTO = "com.visorapps.aivision.action.TAKE_LIVE_PHOTO"
        const val ACTION_REPEAT_LAST = "com.visorapps.aivision.action.REPEAT_LAST"
        const val ACTION_REFRESH_SCOPES = "com.visorapps.aivision.action.REFRESH_SCOPES"
        const val ACTION_ENABLE_CAPTURE_AUDIO = "com.visorapps.aivision.action.ENABLE_CAPTURE_AUDIO"
        const val ACTION_TEST_GLASSES_AUDIO = "com.visorapps.aivision.action.TEST_GLASSES_AUDIO"
        const val ACTION_TEST_LIVE_AUDIO = "com.visorapps.aivision.action.TEST_LIVE_AUDIO"
        const val ACTION_HANDLE_VOICE_REQUEST = "com.visorapps.aivision.action.HANDLE_VOICE_REQUEST"
        const val ACTION_STOP_SERVICE = "com.visorapps.aivision.action.STOP_SERVICE"
        const val VISOR_TAP_AND_HOLD_ACTION = "com.macedonga.visor.event.TAP_AND_HOLD"

        const val EXTRA_PHOTO_MODE = "extra_photo_mode"
        const val EXTRA_TEXT = "extra_text"
        const val EXTRA_QUERY = "extra_query"

        fun start(context: Context, action: String = ACTION_START, configure: (Intent) -> Unit = {}) {
            val intent = Intent(context.applicationContext, AiVisionService::class.java)
                .setAction(action)
                .apply(configure)
            ContextCompat.startForegroundService(context.applicationContext, intent)
        }

        fun stop(context: Context) {
            val appCtx = context.applicationContext
            runCatching {
                appCtx.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
            }
            val intent = Intent(appCtx, AiVisionService::class.java)
            appCtx.stopService(intent)
        }
    }
}
