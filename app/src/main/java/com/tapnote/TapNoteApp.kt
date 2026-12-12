package com.tapnote

import android.app.Application
import com.tapnote.audio.Wav
import com.tapnote.data.AppDatabase
import com.tapnote.data.ChunkStatus
import com.tapnote.data.RecordingStatus
import com.tapnote.recorder.Notifs
import com.tapnote.transcribe.TranscriptionQueue
import com.tapnote.trigger.EventLog
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.concurrent.thread

class TapNoteApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Notifs.createChannels(this)
        EventLog.init(this)
        com.tapnote.transcribe.segmentLog = { EventLog.add("WHISPER $it") }
        thread(name = "recover") { recoverInterrupted() }
    }

    /**
     * A fresh process has no live recording, so anything still marked RECORDING was cut off
     * by a crash or kill. Repair the WAV headers and queue it for transcription (FR-12).
     */
    private fun recoverInterrupted() = runBlocking {
        val dao = AppDatabase.get(this@TapNoteApp).dao()
        val canTranscribe = TranscriptionQueue.hasProvider(this@TapNoteApp)
        // Recordings that "failed" only for lack of a key are just saved audio.
        for (rec in dao.withStatus(RecordingStatus.FAILED)) {
            if (rec.error?.startsWith("No API key") == true) dao.setStatus(rec.id, RecordingStatus.SAVED, null)
        }
        for (rec in dao.withStatus(RecordingStatus.RECORDING)) {
            var total = 0L
            for (c in dao.chunks(rec.id)) {
                val f = File(c.filePath)
                if (!f.exists()) continue
                Wav.fixHeader(f, c.sampleRate)
                val dur = Wav.durationMs((f.length() - Wav.HEADER_BYTES) / 2, c.sampleRate)
                total += dur
                dao.upsertChunk(c.copy(durationMs = dur, status = if (c.status == ChunkStatus.DONE) c.status else ChunkStatus.PENDING))
            }
            dao.update(rec.copy(
                durationMs = total,
                status = when {
                    total <= 500 -> RecordingStatus.FAILED
                    canTranscribe -> RecordingStatus.QUEUED
                    else -> RecordingStatus.SAVED
                },
                error = if (total > 500) null else "No audio captured",
                note = listOfNotNull(rec.note, "Recovered after TapNote was closed unexpectedly").joinToString(". "),
            ))
            if (total > 500 && canTranscribe) TranscriptionQueue.enqueue(this@TapNoteApp, rec.id)
            EventLog.add("RECOVER recording id=${rec.id} duration=${total}ms")
        }
    }
}
