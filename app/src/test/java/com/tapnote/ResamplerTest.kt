package com.tapnote

import com.tapnote.audio.Resampler
import com.tapnote.audio.Wav
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class ResamplerTest {
    @Test fun upsample2xInterpolates() {
        val out = Resampler.upsample2x(shortArrayOf(0, 100, -100))
        assertArrayEquals(shortArrayOf(0, 50, 100, 0, -100, -100), out)
    }

    @Test fun eightKBecomesSixteenK() {
        val pcm = Wav.Pcm(8000, ShortArray(8000) { (it % 100).toShort() })
        val out = Resampler.toAtLeast16k(pcm)
        assertEquals(16000, out.sampleRate)
        assertEquals(16000, out.samples.size)
        assertEquals(pcm.samples[10], out.samples[20])
    }

    @Test fun sixteenKUnchanged() {
        val pcm = Wav.Pcm(16000, ShortArray(10))
        assertSame(pcm, Resampler.toAtLeast16k(pcm))
    }

    @Test fun genericRateHasRightLength() {
        assertEquals(16000, Resampler.resample(ShortArray(11025), 11025, 16000).size)
    }

    @Test fun emptyInput() {
        assertEquals(0, Resampler.upsample2x(ShortArray(0)).size)
    }
}
