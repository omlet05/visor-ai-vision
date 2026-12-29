package com.visorapps.aivision

import com.macedonga.visor.kit.protocol.ListeningStart
import com.macedonga.visor.kit.protocol.Scope
import com.visorapps.aivision.domain.AppSettings
import com.visorapps.aivision.domain.HoldIntentAction
import com.visorapps.aivision.domain.VisionRuntimeState
import com.visorapps.aivision.service.AssistantListeningTracker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Visor430IntegrationTest {

    @Test
    fun holdIntentActionMapsAllWireNamesAndDefaultsToDescribeScene() {
        assertEquals(HoldIntentAction.DESCRIBE_SCENE, AppSettings().visorHoldIntentAction)
        assertEquals(HoldIntentAction.DESCRIBE_SCENE, HoldIntentAction.fromWireName(null))
        assertEquals(HoldIntentAction.DESCRIBE_SCENE, HoldIntentAction.fromWireName(""))
        assertEquals(HoldIntentAction.DESCRIBE_SCENE, HoldIntentAction.fromWireName("unknown"))
        assertEquals(HoldIntentAction.DESCRIBE_SCENE, HoldIntentAction.fromWireName("describe_scene"))
        assertEquals(HoldIntentAction.READ_TEXT, HoldIntentAction.fromWireName("READ_TEXT"))
        assertEquals(HoldIntentAction.TRANSLATE_PHOTO, HoldIntentAction.fromWireName(" translate_photo "))
        assertEquals(HoldIntentAction.TOGGLE_LIVE, HoldIntentAction.fromWireName("toggle_live"))
        assertEquals(HoldIntentAction.TOGGLE_GEMINI_LIVE, HoldIntentAction.fromWireName("toggle_gemini_live"))
        assertEquals(HoldIntentAction.OFF, HoldIntentAction.fromWireName("off"))
    }

    @Test
    fun listeningScopeIsOptionalAndIncludedInRequiredScopes() {
        assertTrue(Scope.LISTENING in VisionRuntimeState.OPTIONAL_SCOPES)
        assertTrue(Scope.LISTENING in VisionRuntimeState.REQUIRED_SCOPES)
        assertFalse(Scope.LISTENING in VisionRuntimeState.CORE_SCOPES)
    }

    @Test
    fun assistantListeningTrackerSilencesSpeechAndPausesCompetingLiveOnLiveAi() {
        val tracker = AssistantListeningTracker()

        val wake = tracker.onEvent(id = "turn-1", open = true, startId = ListeningStart.WAKE_WORD.id)
        assertTrue(wake.isListening)
        assertEquals(ListeningStart.WAKE_WORD.id, wake.activeStartId)
        assertTrue(wake.shouldStopSpeech)
        assertFalse(wake.shouldStopCompetingLive)

        val liveAi = tracker.onEvent(id = "turn-2", open = true, startId = ListeningStart.LIVE_AI.id)
        assertTrue(liveAi.isListening)
        assertEquals(ListeningStart.LIVE_AI.id, liveAi.activeStartId)
        assertTrue(liveAi.shouldStopSpeech)
        assertTrue(liveAi.shouldStopCompetingLive)

        val closeFirst = tracker.onEvent(id = "turn-1", open = false, startId = ListeningStart.WAKE_WORD.id)
        assertTrue(closeFirst.isListening)
        assertEquals(ListeningStart.LIVE_AI.id, closeFirst.activeStartId)
        assertFalse(closeFirst.shouldStopSpeech)
        assertFalse(closeFirst.shouldStopCompetingLive)

        val closeSecond = tracker.onEvent(id = "turn-2", open = false, startId = ListeningStart.LIVE_AI.id)
        assertFalse(closeSecond.isListening)
        assertNull(closeSecond.activeStartId)
    }

    @Test
    fun assistantListeningTrackerHandlesIdempotentCloseAndReset() {
        val tracker = AssistantListeningTracker()

        val closeUnknown = tracker.onEvent(id = "missing", open = false, startId = ListeningStart.OTHER.id)
        assertFalse(closeUnknown.isListening)
        assertNull(closeUnknown.activeStartId)

        tracker.onEvent(id = "turn-a", open = true, startId = ListeningStart.FOLLOW_UP.id)
        val afterReset = tracker.reset()
        assertFalse(afterReset.isListening)
        assertNull(afterReset.activeStartId)
        assertFalse(afterReset.shouldStopSpeech)
        assertFalse(afterReset.shouldStopCompetingLive)
    }
}
