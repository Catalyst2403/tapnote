package com.tapnote.audio

/** Linear-interpolation resampling. The watch may only deliver 8 kHz; providers want 16 kHz. */
object Resampler {
    const val TARGET_RATE = 16000

    fun upsample2x(input: ShortArray): ShortArray {
        val n = input.size
        val out = ShortArray(n * 2)
        for (i in 0 until n) {
            val a = input[i].toInt()
            val b = if (i + 1 < n) input[i + 1].toInt() else a
            out[2 * i] = a.toShort()
            out[2 * i + 1] = ((a + b) / 2).toShort()
        }
        return out
    }

    fun resample(input: ShortArray, from: Int, to: Int): ShortArray {
        if (from == to || input.isEmpty()) return input
        if (to == from * 2) return upsample2x(input)
        val outLen = (input.size.toLong() * to / from).toInt()
        val out = ShortArray(outLen)
        val step = from.toDouble() / to
        for (i in 0 until outLen) {
            val x = i * step
            val i0 = x.toInt().coerceAtMost(input.size - 1)
            val i1 = (i0 + 1).coerceAtMost(input.size - 1)
            val f = x - i0
            out[i] = (input[i0] * (1 - f) + input[i1] * f).toInt().toShort()
        }
        return out
    }

    /** Returns audio at 16 kHz or higher; anything below is upsampled to 16 kHz. */
    fun toAtLeast16k(pcm: Wav.Pcm): Wav.Pcm =
        if (pcm.sampleRate >= TARGET_RATE) pcm
        else Wav.Pcm(TARGET_RATE, resample(pcm.samples, pcm.sampleRate, TARGET_RATE))
}
