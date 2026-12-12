package com.tapnote.audio

import kotlin.math.sqrt

/**
 * Finds the speech in a recorded chunk before it is sent for transcription.
 *
 * Whisper makes up text (often in another language) when it is fed long silence, so long
 * silent stretches are shortened to a second, while short pauses stay untouched. Nothing
 * quiet is cut out mid-sentence: only runs of [COLLAPSE_MS] or more without speech shrink.
 * A chunk with less than [MIN_SPEECH_MS] of speech is not worth sending at all.
 */
object SpeechGate {
    const val BLOCK_MS = 100
    const val COLLAPSE_MS = 3000
    const val PAD_MS = 500
    const val MIN_SPEECH_MS = 500L
    private const val MIN_SPEECH_RMS = 120.0
    private const val SPEECH_OVER_FLOOR = 2.5

    class Result(val pcm: Wav.Pcm, val speechMs: Long, val removedMs: Long) {
        val hasSpeech get() = speechMs >= MIN_SPEECH_MS
    }

    fun process(pcm: Wav.Pcm): Result {
        val block = (pcm.sampleRate * BLOCK_MS / 1000).coerceAtLeast(1)
        val n = pcm.samples.size / block
        if (n == 0) return Result(pcm, 0, 0)
        val rms = DoubleArray(n) { b ->
            var sum = 0.0
            val end = if (b == n - 1) pcm.samples.size else (b + 1) * block
            for (i in b * block until end) { val v = pcm.samples[i].toDouble(); sum += v * v }
            sqrt(sum / (end - b * block))
        }
        // Room noise level: the quieter end of the chunk (10th percentile of block loudness).
        val floor = rms.sortedArray()[n / 10]
        val threshold = maxOf(MIN_SPEECH_RMS, floor * SPEECH_OVER_FLOOR)
        val speech = BooleanArray(n) { rms[it] > threshold }
        val speechMs = speech.count { it }.toLong() * BLOCK_MS

        // Keep every block except the middle of long silent runs.
        val keep = BooleanArray(n) { true }
        val collapse = COLLAPSE_MS / BLOCK_MS
        val pad = PAD_MS / BLOCK_MS
        var i = 0
        while (i < n) {
            if (speech[i]) { i++; continue }
            var j = i
            while (j < n && !speech[j]) j++
            if (j - i >= collapse) for (k in i + pad until j - pad) keep[k] = false
            i = j
        }
        val kept = keep.count { it }
        if (kept == n) return Result(pcm, speechMs, 0)
        val out = ShortArray(pcm.samples.size - (n - kept) * block)
        var pos = 0
        for (b in 0 until n) {
            if (!keep[b]) continue
            val start = b * block
            val end = if (b == n - 1) pcm.samples.size else start + block
            System.arraycopy(pcm.samples, start, out, pos, end - start)
            pos += end - start
        }
        return Result(Wav.Pcm(pcm.sampleRate, out.copyOf(pos)), speechMs, (n - kept).toLong() * BLOCK_MS)
    }
}
