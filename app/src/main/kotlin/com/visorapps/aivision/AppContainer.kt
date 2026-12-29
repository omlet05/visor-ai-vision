package com.visorapps.aivision

import android.content.Context
import com.visorapps.aivision.astra.EarconPlayer
import com.visorapps.aivision.astra.LiveTranslator
import com.visorapps.aivision.astra.VisualMemoryStore
import com.visorapps.aivision.domain.AppSettingsStore
import com.visorapps.aivision.domain.AppStateHolder
import com.visorapps.aivision.domain.SecretStore
import com.visorapps.aivision.engine.AiCoreEngine
import com.visorapps.aivision.engine.HybridRouter
import com.visorapps.aivision.engine.LiteRtLmEngine
import com.visorapps.aivision.engine.ModelManager
import com.visorapps.aivision.live.GeminiApiProbe
import com.visorapps.aivision.live.GeminiQuotaStore
import com.visorapps.aivision.server.OpenAiLocalServer
import com.visorapps.aivision.speech.CommunicationAudioRouter
import com.visorapps.aivision.vision.ExternalVlmClient
import com.visorapps.aivision.vision.OnDeviceOcrEngine
import com.visorapps.aivision.vision.VisionAnalyzer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Application-scoped dependency container ensuring AI engines, HybridRouter, ModelManager,
 * OpenAI loopback server, Astra Local engines, OCR engine, and VisionAnalyzer share a single
 * clean lifecycle with zero leaks.
 */
class AppContainer(context: Context) : AutoCloseable {
    private val appContext = context.applicationContext
    private val containerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val secretStore: SecretStore = SecretStore(appContext)
    val settingsStore: AppSettingsStore = AppSettingsStore(appContext, secretStore)
    val stateHolder: AppStateHolder = AppStateHolder()

    val aiCoreEngine: AiCoreEngine = AiCoreEngine(appContext)
    val liteRtLmEngine: LiteRtLmEngine = LiteRtLmEngine(appContext)
    val modelManager: ModelManager = ModelManager(appContext, settingsStore, liteRtLmEngine)
    val hybridRouter: HybridRouter = HybridRouter(appContext, settingsStore, aiCoreEngine, liteRtLmEngine)

    val openAiLocalServer: OpenAiLocalServer = OpenAiLocalServer(
        settingsStore = settingsStore,
        aiCoreEngine = aiCoreEngine,
        liteRtLmEngine = liteRtLmEngine,
        hybridRouter = hybridRouter,
    )

    val visualMemoryStore: VisualMemoryStore = VisualMemoryStore()
    val liveTranslator: LiveTranslator = LiveTranslator()
    val geminiQuotaStore: GeminiQuotaStore = GeminiQuotaStore(appContext)
    val geminiApiProbe: GeminiApiProbe = GeminiApiProbe()
    val communicationAudioRouter: CommunicationAudioRouter = CommunicationAudioRouter(appContext)
    val earconPlayer: EarconPlayer = EarconPlayer(
        initiallyEnabled = settingsStore.current.earconsEnabled,
    )

    val ocrEngine: OnDeviceOcrEngine = OnDeviceOcrEngine()
    val externalVlmClient: ExternalVlmClient = ExternalVlmClient()
    val visionAnalyzer: VisionAnalyzer = VisionAnalyzer(
        context = appContext,
        settingsStore = settingsStore,
        hybridRouter = hybridRouter,
        ocrEngine = ocrEngine,
        externalVlmClient = externalVlmClient,
        visualMemoryStore = visualMemoryStore,
        liveTranslator = liveTranslator,
    )

    fun stopOpenAiServerAsync() {
        containerScope.launch {
            runCatching { openAiLocalServer.stop() }
        }
    }

    override fun close() {
        containerScope.cancel()
        openAiLocalServer.close()
        modelManager.close()
        communicationAudioRouter.releaseAll()
        earconPlayer.close()
        ocrEngine.close()
        liteRtLmEngine.close()
        aiCoreEngine.close()
    }
}
