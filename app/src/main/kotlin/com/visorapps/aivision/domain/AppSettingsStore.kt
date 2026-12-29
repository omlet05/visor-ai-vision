package com.visorapps.aivision.domain

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.visorapps.aivision.astra.SceneSensitivity
import com.visorapps.aivision.astra.TargetLanguage
import com.visorapps.aivision.live.GeminiLiveConfig
import com.visorapps.aivision.live.GeminiLivePersona
import com.visorapps.aivision.live.GeminiLiveVoice
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.roundToInt

/**
 * Unified reactive settings store for Local AI engines/server, Astra Local, Gemini Live,
 * and Accessibility Vision. API keys are delegated strictly to [SecretStore] (Android Keystore).
 */
class AppSettingsStore(
    context: Context,
    private val secretStore: SecretStore,
) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _settings = MutableStateFlow(readSettings())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    val current: AppSettings
        get() = _settings.value

    // --- Local AI settings ---

    fun setPort(newPort: Int): Boolean {
        if (newPort !in AppSettings.MIN_PORT..AppSettings.MAX_PORT) return false
        prefs.edit { putInt(KEY_PORT, newPort) }
        refresh()
        return true
    }

    fun setRoutingPolicy(policy: RoutingPolicy) {
        prefs.edit { putString(KEY_ROUTING_POLICY, policy.wireName) }
        refresh()
    }

    fun setPreferredBackend(backend: PreferredBackend) {
        prefs.edit { putString(KEY_PREFERRED_BACKEND, backend.wireName) }
        refresh()
    }

    fun setActiveModelFileName(fileName: String?) {
        prefs.edit {
            if (fileName == null) remove(KEY_ACTIVE_MODEL) else putString(KEY_ACTIVE_MODEL, fileName)
        }
        refresh()
    }

    fun setVdkAutoConnect(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_VDK_AUTO_CONNECT, enabled) }
        refresh()
    }

    // --- Vision & Accessibility settings ---

    fun setAppLanguage(language: AppLanguage) {
        prefs.edit { putString(KEY_APP_LANGUAGE, language.wireName) }
        refresh()
    }

    fun setLiveMode(mode: LiveAnalysisMode) {
        prefs.edit { putString(KEY_LIVE_MODE, mode.name) }
        refresh()
    }

    fun setLiveIntervalSeconds(seconds: Float) {
        val snapped = ((seconds.coerceIn(
            AppSettings.MIN_LIVE_INTERVAL_SECONDS,
            AppSettings.MAX_LIVE_INTERVAL_SECONDS,
        ) * 2f).roundToInt() / 2f)
        prefs.edit { putFloat(KEY_LIVE_INTERVAL, snapped) }
        refresh()
    }

    fun setHdOcrVlmFallback(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_OCR_VLM_FALLBACK, enabled) }
        refresh()
    }

    fun setSpeechOutputRoute(route: SpeechOutputRoute) {
        prefs.edit { putString(KEY_SPEECH_OUTPUT_ROUTE, route.wireName) }
        refresh()
    }

    fun setLiveAudioChannel(channel: LiveAudioChannel) {
        prefs.edit { putString(KEY_LIVE_AUDIO_CHANNEL, channel.wireName) }
        refresh()
    }

    fun setPhoneTtsFallback(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_PHONE_TTS_FALLBACK, enabled) }
        refresh()
    }

    fun setAlwaysSpeakOnPhone(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_ALWAYS_PHONE_TTS, enabled) }
        refresh()
    }

    fun setHapticFeedback(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_HAPTIC_FEEDBACK, enabled) }
        refresh()
    }

    fun setGlassesGesturesEnabled(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_GLASSES_GESTURES, enabled) }
        refresh()
    }

    fun setPhotoGesture(trigger: GestureTrigger) {
        prefs.edit { putString(KEY_PHOTO_GESTURE, trigger.name) }
        refresh()
    }

    fun setLiveGesture(trigger: GestureTrigger) {
        prefs.edit { putString(KEY_LIVE_GESTURE, trigger.name) }
        refresh()
    }

    fun setVisorHoldIntentAction(action: HoldIntentAction) {
        prefs.edit { putString(KEY_VISOR_HOLD_INTENT_ACTION, action.wireName) }
        refresh()
    }

    fun setDefaultPhotoMode(mode: PhotoAnalysisMode) {
        prefs.edit { putString(KEY_DEFAULT_PHOTO_MODE, mode.name) }
        refresh()
    }

    // --- Astra Local & Android XR UX settings ---

    fun setSmartFrameGating(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_SMART_FRAME_GATING, enabled) }
        refresh()
    }

    fun setSceneSensitivity(sensitivity: SceneSensitivity) {
        prefs.edit { putString(KEY_SCENE_SENSITIVITY, sensitivity.wireName) }
        refresh()
    }

    fun setEarconsEnabled(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_EARCONS_ENABLED, enabled) }
        refresh()
    }

    fun setStreamingSentenceSpeech(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_STREAMING_SENTENCE_SPEECH, enabled) }
        refresh()
    }

    fun setAutoPauseUnwornOrThermal(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_AUTO_PAUSE_UNWORN_THERMAL, enabled) }
        refresh()
    }

    fun setTargetLanguage(language: TargetLanguage) {
        prefs.edit { putString(KEY_TARGET_LANGUAGE, language.code) }
        refresh()
    }

    // --- Gemini Live (Astra Cloud) settings ---

    fun setGeminiLiveModel(model: String) {
        val clean = model.trim().ifEmpty { GeminiLiveConfig.DEFAULT_MODEL }
        prefs.edit { putString(KEY_GEMINI_LIVE_MODEL, clean) }
        refresh()
    }

    fun setGeminiLiveVoice(voiceWireName: String) {
        val clean = GeminiLiveVoice.fromWireName(voiceWireName).wireName
        prefs.edit { putString(KEY_GEMINI_LIVE_VOICE, clean) }
        refresh()
    }

    fun setGeminiLivePersona(persona: GeminiLivePersona) {
        prefs.edit { putString(KEY_GEMINI_LIVE_PERSONA, persona.name) }
        refresh()
    }

    fun setGeminiLiveEnableVision(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_GEMINI_LIVE_VISION, enabled) }
        refresh()
    }

    fun setGeminiLiveGoogleSearch(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_GEMINI_LIVE_SEARCH, enabled) }
        refresh()
    }

    fun setGeminiLiveBargeIn(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_GEMINI_LIVE_BARGE_IN, enabled) }
        refresh()
    }

    fun setGeminiLiveApiKey(rawKey: String?) {
        secretStore.setGeminiLiveApiKey(rawKey)
        refresh()
    }

    fun clearGeminiLiveApiKey() {
        secretStore.clearGeminiLiveApiKey()
        refresh()
    }

    fun loadGeminiLiveApiKey(): String? = secretStore.getGeminiLiveApiKey()

    // --- Optional External VLM override ---

    fun setUseExternalVlmOverride(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_USE_EXTERNAL_VLM, enabled) }
        refresh()
    }

    fun updateExternalVlmConfig(baseUrl: String, model: String, newApiKey: String?) {
        val cleanUrl = baseUrl.trim().ifEmpty { AppSettings.DEFAULT_EXTERNAL_VLM_URL }
        val cleanModel = model.trim().ifEmpty { AppSettings.DEFAULT_EXTERNAL_VLM_MODEL }
        prefs.edit {
            putString(KEY_EXTERNAL_VLM_URL, cleanUrl)
            putString(KEY_EXTERNAL_VLM_MODEL, cleanModel)
        }
        if (!newApiKey.isNullOrBlank()) {
            secretStore.saveApiKey(newApiKey)
        }
        refresh()
    }

    fun clearExternalApiKey() {
        secretStore.clearApiKey()
        refresh()
    }

    fun loadExternalApiKey(): String? = secretStore.loadApiKey()

    private fun refresh() {
        _settings.value = readSettings()
    }

    private fun readSettings(): AppSettings {
        val port = prefs.getInt(KEY_PORT, AppSettings.DEFAULT_PORT)
            .takeIf { it in AppSettings.MIN_PORT..AppSettings.MAX_PORT }
            ?: AppSettings.DEFAULT_PORT

        val liveModeName = prefs.getString(KEY_LIVE_MODE, LiveAnalysisMode.OCR.name)
        val liveMode = LiveAnalysisMode.entries.firstOrNull { it.name == liveModeName }
            ?: LiveAnalysisMode.OCR

        val photoModeName = prefs.getString(KEY_DEFAULT_PHOTO_MODE, PhotoAnalysisMode.DESCRIBE_SCENE.name)
        val defaultPhotoMode = PhotoAnalysisMode.entries.firstOrNull { it.name == photoModeName }
            ?: PhotoAnalysisMode.DESCRIBE_SCENE

        val interval = prefs.getFloat(KEY_LIVE_INTERVAL, AppSettings.DEFAULT_LIVE_INTERVAL_SECONDS)
            .coerceIn(AppSettings.MIN_LIVE_INTERVAL_SECONDS, AppSettings.MAX_LIVE_INTERVAL_SECONDS)

        val targetLang = TargetLanguage.fromCode(prefs.getString(KEY_TARGET_LANGUAGE, null))
            ?: TargetLanguage.defaultForLocale()

        val geminiPersonaName = prefs.getString(KEY_GEMINI_LIVE_PERSONA, GeminiLivePersona.ACCESSIBILITY.name)
        val geminiPersona = GeminiLivePersona.entries.firstOrNull { it.name == geminiPersonaName }
            ?: GeminiLivePersona.ACCESSIBILITY

        return AppSettings(
            serverPort = port,
            routingPolicy = RoutingPolicy.fromWireName(prefs.getString(KEY_ROUTING_POLICY, null)),
            preferredBackend = PreferredBackend.fromWireName(prefs.getString(KEY_PREFERRED_BACKEND, null)),
            activeModelFileName = prefs.getString(KEY_ACTIVE_MODEL, null),
            vdkAutoConnect = prefs.getBoolean(KEY_VDK_AUTO_CONNECT, true),
            appLanguage = AppLanguage.fromWireName(prefs.getString(KEY_APP_LANGUAGE, AppLanguage.SYSTEM.wireName)),
            liveMode = liveMode,
            liveIntervalSeconds = interval,
            hdOcrVlmFallback = prefs.getBoolean(KEY_OCR_VLM_FALLBACK, true),
            speechOutputRoute = SpeechOutputRoute.fromWireName(
                prefs.getString(KEY_SPEECH_OUTPUT_ROUTE, SpeechOutputRoute.AUTO_BLUETOOTH_FIRST.wireName),
            ),
            liveAudioChannel = LiveAudioChannel.fromWireName(
                prefs.getString(KEY_LIVE_AUDIO_CHANNEL, LiveAudioChannel.BLUETOOTH_HFP_CALL.wireName),
            ),
            phoneTtsFallback = prefs.getBoolean(KEY_PHONE_TTS_FALLBACK, true),
            alwaysSpeakOnPhone = prefs.getBoolean(KEY_ALWAYS_PHONE_TTS, false),
            hapticFeedback = prefs.getBoolean(KEY_HAPTIC_FEEDBACK, true),
            glassesGesturesEnabled = prefs.getBoolean(KEY_GLASSES_GESTURES, true),
            photoGesture = GestureTrigger.fromNameOrDefault(
                prefs.getString(KEY_PHOTO_GESTURE, null),
                GestureTrigger.TOUCHPAD_TRIPLE_TAP,
            ),
            liveGesture = GestureTrigger.fromNameOrDefault(
                prefs.getString(KEY_LIVE_GESTURE, null),
                GestureTrigger.TOUCHPAD_PALM_HOLD,
            ),
            visorHoldIntentAction = HoldIntentAction.fromWireName(
                prefs.getString(KEY_VISOR_HOLD_INTENT_ACTION, HoldIntentAction.DESCRIBE_SCENE.wireName),
            ),
            defaultPhotoMode = defaultPhotoMode,
            smartFrameGating = prefs.getBoolean(KEY_SMART_FRAME_GATING, true),
            sceneSensitivity = SceneSensitivity.fromWireName(prefs.getString(KEY_SCENE_SENSITIVITY, null)),
            earconsEnabled = prefs.getBoolean(KEY_EARCONS_ENABLED, true),
            streamingSentenceSpeech = prefs.getBoolean(KEY_STREAMING_SENTENCE_SPEECH, true),
            autoPauseUnwornOrThermal = prefs.getBoolean(KEY_AUTO_PAUSE_UNWORN_THERMAL, true),
            targetLanguage = targetLang,
            geminiLiveModel = prefs.getString(KEY_GEMINI_LIVE_MODEL, GeminiLiveConfig.DEFAULT_MODEL)
                ?.trim()
                ?.ifEmpty { GeminiLiveConfig.DEFAULT_MODEL }
                ?: GeminiLiveConfig.DEFAULT_MODEL,
            geminiLiveVoice = GeminiLiveVoice.fromWireName(
                prefs.getString(KEY_GEMINI_LIVE_VOICE, GeminiLiveVoice.PUCK.wireName),
            ).wireName,
            geminiLivePersona = geminiPersona,
            geminiLiveEnableVision = prefs.getBoolean(KEY_GEMINI_LIVE_VISION, true),
            geminiLiveGoogleSearch = prefs.getBoolean(KEY_GEMINI_LIVE_SEARCH, false),
            geminiLiveBargeIn = prefs.getBoolean(KEY_GEMINI_LIVE_BARGE_IN, true),
            hasGeminiLiveApiKey = secretStore.hasGeminiLiveApiKey(),
            useExternalVlmOverride = prefs.getBoolean(KEY_USE_EXTERNAL_VLM, false),
            externalVlmBaseUrl = prefs.getString(KEY_EXTERNAL_VLM_URL, AppSettings.DEFAULT_EXTERNAL_VLM_URL)
                ?.trim()
                ?.ifEmpty { AppSettings.DEFAULT_EXTERNAL_VLM_URL }
                ?: AppSettings.DEFAULT_EXTERNAL_VLM_URL,
            externalVlmModel = prefs.getString(KEY_EXTERNAL_VLM_MODEL, AppSettings.DEFAULT_EXTERNAL_VLM_MODEL)
                ?.trim()
                ?.ifEmpty { AppSettings.DEFAULT_EXTERNAL_VLM_MODEL }
                ?: AppSettings.DEFAULT_EXTERNAL_VLM_MODEL,
            hasExternalApiKey = secretStore.hasApiKey(),
        )
    }

    private companion object {
        const val PREFS_NAME = "visor_ai_vision_settings"

        const val KEY_PORT = "server_port"
        const val KEY_ROUTING_POLICY = "routing_policy"
        const val KEY_PREFERRED_BACKEND = "preferred_backend"
        const val KEY_ACTIVE_MODEL = "active_model_file"
        const val KEY_VDK_AUTO_CONNECT = "vdk_auto_connect"

        const val KEY_APP_LANGUAGE = "app_language"
        const val KEY_LIVE_MODE = "live_mode"
        const val KEY_LIVE_INTERVAL = "live_interval_sec"
        const val KEY_OCR_VLM_FALLBACK = "hd_ocr_vlm_fallback"
        const val KEY_SPEECH_OUTPUT_ROUTE = "speech_output_route"
        const val KEY_LIVE_AUDIO_CHANNEL = "live_audio_channel"
        const val KEY_PHONE_TTS_FALLBACK = "phone_tts_fallback"
        const val KEY_ALWAYS_PHONE_TTS = "always_speak_on_phone"
        const val KEY_HAPTIC_FEEDBACK = "haptic_feedback"
        const val KEY_GLASSES_GESTURES = "glasses_gestures_enabled"
        const val KEY_PHOTO_GESTURE = "photo_gesture"
        const val KEY_LIVE_GESTURE = "live_gesture"
        const val KEY_VISOR_HOLD_INTENT_ACTION = "visor_hold_intent_action"
        const val KEY_DEFAULT_PHOTO_MODE = "default_photo_mode"

        const val KEY_SMART_FRAME_GATING = "smart_frame_gating"
        const val KEY_SCENE_SENSITIVITY = "scene_sensitivity"
        const val KEY_EARCONS_ENABLED = "earcons_enabled"
        const val KEY_STREAMING_SENTENCE_SPEECH = "streaming_sentence_speech"
        const val KEY_AUTO_PAUSE_UNWORN_THERMAL = "auto_pause_unworn_thermal"
        const val KEY_TARGET_LANGUAGE = "target_language"

        const val KEY_GEMINI_LIVE_MODEL = "gemini_live_model"
        const val KEY_GEMINI_LIVE_VOICE = "gemini_live_voice"
        const val KEY_GEMINI_LIVE_PERSONA = "gemini_live_persona"
        const val KEY_GEMINI_LIVE_VISION = "gemini_live_enable_vision"
        const val KEY_GEMINI_LIVE_SEARCH = "gemini_live_google_search"
        const val KEY_GEMINI_LIVE_BARGE_IN = "gemini_live_barge_in"

        const val KEY_USE_EXTERNAL_VLM = "use_external_vlm_override"
        const val KEY_EXTERNAL_VLM_URL = "external_vlm_base_url"
        const val KEY_EXTERNAL_VLM_MODEL = "external_vlm_model"
    }
}
