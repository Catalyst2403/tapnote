package com.tapnote.ui

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tapnote.audio.MicTester
import com.tapnote.data.MicSource
import com.tapnote.recorder.RecorderBus
import com.tapnote.recorder.RecorderService
import com.tapnote.trigger.EventLog
import kotlinx.coroutines.launch

private data class MicCase(val key: String, val label: String, val source: MicSource, val rate: Int,
                           val phoneMic: com.tapnote.settings.PhoneMic? = null)

/** Plain-language result of a mic test. Peak is out of 32767; below 200 is silence. */
private fun verdict(source: MicSource, r: MicTester.Result?): String = when {
    r == null && source == MicSource.WATCH -> "✗ Watch refused to open its mic"
    r == null -> "✗ Couldn't open this mic"
    r.peak < 200 && source == MicSource.WATCH -> "✗ Link opened, but the watch sent silence (its mic stayed off)"
    r.peak < 200 -> "✗ Silence: nothing was picked up"
    source == MicSource.WATCH -> "✓ Real sound from the watch mic"
    else -> "✓ Real sound"
}

private val CASES = listOf(
    MicCase("w16", "Watch 16 kHz", MicSource.WATCH, 16000),
    MicCase("w8", "Watch 8 kHz", MicSource.WATCH, 8000),
    MicCase("p16", "Phone: voice", MicSource.PHONE, 16000, com.tapnote.settings.PhoneMic.VOICE),
    MicCase("pcam", "Phone: camcorder (all mics)", MicSource.PHONE, 16000, com.tapnote.settings.PhoneMic.CAMCORDER),
    MicCase("praw", "Phone: unprocessed", MicSource.PHONE, 16000, com.tapnote.settings.PhoneMic.RAW),
)

/** Spike 1 (mic capture per source/rate) and Spike 2 (trigger event log). */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun DiagnosticsScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val log by EventLog.lines.collectAsStateWithLifecycle()
    val results = remember { mutableStateMapOf<String, MicTester.Result?>() }
    var status by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }

    Scaffold(topBar = {
        TopAppBar(title = { Text("Diagnostics") },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } })
    }) { pad ->
        LazyColumn(Modifier.padding(pad).padding(horizontal = 16.dp).fillMaxSize()) {
            item {
                SectionTitle("1 · Watch mic test")
                Hint("Record 10 s from each source, play it back, and compare. Watch audio should sound like a normal phone call.")
                for (c in CASES) {
                    val r = results[c.key]
                    Text(c.label, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 10.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(enabled = !busy, onClick = {
                            if (RecorderBus.busy) { status = "Stop the current recording first"; return@FilledTonalButton }
                            busy = true
                            status = "Recording ${c.label} for 10 s… talk now"
                            scope.launch {
                                val res = MicTester(ctx).record(c.source, c.rate, 10, c.key, c.phoneMic)
                                results[c.key] = res
                                status = "${c.label}: " + verdict(c.source, res)
                                EventLog.add("MICTEST ${c.label}: " + (res?.let { "ok rate=${it.sampleRate} peak=${it.peak}" } ?: "failed"))
                                busy = false
                            }
                        }) { Text("Record 10 s") }
                        OutlinedButton(enabled = r != null && !busy, onClick = { r?.let { MicTester.play(it.file) } }) { Text("Play") }
                    }
                    if (r != null) Hint(verdict(c.source, r) + " · ${r.sampleRate} Hz, peak ${r.peak}")
                }
                if (status.isNotEmpty()) Text(status, modifier = Modifier.padding(top = 8.dp))

                SectionTitle("2 · Watch button test")
                Hint("Press the watch's voice button and its play/pause, with the phone unlocked and then locked. Each event appears below.")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        runCatching {
                            ctx.startActivity(Intent(Intent.ACTION_VOICE_COMMAND).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        }
                    }) { Text("Pick TapNote for voice button") }
                    OutlinedButton(onClick = {
                        RecorderService.send(ctx, RecorderService.ACTION_RECLAIM_MEDIA, origin = "diagnostics")
                    }) { Text("Reclaim play/pause") }
                    OutlinedButton(onClick = { clipboard.setText(AnnotatedString(log.joinToString("\n"))) }) { Text("Copy log") }
                    OutlinedButton(onClick = { EventLog.clear() }) { Text("Clear") }
                }
                Hint("\"Pick TapNote…\" fires the same request the watch sends. If Android asks which app to use, choose TapNote › Always. Note: this press counts as a toggle.")
                SectionTitle("Event log")
            }
            items(log.asReversed()) { line ->
                Text(line, fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 14.sp)
            }
            item { Column(Modifier.padding(bottom = 32.dp)) {} }
        }
    }
}
