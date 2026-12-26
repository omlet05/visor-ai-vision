package com.visorapps.aivision

import android.content.Context
import com.visorapps.aivision.domain.AppSettingsStore
import com.visorapps.aivision.domain.AppStateHolder
import com.visorapps.aivision.domain.SecretStore
import com.visorapps.aivision.engine.AiCoreEngine
import com.visorapps.aivision.engine.HybridRouter
import com.visorapps.aivision.engine.LiteRtLmEngine
import com.visorapps.aivision.engine.ModelManager
import com.visorapps.aivision.server.OpenAiLocalServer
import com.visorapps.aivision.vision.ExternalVlmClient
import com.visorapps.aivision.vision.OnDeviceOcrEngine
import com.visorapps.aivision.vision.VisionAnalyzer

/**
 * Application-scoped dependency container ensuring AI engines, HybridRouter, ModelManager,
 * OpenAI loopback server, OCR engine, and VisionAnalyzer share a single clean lifecycle with zero leaks.
 */
class AppContainer(context: Context) : AutoCloseable {
    private val appContext = context.applicationContext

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

    val ocrEngine: OnDeviceOcrEngine = OnDeviceOcrEngine()
    val externalVlmClient: ExternalVlmClient = ExternalVlmClient()
    val visionAnalyzer: VisionAnalyzer = VisionAnalyzer(
        context = appContext,
        settingsStore = settingsStore,
        hybridRouter = hybridRouter,
        ocrEngine = ocrEngine,
        externalVlmClient = externalVlmClient,
    )

    override fun close() {
        openAiLocalServer.close()
        modelManager.close()
        ocrEngine.close()
        liteRtLmEngine.close()
        aiCoreEngine.close()
    }
}
