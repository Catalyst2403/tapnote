package com.tapnote

import com.tapnote.audio.Wav
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class WavTest {
    @Test fun headerFields() {
        val h = Wav.header(16000, 3200)
        val b = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(44, h.size)
        assertEquals("RIFF", String(h, 0, 4))
        assertEquals(36 + 3200, b.getInt(4))
        assertEquals("WAVE", String(h, 8, 4))
        assertEquals("fmt ", String(h, 12, 4))
        assertEquals(16, b.getInt(16))
        assertEquals(1.toShort(), b.getShort(20))   // PCM
        assertEquals(1.toShort(), b.getShort(22))   // mono
        assertEquals(16000, b.getInt(24))
        assertEquals(32000, b.getInt(28))           // byte rate
        assertEquals(2.toShort(), b.getShort(32))
        assertEquals(16.toShort(), b.getShort(34))
        assertEquals("data", String(h, 36, 4))
        assertEquals(3200, b.getInt(40))
    }

    @Test fun encodeReadRoundTrip() {
        val samples = shortArrayOf(0, 1, -1, 32767, -32768, 1234)
        val pcm = Wav.read(Wav.encode(8000, samples))
        assertEquals(8000, pcm.sampleRate)
        assertArrayEquals(samples, pcm.samples)
    }

    @Test fun readToleratesStaleHeaderAfterCrash() {
        // Header says 0 data bytes, but 4 samples follow (what a kill mid-recording leaves).
        val bytes = Wav.header(16000, 0) + byteArrayOf(1, 0, 2, 0, 3, 0, 4, 0)
        assertArrayEquals(shortArrayOf(1, 2, 3, 4), Wav.read(bytes).samples)
    }

    @Test fun fixHeaderRepairsSizesAndOddLength() {
        val f = File.createTempFile("fix", ".wav")
        f.writeBytes(Wav.header(8000, 0) + ByteArray(101)) // odd: a torn final sample
        Wav.fixHeader(f, 8000)
        val b = ByteBuffer.wrap(f.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(144L, f.length())
        assertEquals(100, b.getInt(40))
        assertEquals(136, b.getInt(4))
        f.delete()
    }
}
