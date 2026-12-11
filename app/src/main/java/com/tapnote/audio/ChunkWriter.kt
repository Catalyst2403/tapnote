package com.tapnote.audio

import java.io.File
import java.io.RandomAccessFile

/**
 * Streams PCM to numbered WAV files, starting a new file every [maxChunkSamples] (5 min by
 * default). The header is rewritten once a second so a crash or kill loses at most ~1 s.
 * Callbacks run on the writing thread.
 */
class ChunkWriter(
    private val dir: File,
    val sampleRate: Int,
    private val maxChunkSamples: Long = sampleRate * 300L,
    startIndex: Int = 0,
    private val onChunkOpened: (index: Int, file: File) -> Unit = { _, _ -> },
    private val onChunkClosed: (index: Int, file: File, durationMs: Long) -> Unit = { _, _, _ -> },
) {
    private var raf: RandomAccessFile? = null
    private var file: File? = null
    private var index = startIndex - 1
    private var samplesInChunk = 0L
    private var samplesSinceFlush = 0L
    private var scratch = ByteArray(0)

    /** Index of the last chunk opened, or startIndex - 1 if none. */
    val lastIndex get() = index

    fun write(buf: ShortArray, count: Int) {
        var offset = 0
        while (offset < count) {
            if (raf == null) openNext()
            val room = maxChunkSamples - samplesInChunk
            val n = minOf(room, (count - offset).toLong()).toInt()
            writeSamples(buf, offset, n)
            offset += n
            samplesInChunk += n
            samplesSinceFlush += n
            if (samplesSinceFlush >= sampleRate) flushHeader()
            if (samplesInChunk >= maxChunkSamples) closeCurrent()
        }
    }

    fun close() = closeCurrent()

    private fun writeSamples(buf: ShortArray, offset: Int, n: Int) {
        if (scratch.size < n * 2) scratch = ByteArray(n * 2)
        for (i in 0 until n) {
            val s = buf[offset + i].toInt()
            scratch[2 * i] = (s and 0xff).toByte()
            scratch[2 * i + 1] = (s shr 8 and 0xff).toByte()
        }
        raf!!.write(scratch, 0, n * 2)
    }

    private fun openNext() {
        index++
        dir.mkdirs()
        val f = File(dir, "chunk_%03d.wav".format(index))
        val r = RandomAccessFile(f, "rw")
        r.setLength(0)
        r.write(Wav.header(sampleRate, 0))
        raf = r
        file = f
        samplesInChunk = 0
        samplesSinceFlush = 0
        onChunkOpened(index, f)
    }

    private fun flushHeader() {
        val r = raf ?: return
        val pos = r.filePointer
        r.seek(0)
        r.write(Wav.header(sampleRate, samplesInChunk * 2))
        r.seek(pos)
        samplesSinceFlush = 0
    }

    private fun closeCurrent() {
        val r = raf ?: return
        flushHeader()
        r.close()
        raf = null
        onChunkClosed(index, file!!, Wav.durationMs(samplesInChunk, sampleRate))
    }
}
