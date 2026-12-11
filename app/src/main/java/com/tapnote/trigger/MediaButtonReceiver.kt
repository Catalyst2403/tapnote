package com.tapnote.trigger

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.view.KeyEvent
import com.tapnote.data.TriggerSource
import com.tapnote.recorder.RecorderService

/** Gets play/pause when TapNote's process isn't running (the session's last-resort receiver). */
class MediaButtonReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val ev = if (Build.VERSION.SDK_INT >= 33)
            intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)
        else @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT)
        EventLog.add("MEDIA receiver ${ev?.let { KeyEvent.keyCodeToString(it.keyCode) }} action=${ev?.action}")
        if (ev == null || ev.action != KeyEvent.ACTION_DOWN) return
        if (!RecorderService.send(context, RecorderService.ACTION_TOGGLE, TriggerSource.WATCH_MEDIA, "watch play/pause (receiver)")) {
            runCatching {
                context.startActivity(
                    Intent(context, LaunchTriggerActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        .putExtra(RecorderService.EXTRA_TRIGGER, TriggerSource.WATCH_MEDIA.name)
                        .putExtra(RecorderService.EXTRA_ORIGIN, "watch play/pause (receiver via activity)")
                )
            }.onFailure { EventLog.add("MEDIA receiver could not launch activity: ${it.javaClass.simpleName}") }
        }
    }
}
