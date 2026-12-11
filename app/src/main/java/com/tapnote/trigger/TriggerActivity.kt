package com.tapnote.trigger

import android.app.Activity
import android.app.KeyguardManager
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import com.tapnote.data.TriggerSource
import com.tapnote.recorder.RecorderService

/**
 * Invisible activity. Being briefly visible (even over the lock screen) lets Android start
 * a microphone foreground service, which a background trigger alone may not.
 */
open class TriggerActivity : Activity() {
    protected open val defaultTrigger = TriggerSource.WATCH_VOICE

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        handle(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    private fun handle(i: Intent?) {
        val locked = getSystemService(KeyguardManager::class.java).isKeyguardLocked
        val trigger = i?.getStringExtra(RecorderService.EXTRA_TRIGGER)
            ?.let { runCatching { TriggerSource.valueOf(it) }.getOrNull() } ?: defaultTrigger
        val keys = i?.extras?.keySet()?.joinToString(",").orEmpty()
        EventLog.add("ACTIVITY ${i?.action} locked=$locked extras=[$keys]")
        val origin = i?.getStringExtra(RecorderService.EXTRA_ORIGIN) ?: "watch voice button (${i?.action?.substringAfterLast('.')})"
        RecorderService.send(this, RecorderService.ACTION_TOGGLE, trigger, origin)
        Handler(Looper.getMainLooper()).postDelayed({ finish() }, 900)
    }
}

/** Receives the watch's voice-assistant button (VOICE_COMMAND / VOICE_SEARCH_HANDS_FREE). */
class VoiceTriggerActivity : TriggerActivity()

/** Internal launcher used by the Quick Settings tile and media-button receiver fallbacks. */
class LaunchTriggerActivity : TriggerActivity() {
    override val defaultTrigger = TriggerSource.PHONE
}
