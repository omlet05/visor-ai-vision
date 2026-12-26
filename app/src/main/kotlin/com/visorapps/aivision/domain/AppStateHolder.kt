package com.visorapps.aivision.domain

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

class AppStateHolder {

    private val _state = MutableStateFlow(VisionRuntimeState())
    val state: StateFlow<VisionRuntimeState> = _state.asStateFlow()

    val current: VisionRuntimeState
        get() = _state.value

    fun update(transform: (VisionRuntimeState) -> VisionRuntimeState) {
        _state.update(transform)
    }

    fun recordAnnouncement(
        text: String,
        source: AnalysisSource,
        backendLabel: String? = null,
        addToHistory: Boolean = true,
    ) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        val now = System.currentTimeMillis()
        _state.update { current ->
            val nextSeq = current.announcementSeq + 1L
            val nextHistory = if (addToHistory) {
                val entry = VisionHistoryEntry(
                    id = nextSeq,
                    text = trimmed,
                    source = source,
                    backendLabel = backendLabel,
                    timestampMs = now,
                )
                (listOf(entry) + current.history).take(MAX_HISTORY_ITEMS)
            } else {
                current.history
            }
            current.copy(
                lastAnnouncement = trimmed,
                lastAnnouncementSource = source,
                lastAnnouncementBackend = backendLabel,
                lastAnnouncementTimeMs = now,
                announcementSeq = nextSeq,
                history = nextHistory,
            )
        }
    }

    private companion object {
        const val MAX_HISTORY_ITEMS = 20
    }
}
