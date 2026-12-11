package com.tapnote.ui

import com.tapnote.data.MicSource
import com.tapnote.data.Recording
import com.tapnote.data.RecordingStatus
import com.tapnote.data.TriggerSource
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val dateFmt = SimpleDateFormat("EEE d MMM, HH:mm", Locale.getDefault())

fun formatDate(ms: Long): String = dateFmt.format(Date(ms))

fun formatDuration(ms: Long): String {
    val s = ms / 1000
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

fun sourceLabel(s: MicSource) = if (s == MicSource.WATCH) "Watch mic" else "Phone mic"

fun triggerLabel(t: TriggerSource) = when (t) {
    TriggerSource.WATCH_VOICE -> "watch voice button"
    TriggerSource.WATCH_MEDIA -> "watch play/pause"
    TriggerSource.PHONE -> "phone"
    TriggerSource.SLIDER -> "alert slider"
    TriggerSource.VOLUME -> "volume double-press"
}

fun statusLabel(r: Recording) = when (r.status) {
    RecordingStatus.RECORDING -> "Recording"
    RecordingStatus.QUEUED -> if (r.error?.startsWith("Waiting for network") == true) "Waiting for network" else "Queued"
    RecordingStatus.TRANSCRIBING -> "Transcribing…"
    RecordingStatus.DONE -> "Done"
    RecordingStatus.FAILED -> "Failed"
    RecordingStatus.SAVED -> "Saved"
}
