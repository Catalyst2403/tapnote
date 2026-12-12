package com.tapnote.recorder

import android.content.Context
import android.media.AudioAttributes
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.VibratorManager
import com.tapnote.settings.Settings
import com.tapnote.settings.Vibration

/**
 * One longer buzz on start, two short ones on stop, easy to tell apart in a pocket.
 * Alarm usage so it still fires with the screen off. Strength follows Settings.
 */
object Haptics {
    fun pulse(ctx: Context, times: Int) {
        val strength = Settings(ctx).vibration
        if (strength == Vibration.OFF) return
        val v = ctx.getSystemService(VibratorManager::class.java)?.defaultVibrator ?: return
        val start = times <= 1
        val effect = when {
            strength == Vibration.STRONG ->
                VibrationEffect.createWaveform(if (start) longArrayOf(0, 400) else longArrayOf(0, 90, 110, 90), -1)
            v.hasAmplitudeControl() -> {
                // Light: gentler motor power and shorter buzzes.
                val timings = if (start) longArrayOf(0, 220) else longArrayOf(0, 60, 100, 60)
                val amps = if (start) intArrayOf(0, LIGHT_START_AMPLITUDE) else intArrayOf(0, LIGHT_AMPLITUDE, 0, LIGHT_AMPLITUDE)
                VibrationEffect.createWaveform(timings, amps, -1)
            }
            // No amplitude control: make it feel lighter by keeping it short.
            else -> VibrationEffect.createWaveform(if (start) longArrayOf(0, 120) else longArrayOf(0, 40, 90, 40), -1)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            v.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM))
        } else {
            @Suppress("DEPRECATION")
            v.vibrate(effect, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build())
        }
    }

    /** Motor power for Light, out of 255. The start buzz is longer, so it runs softer. */
    private const val LIGHT_AMPLITUDE = 70
    private const val LIGHT_START_AMPLITUDE = 45
}
