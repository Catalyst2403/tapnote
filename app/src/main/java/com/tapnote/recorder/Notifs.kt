package com.tapnote.recorder

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.tapnote.R
import com.tapnote.data.TriggerSource
import com.tapnote.ui.MainActivity

object Notifs {
    const val CH_ARMED = "armed"
    const val CH_RECORDING = "recording"
    const val CH_STATUS = "status"
    const val FG_ID = 1

    fun statusId(recordingId: Long) = 1000 + recordingId.toInt()

    fun createChannels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannels(listOf(
            NotificationChannel(CH_ARMED, "Ready for watch button", NotificationManager.IMPORTANCE_MIN).apply {
                description = "Shown while TapNote listens for your watch button"
            },
            NotificationChannel(CH_RECORDING, "Recording in progress", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Ongoing notification with timer and Stop"
            },
            NotificationChannel(CH_STATUS, "Recording status (mirrored to watch)", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Recording started, Transcribing…, Transcript ready"
                enableVibration(false)
                setSound(null, null)
            },
        ))
    }

    private fun openApp(ctx: Context, recordingId: Long? = null): PendingIntent {
        val i = Intent(ctx, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        if (recordingId != null) i.putExtra(MainActivity.EXTRA_RECORDING_ID, recordingId)
        return PendingIntent.getActivity(
            ctx, (recordingId ?: 0L).toInt(), i,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    private fun serviceAction(ctx: Context, action: String, code: Int): PendingIntent =
        PendingIntent.getForegroundService(
            ctx, code, RecorderService.intent(ctx, action, TriggerSource.PHONE, "notification"),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    fun armed(ctx: Context): Notification =
        Notification.Builder(ctx, CH_ARMED)
            .setSmallIcon(R.drawable.ic_stat_tapnote)
            .setContentTitle("TapNote is ready")
            .setContentText("Press your watch button to record")
            .setOngoing(true)
            .setContentIntent(openApp(ctx))
            .addAction(Notification.Action.Builder(null, "Record", serviceAction(ctx, RecorderService.ACTION_TOGGLE, 1)).build())
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            .build()

    fun recording(ctx: Context, startedAt: Long, sourceText: String): Notification =
        Notification.Builder(ctx, CH_RECORDING)
            .setSmallIcon(R.drawable.ic_stat_tapnote)
            .setContentTitle("Recording")
            .setContentText(sourceText)
            .setUsesChronometer(true)
            .setWhen(startedAt)
            .setShowWhen(true)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_STATUS)
            .setContentIntent(openApp(ctx))
            .addAction(Notification.Action.Builder(null, "Stop", serviceAction(ctx, RecorderService.ACTION_STOP, 2)).build())
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            .build()

    /** Status notification per recording; replaced in place so the watch mirror follows along. */
    fun status(
        ctx: Context,
        recordingId: Long,
        title: String,
        text: String,
        chronometerFrom: Long? = null,
        withStop: Boolean = false,
    ) {
        val b = Notification.Builder(ctx, CH_STATUS)
            .setSmallIcon(R.drawable.ic_stat_tapnote)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(openApp(ctx, recordingId))
            .setAutoCancel(true)
        if (chronometerFrom != null) b.setUsesChronometer(true).setWhen(chronometerFrom).setShowWhen(true)
        if (withStop) b.addAction(Notification.Action.Builder(null, "Stop", serviceAction(ctx, RecorderService.ACTION_STOP, 3)).build())
        runCatching { ctx.getSystemService(NotificationManager::class.java).notify(statusId(recordingId), b.build()) }
    }

    fun cancelStatus(ctx: Context, recordingId: Long) =
        ctx.getSystemService(NotificationManager::class.java).cancel(statusId(recordingId))

    /** After a phone restart Android won't let TapNote open the mic on its own: one tap re-arms it. */
    fun rearm(ctx: Context) {
        val n = Notification.Builder(ctx, CH_STATUS)
            .setSmallIcon(R.drawable.ic_stat_tapnote)
            .setContentTitle("Tap to turn TapNote on")
            .setContentText("The phone restarted. Open TapNote once so the volume and watch buttons work again.")
            .setContentIntent(openApp(ctx))
            .setAutoCancel(true)
            .build()
        runCatching { ctx.getSystemService(NotificationManager::class.java).notify(3, n) }
    }

    fun error(ctx: Context, text: String) {
        val n = Notification.Builder(ctx, CH_STATUS)
            .setSmallIcon(R.drawable.ic_stat_tapnote)
            .setContentTitle("TapNote")
            .setContentText(text)
            .setContentIntent(openApp(ctx))
            .setAutoCancel(true)
            .build()
        runCatching { ctx.getSystemService(NotificationManager::class.java).notify(2, n) }
    }
}
