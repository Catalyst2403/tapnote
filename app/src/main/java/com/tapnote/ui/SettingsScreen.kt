package com.tapnote.ui

import android.content.ComponentName
import android.content.pm.PackageManager
import android.provider.Settings as AndroidSettings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.tapnote.audio.MicTester
import com.tapnote.data.MicSource
import com.tapnote.recorder.RecorderBus
import com.tapnote.recorder.RecorderService
import com.tapnote.settings.Provider
import com.tapnote.settings.SecretStore
import com.tapnote.settings.Settings
import com.tapnote.settings.PhoneMic
import com.tapnote.settings.TranscriptLanguage
import com.tapnote.settings.Vibration
import com.tapnote.settings.WatchRate
import com.tapnote.trigger.VoiceTriggerActivity
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val s = remember { Settings(ctx) }
    val secrets = remember { SecretStore(ctx) }
    val scope = rememberCoroutineScope()

    var provider by remember { mutableStateOf(s.provider) }
    var source by remember { mutableStateOf(s.defaultSource) }
    var phoneMic by remember { mutableStateOf(s.phoneMic) }
    var vibration by remember { mutableStateOf(s.vibration) }
    var language by remember { mutableStateOf(s.language) }
    var summaryOn by remember { mutableStateOf(s.summaryEnabled) }
    var autoStop by remember { mutableStateOf(s.autoStopSilenceMin > 0) }
    var rate by remember { mutableStateOf(s.watchRate) }
    var voiceRec by remember { mutableStateOf(s.watchUseVoiceRecognition) }
    var callMode by remember { mutableStateOf(s.watchCallMode) }
    var autoAnswer by remember { mutableStateOf(s.watchAutoAnswer) }
    var voiceTrig by remember { mutableStateOf(s.voiceTriggerEnabled) }
    var mediaTrig by remember { mutableStateOf(s.mediaTriggerEnabled) }
    var sliderTrig by remember { mutableStateOf(s.sliderTriggerEnabled) }
    var volTrig by remember { mutableStateOf(s.volumeTriggerEnabled) }
    var scoStop by remember { mutableStateOf(s.stopOnWatchAudioEnd) }
    var armed by remember { mutableStateOf(s.keepArmed) }
    var whisperUrl by remember { mutableStateOf(s.whisperBaseUrl) }
    var whisperModel by remember { mutableStateOf(s.whisperModel) }
    var micTest by remember { mutableStateOf<String?>(null) }
    var refresh by remember { mutableIntStateOf(0) }

    // Re-read battery/overlay state when returning from system settings.
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) refresh++ }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }

    Scaffold(topBar = {
        TopAppBar(title = { Text("Settings") },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } })
    }) { pad ->
        Column(Modifier.padding(pad).padding(horizontal = 16.dp).fillMaxSize().verticalScroll(rememberScrollState())) {

            SectionTitle("Transcription")
            RadioGroup(
                listOf(Provider.MUSE to "Meta Muse Voice Transcribe (OpenRouter)", Provider.WHISPER to "Whisper (Groq or OpenAI)"),
                provider,
            ) { provider = it; s.provider = it }
            Hint("The other provider is used as a fallback if it also has a key.")
            Text("Language you speak", Modifier.padding(top = 8.dp))
            RadioGroup(
                listOf(
                    TranscriptLanguage.ENGLISH to "English",
                    TranscriptLanguage.HINGLISH to "Hinglish (Hindi + English, Roman letters)",
                    TranscriptLanguage.HINDI to "Hindi (Devanagari)",
                    TranscriptLanguage.AUTO to "Auto-detect (can guess wrong on quiet audio)",
                ),
                language,
            ) { language = it; s.language = it }
            SwitchRow("Summary and to-dos", "After each transcript, write a title, key points and a to-do list with the same API key.", summaryOn) {
                summaryOn = it; s.summaryEnabled = it
            }

            SectionTitle("OpenRouter (Muse)")
            Hint("Get a key at openrouter.ai/keys. About $0.18 per hour of audio.")
            KeyField("OpenRouter API key", SecretStore.MUSE_KEY, secrets)

            SectionTitle("Whisper endpoint")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    whisperUrl = "https://api.groq.com/openai"; whisperModel = "whisper-large-v3-turbo"
                    s.whisperBaseUrl = whisperUrl; s.whisperModel = whisperModel
                }) { Text("Use Groq") }
                OutlinedButton(onClick = {
                    whisperUrl = "https://api.openai.com"; whisperModel = "whisper-1"
                    s.whisperBaseUrl = whisperUrl; s.whisperModel = whisperModel
                }) { Text("Use OpenAI") }
            }
            OutlinedTextField(whisperUrl, { whisperUrl = it; s.whisperBaseUrl = it }, label = { Text("Base URL") },
                singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(whisperModel, { whisperModel = it; s.whisperModel = it }, label = { Text("Model") },
                singleLine = true, modifier = Modifier.fillMaxWidth())
            KeyField("Whisper API key (Groq or OpenAI)", SecretStore.WHISPER_KEY, secrets)

            SectionTitle("Microphone")
            RadioGroup(listOf(MicSource.WATCH to "Watch mic (Bluetooth)", MicSource.PHONE to "Phone mic"), source) {
                source = it; s.defaultSource = it
            }
            Text("Vibration on start/stop", Modifier.padding(top = 8.dp))
            RadioGroup(listOf(Vibration.LIGHT to "Light", Vibration.STRONG to "Strong", Vibration.OFF to "Off"), vibration) {
                vibration = it; s.vibration = it
                com.tapnote.recorder.Haptics.pulse(ctx, 1) // let the user feel the choice
            }
            Text("Phone mic type", Modifier.padding(top = 8.dp))
            RadioGroup(
                listOf(PhoneMic.VOICE to "Voice (tuned for speech)", PhoneMic.CAMCORDER to "Camcorder (all mics, wider pickup)", PhoneMic.RAW to "Unprocessed (no filtering)"),
                phoneMic,
            ) { phoneMic = it; s.phoneMic = it }
            SwitchRow("Auto-stop phone recordings", "Ends a phone-mic recording after 5 minutes without speech, in case you forget to stop. It's still saved and transcribed.", autoStop) {
                autoStop = it; s.autoStopSilenceMin = if (it) 5 else 0
            }
            Text("Watch sample rate", Modifier.padding(top = 8.dp))
            RadioGroup(
                listOf(WatchRate.AUTO to "Auto (16 kHz, else 8 kHz)", WatchRate.HZ16000 to "16 kHz", WatchRate.HZ8000 to "8 kHz"),
                rate,
            ) { rate = it; s.watchRate = it }
            SwitchRow("Use voice-recognition input for the watch",
                "Off: voice-call input (default). Try this if watch audio sounds worse.", voiceRec) {
                voiceRec = it; s.watchUseVoiceRecognition = it
            }
            SwitchRow("Use the watch mic (watch rings, tap Answer)",
                "The Halo only opens its mic for a call answered on the watch. After you press Play, the watch rings: tap Answer to record from the watch, Decline to cancel. Hanging up stops the recording. No answer in 25 s: records on the phone mic.", callMode) {
                callMode = it; s.watchCallMode = it
            }
            if (callMode) SwitchRow("Start without Answer (experimental)",
                "TapNote places the call itself instead of ringing the watch, so one press starts recording. Hang up on the watch to stop. Turn off if the watch records silence.", autoAnswer) {
                autoAnswer = it; s.watchAutoAnswer = it
            }
            Button(enabled = micTest != "Answer on the watch, then talk for 8 s…", onClick = {
                if (RecorderBus.busy) { micTest = "Stop the current recording first"; return@Button }
                micTest = "Answer on the watch, then talk for 8 s…"
                scope.launch {
                    val r = MicTester(ctx).record(MicSource.WATCH, null, 8, "settings")
                    if (r == null) micTest = "Couldn't open the watch mic. Is the watch connected for calls?"
                    else {
                        micTest = "Playing back (${r.sampleRate} Hz)…"
                        MicTester.play(r.file) { micTest = "Done: " + (if (r.peak < 100) "silent (peak ${r.peak}), the watch mic stayed off" else "real sound from the watch (peak ${r.peak})") }
                    }
                }
            }) { Text("Test watch mic (8 s)") }
            micTest?.let { Hint(it) }

            SectionTitle("Watch buttons")
            SwitchRow("Voice-assistant button", "Long-press or voice button on the watch", voiceTrig) {
                voiceTrig = it; s.voiceTriggerEnabled = it
                ctx.packageManager.setComponentEnabledSetting(
                    ComponentName(ctx, VoiceTriggerActivity::class.java),
                    if (it) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    PackageManager.DONT_KILL_APP,
                )
            }
            SwitchRow("Volume double-press", "Press volume up or down twice quickly to start or stop. Works locked, screen off. Applies after the next restart of TapNote.", volTrig) {
                volTrig = it; s.volumeTriggerEnabled = it
            }
            SwitchRow("Alert slider", "Flick the phone's alert slider (e.g. vibrate ↔ silent) to start or stop. Works locked, in a pocket.", sliderTrig) {
                sliderTrig = it; s.sliderTriggerEnabled = it
            }
            SwitchRow("Music play/pause", "Works until another app plays music", mediaTrig) {
                mediaTrig = it; s.mediaTriggerEnabled = it
                RecorderService.send(ctx, RecorderService.ACTION_ARM, origin = "settings")
            }
            SwitchRow("Stop when the watch ends its call audio",
                "The watch's second voice-button press usually closes the Bluetooth call audio", scoStop) {
                scoStop = it; s.stopOnWatchAudioEnd = it
            }
            SwitchRow("Keep listening in the background",
                "Shows a silent notification. Needed for watch presses while the phone is locked.", armed) {
                armed = it; s.keepArmed = it
                RecorderService.send(ctx, if (it) RecorderService.ACTION_ARM else RecorderService.ACTION_DISARM, origin = "settings")
            }

            SectionTitle("Reliability (OnePlus)")
            val battery = remember(refresh) { ignoringBatteryOptimizations(ctx) }
            val overlay = remember(refresh) { AndroidSettings.canDrawOverlays(ctx) }
            Hint(if (battery) "Battery optimisation: off for TapNote ✓" else "Battery optimisation is on, so OxygenOS may stop long recordings.")
            if (!battery) Button(onClick = { requestBatteryExemption(ctx) }) { Text("Allow running in background") }
            Hint(if (overlay) "Display over other apps: allowed ✓" else "Allowing 'Display over other apps' helps watch presses start TapNote when it was closed.")
            if (!overlay) OutlinedButton(onClick = { requestOverlay(ctx) }) { Text("Allow display over other apps") }
            Hint("Also on OnePlus: Settings › Apps › TapNote › Battery › allow background activity, and lock TapNote in Recents.")
            Row(Modifier.padding(vertical = 24.dp)) {}
        }
    }
}
