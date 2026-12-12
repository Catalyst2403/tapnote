package com.tapnote.trigger

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.tapnote.recorder.Notifs
import com.tapnote.settings.Settings

/**
 * A mic service can only start while TapNote is on screen, so after a restart it can't arm
 * itself: it asks the user, with one notification, to open the app once.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val s = Settings(ctx)
        if (!s.onboarded || !s.keepArmed) return
        EventLog.add("BOOT phone restarted, asking to re-arm")
        Notifs.rearm(ctx)
    }
}
