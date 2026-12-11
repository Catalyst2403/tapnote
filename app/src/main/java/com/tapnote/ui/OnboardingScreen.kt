package com.tapnote.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

/** One plain-language screen that asks for everything at first launch. */
@Composable
fun OnboardingScreen(onDone: () -> Unit) {
    val ctx = LocalContext.current
    var step by remember { mutableStateOf(0) }
    var denied by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) step = 1
        else denied = true
    }

    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.safeDrawingPadding().padding(24.dp).verticalScroll(rememberScrollState())) {
            Text("TapNote", style = MaterialTheme.typography.headlineLarge)
            Spacer(Modifier.size(16.dp))
            if (step == 0) {
                Text("Tap your watch to record, tap again to stop, and get a transcript.", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.size(16.dp))
                Text("TapNote needs:")
                Text("• Microphone: to record, from your watch or this phone.")
                Text("• Nearby devices: to use your watch's microphone over Bluetooth.")
                Text("• Notifications: to show the timer and Stop button, and to confirm on your watch.")
                Spacer(Modifier.size(12.dp))
                Hint("Audio stays on this phone. It's only sent to the transcription service you choose in Settings. Ask people before recording them.")
                Spacer(Modifier.size(24.dp))
                Button(onClick = {
                    launcher.launch(arrayOf(
                        Manifest.permission.RECORD_AUDIO,
                        Manifest.permission.BLUETOOTH_CONNECT,
                        Manifest.permission.POST_NOTIFICATIONS,
                    ))
                }, modifier = Modifier.fillMaxWidth()) { Text("Allow") }
                if (denied) Text("TapNote can't record without the microphone permission.", color = MaterialTheme.colorScheme.error)
            } else {
                Text("Keep TapNote running", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.size(8.dp))
                Text("OnePlus phones stop background apps aggressively. Let TapNote ignore battery optimisation so long recordings and watch presses keep working.")
                Spacer(Modifier.size(24.dp))
                Button(onClick = { requestBatteryExemption(ctx) }, modifier = Modifier.fillMaxWidth()) { Text("Allow background use") }
                TextButton(onClick = onDone, modifier = Modifier.fillMaxWidth()) { Text("Continue") }
            }
        }
    }
}
