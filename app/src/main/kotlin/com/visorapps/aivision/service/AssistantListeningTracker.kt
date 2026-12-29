package com.visorapps.aivision.service

import com.macedonga.visor.kit.protocol.ListeningStart

/**
 * Pure-Kotlin state tracker for Visor 4.3.0+ `assistant.listening` sessions (`Scope.LISTENING`).
 *
 * Tracks multiple overlapping listening session IDs safely so Visor AI Vision silences its own
 * TTS whenever Visor's assistant mic is open and yields the camera/audio session if Visor's
 * native `live_ai` mode starts.
 */
internal class AssistantListeningTracker {

    data class ListeningUpdate(
        val isListening: Boolean,
        val activeStartId: String?,
        val shouldStopSpeech: Boolean,
        val shouldStopCompetingLive: Boolean,
    )

    private val openSessions = LinkedHashMap<String, String>()

    @Synchronized
    fun onEvent(id: String, open: Boolean, startId: String): ListeningUpdate {
        val cleanId = id.ifBlank { DEFAULT_SESSION_ID }
        val cleanStart = startId.ifBlank { ListeningStart.OTHER.id }
        return if (open) {
            openSessions[cleanId] = cleanStart
            ListeningUpdate(
                isListening = true,
                activeStartId = cleanStart,
                shouldStopSpeech = true,
                shouldStopCompetingLive = cleanStart == ListeningStart.LIVE_AI.id,
            )
        } else {
            openSessions.remove(cleanId)
            val stillOpen = openSessions.isNotEmpty()
            ListeningUpdate(
                isListening = stillOpen,
                activeStartId = openSessions.values.lastOrNull(),
                shouldStopSpeech = false,
                shouldStopCompetingLive = false,
            )
        }
    }

    @Synchronized
    fun reset(): ListeningUpdate {
        openSessions.clear()
        return ListeningUpdate(
            isListening = false,
            activeStartId = null,
            shouldStopSpeech = false,
            shouldStopCompetingLive = false,
        )
    }

    private companion object {
        const val DEFAULT_SESSION_ID = "default"
    }
}
