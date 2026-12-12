package com.tapnote.ui

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tapnote.audio.ChunkPlayer
import com.tapnote.data.AppDatabase
import com.tapnote.data.Recording
import com.tapnote.data.RecordingStatus
import com.tapnote.recorder.Notifs
import com.tapnote.transcribe.Summarizer
import com.tapnote.transcribe.TranscriptionQueue
import com.tapnote.transcribe.summarize
import kotlinx.coroutines.launch
import java.io.File

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun DetailScreen(id: Long, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val dao = remember { AppDatabase.get(ctx).dao() }
    val rec by dao.observe(id).collectAsStateWithLifecycle(null)
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    var playing by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var copied by remember { mutableStateOf(false) }
    var summarizing by remember { mutableStateOf(false) }

    DisposableEffect(Unit) { onDispose { ChunkPlayer.stop() } }

    val r = rec
    Scaffold(topBar = {
        TopAppBar(
            title = { Text(r?.let { formatDate(it.startedAt) } ?: "") },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            actions = {
                if (r != null && r.status != RecordingStatus.RECORDING) {
                    IconButton(onClick = { confirmDelete = true }) { Icon(Icons.Default.Delete, "Delete") }
                }
            },
        )
    }) { pad ->
        if (r == null) return@Scaffold
        Column(Modifier.padding(pad).padding(16.dp).fillMaxSize().verticalScroll(rememberScrollState())) {
            Text(
                "${formatDuration(r.durationMs)} · ${sourceLabel(r.source)} · started from ${triggerLabel(r.trigger)}",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            r.note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary) }
            Spacer(Modifier.size(12.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(enabled = r.status != RecordingStatus.RECORDING, onClick = {
                    if (playing) { ChunkPlayer.stop(); playing = false }
                    else scope.launch {
                        val files = dao.chunks(id).map { File(it.filePath) }
                        playing = true
                        ChunkPlayer.playAll(files) { playing = false }
                    }
                }) { Text(if (playing) "Stop" else "Play") }
                val text = r.transcript?.let { notesText(r) }
                OutlinedButton(enabled = text != null, onClick = {
                    clipboard.setText(AnnotatedString(text.orEmpty()))
                    copied = true
                }) { Text(if (copied) "Copied" else "Copy") }
                OutlinedButton(enabled = text != null, onClick = {
                    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
                    ctx.startActivity(Intent.createChooser(send, "Share notes"))
                }) { Text("Share") }
                if (r.status == RecordingStatus.DONE && r.summary == null && Summarizer.worthSummarizing(r.transcript)) {
                    OutlinedButton(enabled = !summarizing, onClick = {
                        summarizing = true
                        scope.launch {
                            val notes = summarize(ctx, id, r.transcript.orEmpty())
                            summarizing = false
                            if (notes == null) android.widget.Toast.makeText(
                                ctx, "Couldn't write the summary. Check the API key and internet.", android.widget.Toast.LENGTH_LONG,
                            ).show()
                        }
                    }) { Text(if (summarizing) "Summarizing…" else "Summarize") }
                }
                OutlinedButton(enabled = r.status != RecordingStatus.RECORDING, onClick = {
                    scope.launch { shareAudio(ctx, dao.chunks(id).map { File(it.filePath) }) }
                }) { Text("Share audio") }
                if (r.status == RecordingStatus.SAVED) {
                    OutlinedButton(onClick = {
                        if (!TranscriptionQueue.hasProvider(ctx)) {
                            android.widget.Toast.makeText(ctx, "Add an API key in Settings first", android.widget.Toast.LENGTH_LONG).show()
                        } else scope.launch {
                            dao.setStatus(id, RecordingStatus.QUEUED, null)
                            TranscriptionQueue.enqueue(ctx, id)
                        }
                    }) { Text("Transcribe") }
                }
                if (r.status == RecordingStatus.FAILED || r.status == RecordingStatus.DONE) {
                    OutlinedButton(onClick = {
                        scope.launch {
                            if (r.status == RecordingStatus.DONE) { dao.resetChunks(id); dao.setNotes(id, null, null, null) }
                            dao.setStatus(id, RecordingStatus.QUEUED, null)
                            TranscriptionQueue.enqueue(ctx, id)
                        }
                    }) { Text(if (r.status == RecordingStatus.FAILED) "Retry" else "Transcribe again") }
                }
            }
            Spacer(Modifier.size(16.dp))
            when (r.status) {
                RecordingStatus.DONE -> SelectionContainer {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        r.title?.let { Text(it, style = MaterialTheme.typography.headlineSmall) }
                        r.summary?.let { s ->
                            NotesHeading("Summary")
                            s.lines().filter { it.isNotBlank() }.forEach { Text("•  $it", style = MaterialTheme.typography.bodyLarge) }
                        }
                        r.todos?.let { t ->
                            NotesHeading("To-dos")
                            t.lines().filter { it.isNotBlank() }.forEach { Text("☐  $it", style = MaterialTheme.typography.bodyLarge) }
                        }
                        if (r.summary != null || r.todos != null) NotesHeading("Transcript")
                        Text(r.transcript.orEmpty(), style = MaterialTheme.typography.bodyLarge)
                    }
                }
                RecordingStatus.FAILED -> Text(r.error ?: "Transcription failed", color = MaterialTheme.colorScheme.error)
                RecordingStatus.SAVED -> Text(
                    "Audio saved. Not transcribed: add an API key in Settings, then tap Transcribe.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                else -> Text(
                    statusLabel(r) + (r.error?.let { "\n$it" } ?: ""),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete recording?") },
            text = { Text("This removes the audio and the transcript from this phone. It can't be undone.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    ChunkPlayer.stop()
                    scope.launch {
                        TranscriptionQueue.cancel(ctx, id)
                        dao.delete(id)
                        File(ctx.filesDir, "recordings/$id").deleteRecursively()
                        Notifs.cancelStatus(ctx, id)
                        onBack()
                    }
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun NotesHeading(text: String) {
    Text(text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 12.dp))
}

/** Title, summary, to-dos and transcript as plain text, for copying and sharing. */
private fun notesText(r: Recording): String = buildString {
    r.title?.let { appendLine(it); appendLine() }
    r.summary?.let { s -> appendLine("Summary"); s.lines().filter { it.isNotBlank() }.forEach { appendLine("• $it") }; appendLine() }
    r.todos?.let { t -> appendLine("To-dos"); t.lines().filter { it.isNotBlank() }.forEach { appendLine("☐ $it") }; appendLine() }
    if (r.summary != null || r.todos != null) appendLine("Transcript")
    append(r.transcript.orEmpty())
}

/** Shares the recording's WAV files (one per 5-minute part) through any app. */
private fun shareAudio(ctx: android.content.Context, files: List<File>) {
    val uris = ArrayList(files.filter { it.exists() }.map {
        androidx.core.content.FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", it)
    })
    if (uris.isEmpty()) return
    val send = if (uris.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0])
    else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
    send.setType("audio/wav").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    ctx.startActivity(Intent.createChooser(send, "Share audio"))
}
