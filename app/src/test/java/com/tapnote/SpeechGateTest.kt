package com.tapnote

import com.tapnote.audio.SpeechGate
import com.tapnote.audio.Wav
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

class SpeechGateTest {
    private val rate = 16000
    private val rnd = Random(7)
    private fun noise(sec: Double, level: Int = 40) = ShortArray((rate * sec).toInt()) { rnd.nextInt(-level, level + 1).toShort() }
    private fun speech(sec: Double, amp: Int = 5000) = ShortArray((rate * sec).toInt()) { (amp * sin(2 * PI * 200 * it / rate)).toInt().toShort() }
    private fun pcm(vararg parts: ShortArray) = Wav.Pcm(rate, parts.fold(ShortArray(0)) { a, b -> a + b })

    @Test fun silenceHasNoSpeech() {
        val r = SpeechGate.process(pcm(noise(20.0)))
        assertFalse(r.hasSpeech)
    }

    @Test fun haloGatedSilenceHasNoSpeech() {
        val r = SpeechGate.process(pcm(noise(10.0, level = 8)))
        assertFalse(r.hasSpeech)
    }

    @Test fun longSilenceIsShortenedToOneSecond() {
        val r = SpeechGate.process(pcm(speech(2.0), noise(10.0), speech(2.0)))
        assertTrue(r.hasSpeech)
        assertEquals(4000L, r.speechMs)
        assertEquals(9000L, r.removedMs)
        assertEquals(rate * 5, r.pcm.samples.size)
    }

    @Test fun shortPausesStayUntouched() {
        val r = SpeechGate.process(pcm(speech(1.0), noise(1.5), speech(1.0), noise(2.0), speech(1.0)))
        assertEquals(0L, r.removedMs)
        assertEquals(rate * 6.5, r.pcm.samples.size.toDouble(), 1.0)
    }

    @Test fun quietSpeechOverNoisyRoomCounts() {
        val r = SpeechGate.process(pcm(noise(3.0, level = 300), speech(2.0, amp = 1200), noise(3.0, level = 300)))
        assertTrue(r.hasSpeech)
        assertEquals(2000.0, r.speechMs.toDouble(), 200.0)
    }

    @Test fun trailingSilenceAfterAutoStopIsCut() {
        val r = SpeechGate.process(pcm(speech(3.0), noise(60.0)))
        assertEquals(rate * 3.5, r.pcm.samples.size.toDouble(), rate * 0.6)
    }
}
