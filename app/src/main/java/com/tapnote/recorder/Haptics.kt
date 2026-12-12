package com.tapnote.recorder

import android.content.Context
import android.media.AudioAttributes
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.VibratorManager

/** One long buzz on start, two short ones on stop, easy to tell apart in a pocket. Alarm usage so it still fires with the screen off. */
object Haptics {
    fun pulse(ctx: Context, times: Int) {
        val v = ctx.getSystemService(VibratorManager::class.java)?.defaultVibrator ?: return
        val timings = if (times <= 1) longArrayOf(0, 400) else longArrayOf(0, 90, 110, 90)
        val effect = VibrationEffect.createWaveform(timings, -1)
        if (Build.VERSION.SDK_INT >= 33) {
            v.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM))
        } else {
            @Suppress("DEPRECATION")
            v.vibrate(effect, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build())
        }
    }
}
