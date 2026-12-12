package com.tapnote.transcribe

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.tapnote.audio.Resampler
import com.tapnote.audio.SpeechGate
import com.tapnote.audio.Wav
import com.tapnote.data.AppDatabase
import com.tapnote.data.ChunkStatus
import com.tapnote.data.RecordingStatus
import com.tapnote.recorder.Notifs
import com.tapnote.settings.Provider
import com.tapnote.settings.SecretStore
import com.tapnote.settings.Settings
import com.tapnote.trigger.EventLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.TimeUnit

object TranscriptionQueue {
    fun workName(id: Long) = "transcribe-$id"

    fun enqueue(ctx: Context, id: Long) {
        val req = OneTimeWorkRequestBuilder<TranscriptionWorker>()
            .setInputData(workDataOf(TranscriptionWorker.KEY_ID to id))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .build()
        WorkManager.getInstance(ctx).enqueueUniqueWork(workName(id), ExistingWorkPolicy.REPLACE, req)
    }

    fun cancel(ctx: Context, id: Long) = WorkManager.getInstance(ctx).cancelUniqueWork(workName(id))

    fun hasProvider(ctx: Context) = providers(ctx).isNotEmpty()

    /** Primary provider first, the other as fallback if it has a key. */
    fun providers(ctx: Context): List<TranscriptionProvider> {
        val s = Settings(ctx)
        val secrets = SecretStore(ctx)
        val muse = secrets.get(SecretStore.MUSE_KEY)?.let { MuseProvider(it, s.museBaseUrl, s.museModel) }
        val lang = s.language
        val whisper = secrets.get(SecretStore.WHISPER_KEY)?.let { WhisperProvider(it, s.whisperBaseUrl, s.whisperModel, lang.code, lang.prompt) }
        return if (s.provider == Provider.MUSE) listOfNotNull(muse, whisper) else listOfNotNull(whisper, muse)
    }
}

/** Uploads a recording's chunks in order, joins the text and saves the transcript (FR-14..17). */
class TranscriptionWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    companion object {
        const val KEY_ID = "id"
        private const val MAX_SERVER_RETRIES = 6
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val ctx = applicationContext
        val id = inputData.getLong(KEY_ID, -1)
        val dao = AppDatabase.get(ctx).dao()
        val rec = dao.get(id) ?: return@withContext Result.success()
        if (rec.status == RecordingStatus.DONE || rec.status == RecordingStatus.RECORDING) return@withContext Result.success()

        val providers = TranscriptionQueue.providers(ctx)
        if (providers.isEmpty()) {
            dao.setStatus(id, RecordingStatus.SAVED, null)
            Notifs.status(ctx, id, "Recording saved", "Add an API key in Settings to transcribe it.")
            return@withContext Result.success()
        }

        dao.setStatus(id, RecordingStatus.TRANSCRIBING, null)
        Notifs.status(ctx, id, "Transcribing…", "Uploading audio")
        try {
            for (c in dao.chunks(id)) {
                if (c.status == ChunkStatus.DONE) continue
                val f = File(c.filePath)
                if (!f.exists()) throw TranscriptionException("Audio file for part ${c.index + 1} is missing", false)
                val pcm = Wav.read(f)
                if (pcm.samples.size < pcm.sampleRate / 4) { // < 0.25 s: nothing worth sending
                    dao.setChunkText(id, c.index, "")
                    continue
                }
                // Skip parts with no speech and shorten long silences: both make Whisper invent text.
                val gated = SpeechGate.process(pcm)
                EventLog.add("TRANSCRIBE id=$id part ${c.index + 1}: speech ${gated.speechMs / 1000.0}s, silence cut ${gated.removedMs / 1000}s")
                if (!gated.hasSpeech) {
                    dao.setChunkText(id, c.index, "")
                    continue
                }
                val wav = Wav.encode(Resampler.toAtLeast16k(gated.pcm))
                val heard = Http.transcribeWithFallback(providers, wav).trim()
                val text = if (Hallucinations.isNoise(heard, gated.speechMs)) "" else heard
                dao.setChunkText(id, c.index, text)
            }
            val joined = dao.chunks(id).mapNotNull { it.text?.trim() }.filter { it.isNotEmpty() }.joinToString(" ")
            val transcript = joined.ifEmpty { "(No speech detected)" }
            dao.setTranscript(id, transcript)
            dao.setNotes(id, null, null, null)
            val notes = if (Settings(ctx).summaryEnabled && joined.isNotEmpty()) summarize(ctx, id, joined) else null
            if (notes != null) {
                val todoLine = if (notes.todos.isEmpty()) "" else "\n${notes.todos.size} to-do${if (notes.todos.size == 1) "" else "s"}: ${notes.todos.first()}"
                Notifs.status(ctx, id, notes.title.ifEmpty { "Notes ready" }, (notes.summary.firstOrNull() ?: transcript.take(200)) + todoLine)
            } else {
                Notifs.status(ctx, id, "Transcript ready", transcript.take(300))
            }
            Result.success()
        } catch (e: TranscriptionException) {
            EventLog.add("TRANSCRIBE id=$id failed: ${e.message?.take(160)}")
            when {
                e.network -> {
                    dao.setStatus(id, RecordingStatus.QUEUED, "Waiting for network")
                    Notifs.status(ctx, id, "Waiting for network", "Will transcribe automatically when you're back online")
                    Result.retry()
                }
                e.retryable && runAttemptCount < MAX_SERVER_RETRIES -> {
                    dao.setStatus(id, RecordingStatus.QUEUED, "Retrying: ${e.message}")
                    Result.retry()
                }
                else -> {
                    dao.setStatus(id, RecordingStatus.FAILED, e.message)
                    Notifs.status(ctx, id, "Transcription failed", e.message ?: "Unknown error")
                    Result.failure()
                }
            }
        }
    }
}

/**
 * Writes and saves a recording's notes. A failure here never fails the transcript:
 * the user can tap Summarize later.
 */
suspend fun summarize(ctx: Context, id: Long, transcript: String): Notes? = withContext(Dispatchers.IO) {
    if (!Summarizer.worthSummarizing(transcript)) return@withContext null
    val summarizer = Summarizer.from(ctx) ?: return@withContext null
    try {
        val notes = summarizer.summarize(transcript)
        AppDatabase.get(ctx).dao().setNotes(
            id, notes.title.ifEmpty { null },
            notes.summary.joinToString("\n").ifEmpty { null },
            notes.todos.joinToString("\n").ifEmpty { null },
        )
        EventLog.add("SUMMARY id=$id: ${notes.summary.size} points, ${notes.todos.size} to-dos")
        notes
    } catch (e: TranscriptionException) {
        EventLog.add("SUMMARY id=$id failed: ${e.message?.take(160)}")
        null
    }
}
