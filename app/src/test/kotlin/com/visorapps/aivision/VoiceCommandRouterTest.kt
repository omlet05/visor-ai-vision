package com.visorapps.aivision.service

import com.macedonga.visor.kit.protocol.KitInternal
import com.macedonga.visor.kit.protocol.VoiceRequest
import org.junit.Assert.assertEquals
import org.junit.Test

class VoiceCommandRouterTest {

    @Test
    fun englishCommandsRouteToExpectedIntents() {
        assertIntent(VoiceIntent.DESCRIBE_SCENE, "describe the scene")
        assertIntent(VoiceIntent.READ_TEXT, "read text on the sign")
        assertIntent(VoiceIntent.TRANSLATE_PHOTO, "translate this photo")
        assertIntent(VoiceIntent.RECALL_MEMORY, "what did i see")
        assertIntent(VoiceIntent.RECALL_MEMORY, "where did i put my keys")
        assertIntent(VoiceIntent.START_GEMINI_LIVE, "start gemini live")
        assertIntent(VoiceIntent.START_VOICE_TRANSLATE, "voice translate")
        assertIntent(VoiceIntent.STOP_LIVE, "stop live")
    }

    @Test
    fun frenchCommandsRouteToExpectedIntents() {
        assertIntent(VoiceIntent.DESCRIBE_SCENE, "décris la scène")
        assertIntent(VoiceIntent.READ_TEXT, "lis le texte")
        assertIntent(VoiceIntent.TRANSLATE_PHOTO, "traduis cette photo")
        assertIntent(VoiceIntent.RECALL_MEMORY, "où sont mes clés")
        assertIntent(VoiceIntent.RECALL_MEMORY, "qu'est-ce que j'ai vu")
    }

    @Test
    fun frenchLiveAndTranslationCommandsRouteCorrectly() {
        assertIntent(VoiceIntent.START_GEMINI_LIVE, "gemini live")
        assertIntent(VoiceIntent.START_VOICE_TRANSLATE, "traduction vocale")
        assertIntent(VoiceIntent.STOP_LIVE, "arrête la vision")
    }

    @Test
    fun recallClassificationPreservesOriginalSpokenQuery() {
        val request = voiceRequest(
            text = "what did i see",
            phrase = "what did i see",
        )

        assertEquals(VoiceIntent.RECALL_MEMORY, VoiceCommandRouter.classify(request))
        assertEquals("what did i see", request.text)
    }

    @Test
    fun describeAndReadTextCommandsDoNotCollide() {
        assertIntent(VoiceIntent.DESCRIBE_SCENE, "describe the scene")
        assertIntent(VoiceIntent.READ_TEXT, "read text")
        assertIntent(VoiceIntent.TRANSLATE_PHOTO, "translate this sign")
    }

    @Test
    fun wordBoundaryMatchingPreventsFalseLiveOrStopTriggers() {
        assertIntent(VoiceIntent.DESCRIBE_SCENE, "est-ce que le magasin est fermé")
        assertIntent(VoiceIntent.DESCRIBE_SCENE, "le gâteau est coupé en deux")
        assertIntent(VoiceIntent.DESCRIBE_SCENE, "est-ce un vol direct vers Paris")
        assertIntent(VoiceIntent.DESCRIBE_SCENE, "describe the tour guide")
        assertIntent(VoiceIntent.DESCRIBE_SCENE, "utilise la caméra")
        assertIntent(VoiceIntent.START_LIVE, "vision en direct")
        assertIntent(VoiceIntent.START_LIVE, "start live vision")
        assertIntent(VoiceIntent.START_LIVE, "lance le direct", phrase = "vision")
    }

    @Test
    fun extractLocalAiPromptStripsWakePrefixCaseAndAccentInsensitively() {
        assertEquals("quelle heure est-il ?", VoiceCommandRouter.extractLocalAiPrompt("IA locale, quelle heure est-il ?"))
        assertEquals("explain gravity", VoiceCommandRouter.extractLocalAiPrompt("Local AI: explain gravity"))
        assertEquals("summarize this", VoiceCommandRouter.extractLocalAiPrompt("NANO - summarize this"))
        assertEquals("nanotechnology overview", VoiceCommandRouter.extractLocalAiPrompt("nanotechnology overview"))
    }

    private fun assertIntent(expected: VoiceIntent, text: String, phrase: String = "") {
        assertEquals("text: $text", expected, VoiceCommandRouter.classifyText(text, phrase))
    }

    @OptIn(KitInternal::class)
    private fun voiceRequest(text: String, phrase: String): VoiceRequest = VoiceRequest(
        id = "test-request",
        text = text,
        phrase = phrase,
    )
}
