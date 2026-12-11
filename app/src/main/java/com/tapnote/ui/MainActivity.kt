package com.tapnote.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.tapnote.recorder.RecorderBus
import com.tapnote.recorder.RecorderService
import com.tapnote.settings.Settings

class MainActivity : ComponentActivity() {
    companion object {
        const val EXTRA_RECORDING_ID = "recording_id"
    }

    private val openRecording = mutableStateOf<Long?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        readIntent(intent)
        setContent { TapNoteTheme { AppRoot(openRecording) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        readIntent(intent)
    }

    private fun readIntent(i: Intent?) {
        val id = i?.getLongExtra(EXTRA_RECORDING_ID, -1) ?: -1
        if (id > 0) openRecording.value = id
    }

    override fun onResume() {
        super.onResume()
        // Arm while visible: Android only lets a mic service start from the foreground.
        val s = Settings(this)
        if (s.onboarded && s.keepArmed && hasMic(this) && !RecorderBus.serviceRunning) {
            RecorderService.send(this, RecorderService.ACTION_ARM, origin = "app opened")
        }
    }
}

fun hasMic(ctx: Context) =
    ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

@androidx.compose.runtime.Composable
private fun AppRoot(openRecording: MutableState<Long?>) {
    val ctx = LocalContext.current
    val settings = remember { Settings(ctx) }
    var route by rememberSaveable { mutableStateOf(if (settings.onboarded && hasMic(ctx)) "home" else "onboarding") }

    LaunchedEffect(openRecording.value) {
        openRecording.value?.let {
            if (route != "onboarding") route = "detail/$it"
            openRecording.value = null
        }
    }
    BackHandler(enabled = route != "home" && route != "onboarding") { route = "home" }

    when {
        route == "onboarding" -> OnboardingScreen(onDone = {
            settings.onboarded = true
            RecorderService.send(ctx, RecorderService.ACTION_ARM, origin = "onboarding")
            route = "home"
        })
        route == "settings" -> SettingsScreen(onBack = { route = "home" })
        route == "diag" -> DiagnosticsScreen(onBack = { route = "home" })
        route.startsWith("detail/") -> DetailScreen(route.removePrefix("detail/").toLong(), onBack = { route = "home" })
        else -> HomeScreen(
            onOpen = { route = "detail/$it" },
            onSettings = { route = "settings" },
            onDiagnostics = { route = "diag" },
        )
    }
}
