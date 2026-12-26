package com.visorapps.aivision.domain

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.roundToInt

/**
 * Unified reactive settings store for both Local AI engines/server and Accessibility Vision.
 * Never persists Hugging Face tokens on disk; delegates optional external VLM API keys to [SecretStore].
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

    fun setDefaultPhotoMode(mode: PhotoAnalysisMode) {
        prefs.edit { putString(KEY_DEFAULT_PHOTO_MODE, mode.name) }
        refresh()
    }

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

        return AppSettings(
            serverPort = port,
            routingPolicy = RoutingPolicy.fromWireName(prefs.getString(KEY_ROUTING_POLICY, null)),
            preferredBackend = PreferredBackend.fromWireName(prefs.getString(KEY_PREFERRED_BACKEND, null)),
            activeModelFileName = prefs.getString(KEY_ACTIVE_MODEL, null),
            vdkAutoConnect = prefs.getBoolean(KEY_VDK_AUTO_CONNECT, true),
            liveMode = liveMode,
            liveIntervalSeconds = interval,
            hdOcrVlmFallback = prefs.getBoolean(KEY_OCR_VLM_FALLBACK, true),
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
            defaultPhotoMode = defaultPhotoMode,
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

        const val KEY_LIVE_MODE = "live_mode"
        const val KEY_LIVE_INTERVAL = "live_interval_sec"
        const val KEY_OCR_VLM_FALLBACK = "hd_ocr_vlm_fallback"
        const val KEY_PHONE_TTS_FALLBACK = "phone_tts_fallback"
        const val KEY_ALWAYS_PHONE_TTS = "always_speak_on_phone"
        const val KEY_HAPTIC_FEEDBACK = "haptic_feedback"
        const val KEY_GLASSES_GESTURES = "glasses_gestures_enabled"
        const val KEY_PHOTO_GESTURE = "photo_gesture"
        const val KEY_LIVE_GESTURE = "live_gesture"
        const val KEY_DEFAULT_PHOTO_MODE = "default_photo_mode"

        const val KEY_USE_EXTERNAL_VLM = "use_external_vlm_override"
        const val KEY_EXTERNAL_VLM_URL = "external_vlm_base_url"
        const val KEY_EXTERNAL_VLM_MODEL = "external_vlm_model"
    }
}
