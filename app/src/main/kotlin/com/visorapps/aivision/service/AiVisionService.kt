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
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.macedonga.visor.kit.KitException
import com.macedonga.visor.kit.LiveVideoDecoder
import com.macedonga.visor.kit.Visor
import com.macedonga.visor.kit.VisorState
import com.macedonga.visor.kit.VoiceLaunch
import com.macedonga.visor.kit.protocol.ErrorCode
import com.macedonga.visor.kit.protocol.GlassesInput
import com.macedonga.visor.kit.protocol.LiveConfig
import com.macedonga.visor.kit.protocol.LiveQuality
import com.macedonga.visor.kit.protocol.Scope
import com.macedonga.visor.kit.protocol.VoiceRequest
import com.visorapps.aivision.AiVisionApp
import com.visorapps.aivision.AppContainer
import com.visorapps.aivision.R
import com.visorapps.aivision.domain.ActiveOperation
import com.visorapps.aivision.domain.AnalysisSource
import com.visorapps.aivision.domain.ChatMessage
import com.visorapps.aivision.domain.ChatRequest
import com.visorapps.aivision.domain.ChatRole
import com.visorapps.aivision.domain.GlassesSnapshot
import com.visorapps.aivision.domain.ImageUtils
import com.visorapps.aivision.domain.LiteRtState
import com.visorapps.aivision.domain.LiveAnalysisMode
import com.visorapps.aivision.domain.PhotoAnalysisMode
import com.visorapps.aivision.domain.ServerState
import com.visorapps.aivision.domain.VisorConnectionState
import com.visorapps.aivision.speech.SpeechDeduplicator
import com.visorapps.aivision.speech.SpeechOut
import com.visorapps.aivision.ui.MainActivity
import com.visorapps.aivision.vision.CapturedYuvFrame
import com.visorapps.aivision.vision.HdVisionOutcome
import com.visorapps.aivision.vision.VisionPrompts
import com.visorapps.aivision.vision.YuvFrameConverter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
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
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Single unified Android 17-safe ForegroundService (`specialUse`: `visor_ai_vision_service`) owning:
 * 1. The loopback OpenAI-compatible HTTP server (`127.0.0.1:8765/v1`), screen lock observer,
 *    AICore checks, and saved `.litertlm` model auto-load.
 * 2. One unified [Visor] VDK connection managing `Scope.CAMERA`, `Scope.INPUTS`, `Scope.VOICE`,
 *    and `Scope.STATE` (glasses gestures, HD photo, live video guidance, and unified voice commands).
 */
