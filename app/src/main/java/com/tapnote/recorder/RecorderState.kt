package com.tapnote.recorder

import com.tapnote.data.MicSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

sealed interface RecorderState {
    /** Service not running: watch presses only work through the voice-button activity. */
    data object Off : RecorderState
    /** Service running and listening for watch presses. */
    data object Armed : RecorderState
    data object Starting : RecorderState
    data class Recording(
        val recordingId: Long,
        val startedAt: Long,
        val source: MicSource,
        val fellBack: Boolean,
    ) : RecorderState
}

object RecorderBus {
    internal val mutable = MutableStateFlow<RecorderState>(RecorderState.Off)
    val state: StateFlow<RecorderState> = mutable
    val serviceRunning get() = state.value != RecorderState.Off
    val busy get() = state.value is RecorderState.Recording || state.value == RecorderState.Starting
}
