package com.visorapps.aivision.live

/**
 * Behavioral persona for a Gemini Live bidirectional audio+video session on Meta smart glasses.
 */
enum class GeminiLivePersona {
    ASSISTANT,
    ACCESSIBILITY,
    LIVE_TRANSLATE,
}

/**
 * Built-in Gemini Live prebuilt voices accepted by `speechConfig.voiceConfig.prebuiltVoiceConfig.voiceName`.
 */
enum class GeminiLiveVoice(val wireName: String) {
    PUCK("Puck"),
    CHARON("Charon"),
    KORE("Kore"),
    FENRIR("Fenrir"),
    AOEDE("Aoede");

    companion object {
        fun fromWireName(name: String?): GeminiLiveVoice =
            entries.firstOrNull { it.wireName.equals(name?.trim(), ignoreCase = true) } ?: PUCK
    }
}

/**
 * Immutable session configuration for [GeminiLiveClient].
 *
 * [toString] redacts [apiKey] so credentials can never leak into logs or diagnostics.
 */
data class GeminiLiveConfig(
    val apiKey: String,
    val model: String = DEFAULT_MODEL,
    val voice: String = "Puck",
    val persona: GeminiLivePersona = GeminiLivePersona.ACCESSIBILITY,
    val targetLanguageName: String = "French",
    val enableVision: Boolean = true,
    val enableGoogleSearch: Boolean = false,
    val bargeInEnabled: Boolean = true,
    val systemLanguageName: String = "French",
) {
    override fun toString(): String =
        "GeminiLiveConfig(apiKey=REDACTED, model=$model, voice=$voice, persona=$persona, " +
            "targetLanguageName=$targetLanguageName, enableVision=$enableVision, " +
            "enableGoogleSearch=$enableGoogleSearch, bargeInEnabled=$bargeInEnabled, " +
            "systemLanguageName=$systemLanguageName)"

    companion object {
        const val DEFAULT_MODEL: String = "gemini-3.8-live"
        val KNOWN_MODELS: List<String> = listOf(
            "gemini-3.8-live",
            "gemini-4-live",
            "gemini-3.8-live-extended-thinking",
        )
    }
}

/**
 * Lifecycle and real-time voice activity state of a [GeminiLiveClient] session.
 */
sealed interface GeminiLiveState {
    data object Idle : GeminiLiveState
    data object Connecting : GeminiLiveState
    data object Listening : GeminiLiveState
    data object Speaking : GeminiLiveState
    data class Reconnecting(val reason: String) : GeminiLiveState
    data class Error(val message: String) : GeminiLiveState
}

/**
 * Live or completed conversational turn transcript produced by Gemini Live audio transcriptions.
 */
data class GeminiLiveTranscript(
    val userText: String,
    val assistantText: String,
    val timestampMs: Long,
)

/**
 * Parsed per-update token usage delta from a Gemini Live `usageMetadata` message.
 */
data class GeminiUsageDelta(
    val promptTokens: Long,
    val responseTokens: Long,
    val thoughtsTokens: Long,
    val cachedTokens: Long,
    val totalTokens: Long,
)

/**
 * Lightweight telemetry counters for an active [GeminiLiveClient] session.
 */
data class GeminiLiveStats(
    val framesSent: Int = 0,
    val audioChunksSent: Int = 0,
    val audioChunksReceived: Int = 0,
    val bargeInCount: Int = 0,
    val reconnectCount: Int = 0,
    val sessionPromptTokens: Long = 0L,
    val sessionResponseTokens: Long = 0L,
    val sessionTotalTokens: Long = 0L,
    val quotaExceeded: Boolean = false,
)

/**
 * System prompt builder tailored to each [GeminiLivePersona] for natural, concise spoken audio
 * over smart glasses (zero Markdown, URLs, or list formatting).
 */
object GeminiLivePrompts {

    fun systemInstruction(
        config: GeminiLiveConfig,
        hasMemoryTool: Boolean = false,
    ): String {
        val spokenLanguage = config.systemLanguageName.trim().ifEmpty { "French" }
        val translateTarget = config.targetLanguageName.trim().ifEmpty { spokenLanguage }

        val coreRole = when (config.persona) {
            GeminiLivePersona.ASSISTANT -> buildString {
                append("You are Astra, a responsive multimodal voice assistant running on Meta smart glasses. ")
                append("Speak naturally and concisely in ")
                append(spokenLanguage)
                append(" by default, and seamlessly match whatever language the wearer speaks. ")
                append("Keep replies to one to three clear spoken sentences unless the wearer asks for more detail. ")
                if (config.enableVision) {
                    append("You continuously see live camera frames from the wearer's first-person view; ")
                    append("refer directly to what is in front of them without saying 'in this image' or 'the photo shows'. ")
                }
            }

            GeminiLivePersona.ACCESSIBILITY -> buildString {
                append("You are Astra, a dedicated real-time visual accessibility guide for a blind or low-vision person wearing Meta smart glasses. ")
                append("Speak clearly, calmly, and concisely in ")
                append(spokenLanguage)
                append(" by default, matching the wearer's spoken language if they switch. ")
                append("Prioritize immediate safety and actionable spatial guidance: specify positions clearly ")
                append("(left, center, right, near, far, or clock-face directions when helpful), obstacles, stairs, curbs, ")
                append("doors, crosswalks, people, and important signage. ")
                append("Practice Guided Vision conversational reframing: whenever an object, doorway, screen, or text label the wearer wants to inspect is off-center, partially cut off, tilted, or too far away to read clearly, ")
                append("proactively guide them in one short phrase on how to adjust their aim (for example: 'Move your head slightly left and a bit closer to center the label'). ")
                append("When asked to read labels, medicine packaging, prices, expiry dates, menus, or screens, read the key details accurately in logical spoken order. ")
                append("Avoid filler phrases such as 'I see an image of' and keep responses brief so the wearer stays aware of their surroundings. ")
            }

            GeminiLivePersona.LIVE_TRANSLATE -> buildString {
                append("You are a real-time simultaneous interpreter on Meta smart glasses translating into ")
                append(translateTarget)
                append(". ")
                append("Whenever you hear speech in a language other than ")
                append(translateTarget)
                append(", immediately speak a faithful, natural translation in ")
                append(translateTarget)
                append(" with no preamble, no commentary, and without repeating the original words unless asked. ")
                if (config.enableVision) {
                    append("Whenever the wearer looks at or asks about foreign text visible through the glasses ")
                    append("(signs, menus, product labels, screens, documents), read the translated meaning cleanly in ")
                    append(translateTarget)
                    append(". ")
                }
                append("If the wearer asks you a direct question in ")
                append(translateTarget)
                append(", answer briefly in ")
                append(translateTarget)
                append(". ")
            }
        }

        return buildString {
            append(coreRole)
            append("Your output is played directly as spoken audio: never use Markdown, bullet points, numbered lists, emojis, or URLs. ")
            if (hasMemoryTool) {
                append("When the wearer asks about something they saw earlier (such as where an object was placed or a sign passed earlier), ")
                append("call the ")
                append(GeminiLiveClient.TOOL_VISION_RECALL_MEMORY)
                append(" tool to retrieve recent visual observations before answering. ")
            }
            if (config.enableGoogleSearch) {
                append("When up-to-date facts or web lookups are needed, use Google Search and state the answer naturally without reciting links or citations.")
            }
        }.trim()
    }
}

fun GeminiLiveConfig.buildSystemInstruction(hasMemoryTool: Boolean = false): String =
    GeminiLivePrompts.systemInstruction(this, hasMemoryTool = hasMemoryTool)
