package com.visorapps.aivision.live

import com.visorapps.aivision.domain.LiveAudioChannel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LiveAudioRoutingTest {

    @Test
    fun liveAudioChannelMapsWireNamesAndDefaultsToHfpCall() {
        assertEquals(LiveAudioChannel.BLUETOOTH_HFP_CALL, LiveAudioChannel.fromWireName(null))
        assertEquals(LiveAudioChannel.BLUETOOTH_HFP_CALL, LiveAudioChannel.fromWireName("unknown"))
        assertEquals(LiveAudioChannel.BLUETOOTH_HFP_CALL, LiveAudioChannel.fromWireName("bluetooth_hfp"))
        assertEquals(LiveAudioChannel.GLASSES_VDK_TTS, LiveAudioChannel.fromWireName("glasses_vdk_tts"))
        assertEquals(LiveAudioChannel.BLUETOOTH_MEDIA_A2DP, LiveAudioChannel.fromWireName("BLUETOOTH_A2DP"))
        assertEquals(LiveAudioChannel.PHONE_SPEAKER, LiveAudioChannel.fromWireName(" phone_speaker "))
    }

    @Test
    fun incrementalSentenceExtractorEmitsSentencesPreservingDecimals() {
        val extractor = GeminiLiveClient.IncrementalSentenceExtractor()

        assertEquals(emptyList<String>(), extractor.append("The door is 3.5 "))
        assertEquals(
            listOf("The door is 3.5 meters ahead."),
            extractor.append("meters ahead. Step "),
        )
        assertEquals(
            listOf("Step slightly left!", "Ready?"),
            extractor.append("slightly left! Ready?\nNext line"),
        )
        assertEquals("Next line", extractor.flush())
    }

    @Test
    fun incrementalSentenceExtractorClearDiscardsOnBargeIn() {
        val extractor = GeminiLiveClient.IncrementalSentenceExtractor()
        assertEquals(emptyList<String>(), extractor.append("Interrupted mid-sentence"))
        extractor.clear()
        assertNull(extractor.flush())
    }
}
