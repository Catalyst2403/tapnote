package com.tapnote.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tapnote.data.AppDatabase
import com.tapnote.data.MicSource
import com.tapnote.data.Recording
import com.tapnote.data.RecordingStatus
import com.tapnote.data.TriggerSource
import com.tapnote.recorder.RecorderBus
import com.tapnote.recorder.RecorderService
import com.tapnote.recorder.RecorderState
import com.tapnote.settings.Settings
import com.tapnote.transcribe.TranscriptionQueue
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(onOpen: (Long) -> Unit, onSettings: () -> Unit, onDiagnostics: () -> Unit) {
    val ctx = LocalContext.current
    val dao = remember { AppDatabase.get(ctx).dao() }
    val settings = remember { Settings(ctx) }
    val recordings by dao.observeAll().collectAsStateWithLifecycle(emptyList())
    val state by RecorderBus.state.collectAsStateWithLifecycle()
    var source by remember { mutableStateOf(settings.defaultSource) }
    val scope = rememberCoroutineScope()

    Scaffold(topBar = {
        TopAppBar(title = { Text("TapNote") }, actions = {
            TextButton(onClick = onDiagnostics) { Text("Diagnostics") }
            IconButton(onClick = onSettings) { Icon(Icons.Default.Settings, contentDescription = "Settings") }
        })
    }) { pad ->
        LazyColumn(
            Modifier.padding(pad).fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                RecordPanel(
                    state = state,
                    source = source,
                    onSource = { source = it; settings.defaultSource = it },
                    onToggle = { RecorderService.send(ctx, RecorderService.ACTION_TOGGLE, TriggerSource.PHONE, "in-app button") },
                    onArm = { RecorderService.send(ctx, RecorderService.ACTION_ARM, origin = "home") },
                )
            }
            if (recordings.isEmpty()) {
                item {
                    Text(
                        "No recordings yet. Press your watch button or the red button to start.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 24.dp),
                    )
                }
            }
            items(recordings, key = { it.id }) { r ->
                RecordingRow(r, onClick = { onOpen(r.id) }, onRetry = {
                    scope.launch {
                        dao.setStatus(r.id, RecordingStatus.QUEUED, null)
                        TranscriptionQueue.enqueue(ctx, r.id)
                    }
                })
            }
        }
    }
}

@Composable
private fun RecordPanel(
    state: RecorderState,
    source: MicSource,
    onSource: (MicSource) -> Unit,
    onToggle: () -> Unit,
    onArm: () -> Unit,
) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(state) {
        while (state is RecorderState.Recording) {
            now = System.currentTimeMillis()
            delay(500)
        }
    }
    val recording = state is RecorderState.Recording || state == RecorderState.Starting
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = source == MicSource.WATCH, onClick = { onSource(MicSource.WATCH) },
                label = { Text("Watch mic") }, enabled = !recording)
            FilterChip(selected = source == MicSource.PHONE, onClick = { onSource(MicSource.PHONE) },
                label = { Text("Phone mic") }, enabled = !recording)
        }
        Spacer(Modifier.size(20.dp))
        Button(
            onClick = onToggle,
            shape = CircleShape,
            modifier = Modifier.size(168.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = if (recording) Color(0xFF424242) else RecordRed,
                contentColor = Color.White,
            ),
        ) {
            Text(
                when (state) {
                    RecorderState.Starting -> "…"
                    is RecorderState.Recording -> "STOP"
                    else -> "REC"
                },
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
            )
        }
        Spacer(Modifier.size(16.dp))
        when (state) {
            is RecorderState.Recording -> {
                Text(formatDuration(now - state.startedAt), style = MaterialTheme.typography.headlineSmall)
                Text(
                    if (state.fellBack) "Recording on phone mic (watch mic unavailable)" else "Recording · ${sourceLabel(state.source)}",
                    color = if (state.fellBack) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            RecorderState.Starting -> Text("Opening ${sourceLabel(source).lowercase()}…")
            RecorderState.Armed -> Text("Ready. Press your watch button to record.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            RecorderState.Off -> Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Watch buttons aren't listening.", color = MaterialTheme.colorScheme.error)
                Spacer(Modifier.width(4.dp))
                TextButton(onClick = onArm) { Text("Turn on") }
            }
        }
    }
}

@Composable
private fun RecordingRow(r: Recording, onClick: () -> Unit, onRetry: () -> Unit) {
    Card(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(formatDate(r.startedAt), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                Text(
                    statusLabel(r),
                    style = MaterialTheme.typography.labelMedium,
                    color = if (r.status == RecordingStatus.FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                )
            }
            Text(
                "${formatDuration(r.durationMs)} · ${sourceLabel(r.source)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val line = when {
                r.status == RecordingStatus.FAILED -> r.error ?: "Transcription failed"
                r.title != null -> r.title + (r.todos?.lines()?.count { it.isNotBlank() }?.takeIf { it > 0 }
                    ?.let { " · $it to-do" + if (it == 1) "" else "s" } ?: "")
                r.transcript != null -> r.transcript.lineSequence().firstOrNull { it.isNotBlank() } ?: ""
                else -> null
            }
            if (line != null) {
                Spacer(Modifier.size(6.dp))
                Text(
                    line, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    color = if (r.status == RecordingStatus.FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                )
            }
            if (r.status == RecordingStatus.FAILED) {
                TextButton(onClick = onRetry) { Text("Retry") }
            }
        }
    }
}