class AiVisionService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private lateinit var container: AppContainer
    private lateinit var speechOut: SpeechOut

    private val deduplicator = SpeechDeduplicator()
    private val visorFlow = MutableStateFlow<Visor?>(null)

    private var connectionJob: Job? = null
    private var streamSupervisorJob: Job? = null
    private var liveJob: Job? = null
    private var receiverRegistered = false

    private val captureInFlight = AtomicBoolean(false)
    private val liveAnalysisInFlight = AtomicBoolean(false)
    private val liveStoppedByUser = AtomicBoolean(false)
    private val liveVlmFallbackNotified = AtomicBoolean(false)
    private val lastLiveAnalysisStartMs = AtomicLong(0L)
    private val lastPhotoGestureMs = AtomicLong(0L)
    private val lastLiveGestureMs = AtomicLong(0L)

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            container.hybridRouter.refreshScreenState()
        }
    }

    override fun onCreate() {
        super.onCreate()
        container = (application as AiVisionApp).container
        speechOut = SpeechOut(this)

        createNotificationChannel()
        registerScreenReceiver()
        promoteToForeground()

        container.stateHolder.update { it.copy(isServiceRunning = true) }

        // Keep the single persistent notification synchronized with server, model, and live vision state.
        serviceScope.launch {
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
                    isBusyCapture = runtime.isBusyCapture,
                    liveMode = settings.liveMode,
                )
            }
                .distinctUntilChanged()
                .collect { updateNotification() }
        }

        bootstrapLocalAiEngines()
        if (container.settingsStore.current.vdkAutoConnect) {
            startVisorConnectionLoop()
        } else {
            refreshVisorInstalledState()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP_SERVICE) {
            serviceScope.launch {
                stopLiveVisionInternal()
                disconnectVisorInternal()
                container.openAiLocalServer.stop()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            return START_NOT_STICKY
        }

        promoteToForeground()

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
                stopLiveVisionInternal()
                disconnectVisorInternal()
            }

            ACTION_DESCRIBE_SCENE -> {
                serviceScope.launch { captureAndAnalyze(PhotoAnalysisMode.DESCRIBE_SCENE) }
            }

            ACTION_READ_TEXT -> {
                serviceScope.launch { captureAndAnalyze(PhotoAnalysisMode.READ_TEXT) }
            }

            ACTION_START_LIVE -> {
                serviceScope.launch { startLiveVision() }
            }

            ACTION_STOP_LIVE -> {
                serviceScope.launch { stopLiveVision(announce = true) }
            }

            ACTION_TOGGLE_LIVE -> {
                serviceScope.launch { toggleLiveVision() }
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
                if (text.isNotBlank()) {
                    serviceScope.launch {
                        speechOut.speak(visorFlow.value, text, container.settingsStore.current)
                    }
                }
            }

            ACTION_REFRESH_SCOPES -> {
                serviceScope.launch {
                    if (visorFlow.value == null && Visor.isInstalled(this@AiVisionService)) {
                        container.settingsStore.setVdkAutoConnect(true)
                        if (connectionJob?.isActive != true) startVisorConnectionLoop()
                    } else {
                        refreshScopesAndStreams()
                    }
                }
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
        unregisterScreenReceiver()
        stopLiveVisionInternal()
        disconnectVisorInternal()
        container.openAiLocalServer.close()
        speechOut.close()
        serviceScope.cancel()
        container.stateHolder.update {
            it.copy(
                isServiceRunning = false,
                isLiveRunning = false,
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
        serviceScope.launch {
            if (!container.openAiLocalServer.isRunning) {
                container.openAiLocalServer.start(container.settingsStore.current.serverPort)
            }
        }
        serviceScope.launch {
            container.hybridRouter.refreshScreenState()
            container.aiCoreEngine.checkStatus()
        }
        serviceScope.launch {
            container.modelManager.autoLoadSavedModel()
        }
    }

    // -------------------------------------------------------------------------
    // Single Visor VDK connection & streams (CAMERA, INPUTS, VOICE, STATE)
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
                var lastAppliedOpenKey: Pair<String, Set<Scope>>? = null

                try {
                    // Never call visor.scopes() inside visor.state.collect:
                    // KitClient.hello() emits a fresh VisorState.Open instance on every call.
                    // Always read welcome.granted directly and deduplicate by (visorVersion, granted).
                    visor.state.collect { state ->
                        when (state) {
                            is VisorState.Open -> {
                                val scopes = state.welcome.granted.toSet()
                                val openKey = state.welcome.visor to scopes
                                if (openKey == lastAppliedOpenKey &&
                                    container.stateHolder.current.visorConnection == VisorConnectionState.CONNECTED
                                ) {
                                    return@collect
                                }
                                val scopesChanged = lastAppliedOpenKey == null || lastAppliedOpenKey?.second != scopes
                                lastAppliedOpenKey = openKey
                                container.stateHolder.update {
                                    it.copy(
                                        visorInstalled = true,
                                        visorConnection = VisorConnectionState.CONNECTED,
                                        visorVersion = state.welcome.visor,
                                        grantedScopes = scopes,
                                        connectionError = null,
                                    )
                                }
                                if (scopesChanged) {
                                    startActiveStreams(visor, scopes)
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
                    stopLiveVisionInternal()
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
     * Calling [Visor.scopes] invokes `KitClient.hello()`, which pushes the refreshed Welcome into
     * `visor.state` once; our deduplicated collector handles stream updates if scopes changed.
     */
    private suspend fun refreshScopesAndStreams(targetVisor: Visor? = visorFlow.value) {
        val visor = targetVisor ?: return
        val granted = runCatching { visor.scopes() }.getOrElse { return }
        container.stateHolder.update { it.copy(grantedScopes = granted) }
    }

    private fun startActiveStreams(visor: Visor, granted: Set<Scope>) {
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
        }
    }

    private suspend fun collectGlassesStatus(visor: Visor) {
        visor.glasses.status
            .catch { e ->
                Log.w(TAG, "glasses.status stream ended: ${(e as? KitException)?.code ?: e.javaClass.simpleName}")
            }
            .collect { status ->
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
                        ),
                    )
                }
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

        // Local AI voice queries can still answer via phone TTS even if glasses/Visor aren't open yet.
        if (intent == VoiceIntent.LOCAL_AI_QUERY) {
            handleLocalAiVoiceQuery(visor, request)
            return
        }

        if (visor == null) {
            val msg = getString(R.string.spoken_visor_missing)
            container.stateHolder.recordAnnouncement(msg, AnalysisSource.SYSTEM, backendLabel = null)
            speechOut.speak(null, msg, container.settingsStore.current)
            return
        }
        handleVoiceRequest(visor, request)
    }

    private suspend fun handleVoiceRequest(visor: Visor, request: VoiceRequest) {
        when (VoiceCommandRouter.classify(request)) {
            VoiceIntent.LOCAL_AI_QUERY -> handleLocalAiVoiceQuery(visor, request)

            VoiceIntent.STOP_LIVE -> {
                stopLiveVision(announce = false)
                val msg = getString(R.string.spoken_live_stopped)
                container.stateHolder.recordAnnouncement(msg, AnalysisSource.SYSTEM, addToHistory = false)
                speechOut.replyToVoiceRequest(visor, request, msg, container.settingsStore.current)
            }

            VoiceIntent.START_LIVE -> {
                if (container.stateHolder.current.isLiveRunning) {
                    val msg = getString(R.string.spoken_live_already_running)
                    speechOut.replyToVoiceRequest(visor, request, msg, container.settingsStore.current)
                } else {
                    val mode = container.settingsStore.current.liveMode
                    val msg = if (mode == LiveAnalysisMode.OCR) {
                        getString(R.string.spoken_live_started_ocr)
                    } else {
                        getString(R.string.spoken_live_started_vlm)
                    }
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
    // Mode 1: HD Photo Analysis (or HD Live Photo while live stream continues)
    // -------------------------------------------------------------------------

    private suspend fun captureAndAnalyze(
        mode: PhotoAnalysisMode,
        voiceRequest: VoiceRequest? = null,
    ) {
        val settings = container.settingsStore.current
        if (!captureInFlight.compareAndSet(false, true)) {
            val busyMsg = getString(R.string.spoken_busy_try_again)
            if (voiceRequest != null) {
                speechOut.replyToVoiceRequest(visorFlow.value, voiceRequest, busyMsg, settings)
            } else {
                speechOut.speak(visorFlow.value, busyMsg, settings)
            }
            return
        }

        val visor = visorFlow.value
        val wasLive = container.stateHolder.current.isLiveRunning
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

            val uriString: String? = try {
                if (wasLive) {
                    visor.camera.takeLivePhoto().uri
                } else {
                    visor.camera.takePhoto().uri
                }
            } catch (e: KitException) {
                val errMsg = when (e.code) {
                    ErrorCode.SCOPE_DENIED -> getString(R.string.spoken_scope_camera_missing)
                    ErrorCode.NOT_CONNECTED -> getString(R.string.spoken_glasses_not_connected)
                    else -> getString(R.string.spoken_photo_failed, e.reason ?: e.code.id)
                }
                deliverOutput(visor, voiceRequest, errMsg, AnalysisSource.SYSTEM, backendLabel = null, isError = true)
                return
            }

            if (uriString.isNullOrBlank()) {
                val msg = getString(R.string.spoken_photo_no_uri)
                deliverOutput(visor, voiceRequest, msg, AnalysisSource.SYSTEM, backendLabel = null, isError = true)
                return
            }

            val bitmap = withContext(Dispatchers.IO) {
                ImageUtils.decodeBitmapFromUri(this@AiVisionService, uriString, HD_OCR_MAX_DIM)
            }
            if (bitmap == null) {
                val msg = getString(R.string.spoken_photo_no_uri)
                deliverOutput(visor, voiceRequest, msg, AnalysisSource.SYSTEM, backendLabel = null, isError = true)
                return
            }

            try {
                when (
                    val outcome = container.visionAnalyzer.analyzeHdPhoto(
                        bitmap = bitmap,
                        mode = mode,
                        fromLivePhoto = wasLive,
                        isVoiceTriggered = voiceRequest != null,
                        onStageChanged = { stage ->
                            container.stateHolder.update { it.copy(activeOperation = stage) }
                        },
                    )
                ) {
                    is HdVisionOutcome.Spoken -> deliverOutput(
                        visor = visor,
                        voiceRequest = voiceRequest,
                        text = outcome.text,
                        source = outcome.source,
                        backendLabel = outcome.backendLabel,
                        isError = outcome.isError,
                    )
                }
            } finally {
                if (!bitmap.isRecycled) bitmap.recycle()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "HD capture/analysis error: ${e.javaClass.simpleName}")
            val msg = getString(R.string.spoken_photo_failed, e.javaClass.simpleName)
            deliverOutput(visor, voiceRequest, msg, AnalysisSource.SYSTEM, backendLabel = null, isError = true)
        } finally {
            captureInFlight.set(false)
            container.stateHolder.update {
                it.copy(
                    activeOperation = if (it.isLiveRunning) ActiveOperation.LIVE_RUNNING else ActiveOperation.IDLE,
                )
            }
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
        if (voiceRequest != null) {
            speechOut.replyToVoiceRequest(visor, voiceRequest, text, settings)
        } else {
            speechOut.speak(visor, text, settings)
        }
    }

    // -------------------------------------------------------------------------
    // Mode 2: Real-Time Live Vision (LiveVideoDecoder + throttled OCR / Hybrid VLM)
    // -------------------------------------------------------------------------

    private suspend fun toggleLiveVision() {
        if (container.stateHolder.current.isLiveRunning) {
            stopLiveVision(announce = true)
        } else {
            startLiveVision(announceStart = true)
        }
    }

    private suspend fun startLiveVision(announceStart: Boolean = true) {
        if (liveJob?.isActive == true) return
        val settings = container.settingsStore.current
        val visor = visorFlow.value
        if (visor == null) {
            val msg = getString(R.string.spoken_visor_missing)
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
                speechOut.cueError(settings.hapticFeedback)
                container.stateHolder.recordAnnouncement(msg, AnalysisSource.SYSTEM, addToHistory = false)
                speechOut.speak(visor, msg, settings)
                return
            }
        }

        liveStoppedByUser.set(false)
        liveAnalysisInFlight.set(false)
        liveVlmFallbackNotified.set(false)
        lastLiveAnalysisStartMs.set(0L)
        deduplicator.reset()

        speechOut.cueLiveStarted(settings.hapticFeedback)
        container.stateHolder.update {
            it.copy(
                isLiveRunning = true,
                activeOperation = ActiveOperation.LIVE_STARTING,
                liveFrameCount = 0,
                liveAnalysisCount = 0,
            )
        }

        if (announceStart) {
            val startMsg = if (settings.liveMode == LiveAnalysisMode.OCR) {
                getString(R.string.spoken_live_started_ocr)
            } else {
                getString(R.string.spoken_live_started_vlm)
            }
            container.stateHolder.recordAnnouncement(startMsg, AnalysisSource.SYSTEM, addToHistory = false)
            serviceScope.launch { speechOut.speak(visor, startMsg, container.settingsStore.current) }
        }

        liveJob = serviceScope.launch(Dispatchers.Default) {
            runLiveStream(visor)
        }
    }

    private suspend fun stopLiveVision(announce: Boolean) {
        val wasRunning = container.stateHolder.current.isLiveRunning || liveJob?.isActive == true
        stopLiveVisionInternal()
        if (wasRunning && announce) {
            val settings = container.settingsStore.current
            speechOut.cueLiveStopped(settings.hapticFeedback)
            val msg = getString(R.string.spoken_live_stopped)
            container.stateHolder.recordAnnouncement(msg, AnalysisSource.SYSTEM, addToHistory = false)
            speechOut.speak(visorFlow.value, msg, settings)
        }
    }

    private fun stopLiveVisionInternal() {
        liveStoppedByUser.set(true)
        liveJob?.cancel()
        liveJob = null
        liveAnalysisInFlight.set(false)
        container.stateHolder.update {
            it.copy(
                isLiveRunning = false,
                activeOperation = if (captureInFlight.get()) it.activeOperation else ActiveOperation.IDLE,
            )
        }
    }

    private suspend fun runLiveStream(visor: Visor) {
        val config = LiveConfig {
            quality = LiveQuality.LOW
            frameRate = 7
            audio = false
        }

        try {
            coroutineScope {
                val frameScope = this
                LiveVideoDecoder { image, _ ->
                    // Runs synchronously on decoder thread; image is only valid until this callback returns.
                    val frameCount = container.stateHolder.current.liveFrameCount + 1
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

                    if (captureInFlight.get()) return@LiveVideoDecoder

                    val now = SystemClock.elapsedRealtime()
                    val intervalMs = container.settingsStore.current.liveIntervalMs
                    val lastStart = lastLiveAnalysisStartMs.get()
                    if (now - lastStart < intervalMs) return@LiveVideoDecoder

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

                    lastLiveAnalysisStartMs.set(now)
                    frameScope.launch(Dispatchers.Default) {
                        try {
                            processLiveFrame(visor, extracted)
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
                speechOut.cueError(container.settingsStore.current.hapticFeedback)
                container.stateHolder.recordAnnouncement(msg, AnalysisSource.SYSTEM, addToHistory = false)
                speechOut.speak(visorFlow.value, msg, container.settingsStore.current)
            }
        } catch (e: Exception) {
            if (!liveStoppedByUser.get()) {
                Log.w(TAG, "Live stream error: ${e.javaClass.simpleName}")
                val msg = getString(R.string.spoken_live_ended_reason, getString(R.string.reason_generic))
                speechOut.cueError(container.settingsStore.current.hapticFeedback)
                container.stateHolder.recordAnnouncement(msg, AnalysisSource.SYSTEM, addToHistory = false)
                speechOut.speak(visorFlow.value, msg, container.settingsStore.current)
            }
        } finally {
            liveAnalysisInFlight.set(false)
            container.stateHolder.update {
                it.copy(
                    isLiveRunning = false,
                    activeOperation = if (captureInFlight.get()) it.activeOperation else ActiveOperation.IDLE,
                )
            }
        }
    }

    private suspend fun processLiveFrame(visor: Visor, frame: CapturedYuvFrame) {
        val settings = container.settingsStore.current
        container.stateHolder.update { it.copy(liveAnalysisCount = it.liveAnalysisCount + 1) }

        val outcome = container.visionAnalyzer.analyzeLiveFrame(frame)
        if (outcome.vlmFallbackTriggered) {
            if (liveVlmFallbackNotified.compareAndSet(false, true)) {
                val notice = getString(R.string.spoken_live_vlm_fallback_notice)
                container.stateHolder.recordAnnouncement(notice, AnalysisSource.SYSTEM, addToHistory = false)
                speechOut.speak(visor, notice, settings)
            }
        } else if (outcome.source == AnalysisSource.VLM_LIVE) {
            liveVlmFallbackNotified.set(false)
        }

        val spoken = outcome.text
        if (!spoken.isNullOrBlank() && deduplicator.shouldSpeak(spoken)) {
            container.stateHolder.recordAnnouncement(
                text = spoken,
                source = outcome.source,
                backendLabel = outcome.backendLabel,
            )
            speechOut.speak(visor, spoken, settings, interruptPhoneTts = false)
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

        val title = when {
            ui.isBusyCapture -> getString(R.string.notif_title_busy)
            ui.isLiveRunning -> getString(R.string.notif_title_live)
            else -> getString(R.string.notif_title_idle)
        }

        val serverSummary = when (serverState) {
            is ServerState.Running -> serverState.baseUrl
            is ServerState.Error -> getString(R.string.server_status_error, serverState.message)
            else -> getString(R.string.server_status_stopped)
        }

        val body = when {
            ui.isLiveRunning && settings.liveMode == LiveAnalysisMode.OCR ->
                getString(R.string.notif_body_live_ocr, serverSummary)
            ui.isLiveRunning ->
                getString(R.string.notif_body_live_vlm, serverSummary)
            serverState is ServerState.Running ->
                getString(R.string.notif_body_running, serverState.baseUrl, modelLabel)
            else -> getString(R.string.notif_body_starting)
        }

        val openPending = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        val describePending = servicePendingIntent(1, ACTION_DESCRIBE_SCENE)
        val livePending = servicePendingIntent(
            2,
            if (ui.isLiveRunning) ACTION_STOP_LIVE else ACTION_START_LIVE,
        )
        val stopPending = servicePendingIntent(3, ACTION_STOP_SERVICE)

        val liveLabel = if (ui.isLiveRunning) {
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

    private fun servicePendingIntent(requestCode: Int, action: String): PendingIntent {
        val intent = Intent(this, AiVisionService::class.java).setAction(action)
        return PendingIntent.getService(
            this,
            requestCode,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    private data class NotificationSnapshot(
        val serverState: ServerState,
        val liteRtState: LiteRtState,
        val isLiveRunning: Boolean,
        val isBusyCapture: Boolean,
        val liveMode: LiveAnalysisMode,
    )

    private class SessionClosedSignal : Exception()

    companion object {
        private const val TAG = "AiVisionService"
        private const val CHANNEL_ID = "visor_ai_vision_service"
        private const val NOTIFICATION_ID = 8765

        private const val HD_OCR_MAX_DIM = 1600
        private const val VOICE_AI_TIMEOUT_MS = 17_000L
        private const val VOICE_COLD_CONNECT_TIMEOUT_MS = 6_000L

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
        const val ACTION_START_LIVE = "com.visorapps.aivision.action.START_LIVE"
        const val ACTION_STOP_LIVE = "com.visorapps.aivision.action.STOP_LIVE"
        const val ACTION_TOGGLE_LIVE = "com.visorapps.aivision.action.TOGGLE_LIVE"
        const val ACTION_TAKE_LIVE_PHOTO = "com.visorapps.aivision.action.TAKE_LIVE_PHOTO"
        const val ACTION_REPEAT_LAST = "com.visorapps.aivision.action.REPEAT_LAST"
        const val ACTION_REFRESH_SCOPES = "com.visorapps.aivision.action.REFRESH_SCOPES"
        const val ACTION_HANDLE_VOICE_REQUEST = "com.visorapps.aivision.action.HANDLE_VOICE_REQUEST"
        const val ACTION_STOP_SERVICE = "com.visorapps.aivision.action.STOP_SERVICE"

        const val EXTRA_PHOTO_MODE = "extra_photo_mode"
        const val EXTRA_TEXT = "extra_text"

        fun start(context: Context, action: String = ACTION_START, configure: (Intent) -> Unit = {}) {
            val intent = Intent(context.applicationContext, AiVisionService::class.java)
                .setAction(action)
                .apply(configure)
            ContextCompat.startForegroundService(context.applicationContext, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context.applicationContext, AiVisionService::class.java)
                .setAction(ACTION_STOP_SERVICE)
            context.applicationContext.startService(intent)
        }
    }
}
