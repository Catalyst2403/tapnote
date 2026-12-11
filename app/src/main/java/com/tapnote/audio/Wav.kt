package com.tapnote.audio

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Mono 16-bit PCM WAV helpers. Pure JVM, unit-tested. */
object Wav {
    const val HEADER_BYTES = 44

    class Pcm(val sampleRate: Int, val samples: ShortArray)

    fun header(sampleRate: Int, dataBytes: Long): ByteArray {
        val b = ByteBuffer.allocate(HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray(Charsets.US_ASCII))
        b.putInt((36 + dataBytes).toInt())
        b.put("WAVE".toByteArray(Charsets.US_ASCII))
        b.put("fmt ".toByteArray(Charsets.US_ASCII))
        b.putInt(16)            // fmt chunk size
        b.putShort(1)           // PCM
        b.putShort(1)           // mono
        b.putInt(sampleRate)
        b.putInt(sampleRate * 2) // byte rate
        b.putShort(2)           // block align
        b.putShort(16)          // bits per sample
        b.put("data".toByteArray(Charsets.US_ASCII))
        b.putInt(dataBytes.toInt())
        return b.array()
    }

    /** Rewrites the header sizes from the file length; used after a crash or kill. */
    fun fixHeader(file: File, sampleRate: Int) {
        RandomAccessFile(file, "rw").use { raf ->
            if (raf.length() < HEADER_BYTES) raf.setLength(HEADER_BYTES.toLong())
            var data = raf.length() - HEADER_BYTES
            if (data % 2 != 0L) { data -= 1; raf.setLength(HEADER_BYTES + data) }
            raf.seek(0)
            raf.write(header(sampleRate, data))
        }
    }

    fun encode(sampleRate: Int, samples: ShortArray): ByteArray {
        val out = ByteBuffer.allocate(HEADER_BYTES + samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        out.put(header(sampleRate, samples.size * 2L))
        for (s in samples) out.putShort(s)
        return out.array()
    }

    fun encode(pcm: Pcm) = encode(pcm.sampleRate, pcm.samples)

    /** Reads a mono 16-bit PCM WAV, tolerating a stale data size (as left by a crash). */
    fun read(bytes: ByteArray): Pcm {
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        require(bytes.size >= 12 && String(bytes, 0, 4, Charsets.US_ASCII) == "RIFF") { "Not a WAV file" }
        var pos = 12
        var rate = 16000
        while (pos + 8 <= bytes.size) {
            val id = String(bytes, pos, 4, Charsets.US_ASCII)
            val size = b.getInt(pos + 4)
            val body = pos + 8
            if (id == "fmt ") {
                rate = b.getInt(body + 4)
            } else if (id == "data") {
                val available = bytes.size - body
                val len = if (size <= 0 || size > available) available else size
                val n = len / 2
                val samples = ShortArray(n)
                for (i in 0 until n) samples[i] = b.getShort(body + i * 2)
                return Pcm(rate, samples)
            }
            pos = body + size + (size and 1)
        }
        return Pcm(rate, ShortArray(0))
    }

    fun read(file: File): Pcm = read(file.readBytes())

    fun durationMs(samples: Long, sampleRate: Int) = samples * 1000 / sampleRate
}
