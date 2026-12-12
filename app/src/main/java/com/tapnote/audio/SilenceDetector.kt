package com.tapnote.audio

import kotlin.math.sqrt

/**
 * Tells when a recording has had no speech for [stopAfterMs]. Works on 16-bit PCM in blocks:
 * a block counts as speech when its loudness clearly rises above the room's noise floor,
 * which is tracked as a slowly rising minimum so it adapts to a pocket, a table or a café.
 */
class SilenceDetector(private val sampleRate: Int, private val stopAfterMs: Long) {
    private var floor = Double.MAX_VALUE
    private var silentSamples = 0L

    /** Feeds [n] samples; returns true once the silence limit has been reached. */
    fun feed(buf: ShortArray, n: Int): Boolean {
        if (n <= 0) return false
        var sum = 0.0
        for (i in 0 until n) { val v = buf[i].toDouble(); sum += v * v }
        val rms = sqrt(sum / n)
        // Follow quieter rooms at once, louder ones slowly (about +20% per second of audio).
        floor = if (rms < floor) rms else floor * (1 + 0.2 * n / sampleRate)
        val speech = rms > MIN_SPEECH_RMS && rms > floor * SPEECH_OVER_FLOOR
        silentSamples = if (speech) 0 else silentSamples + n
        return silentSamples * 1000 / sampleRate >= stopAfterMs
    }

    private companion object {
        const val MIN_SPEECH_RMS = 150.0
        const val SPEECH_OVER_FLOOR = 3.0
    }
}
