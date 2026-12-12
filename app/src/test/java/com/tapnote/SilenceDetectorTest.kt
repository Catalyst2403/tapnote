package com.tapnote

import com.tapnote.audio.SilenceDetector
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

class SilenceDetectorTest {
    private val rate = 16000
    private val block = rate / 10

    private fun noise(level: Int, rnd: Random) = ShortArray(block) { (rnd.nextInt(-level, level + 1)).toShort() }
    private fun speech(amp: Int) = ShortArray(block) { (amp * sin(2 * PI * 220 * it / rate)).toInt().toShort() }

    @Test fun stopsAfterLimitOfRoomNoise() {
        val d = SilenceDetector(rate, 2_000)
        val rnd = Random(1)
        repeat(19) { assertFalse(d.feed(noise(200, rnd), block)) } // 1.9 s
        assertTrue(d.feed(noise(200, rnd), block))                  // 2.0 s
    }

    @Test fun speechResetsTheTimer() {
        val d = SilenceDetector(rate, 2_000)
        val rnd = Random(2)
        repeat(15) { d.feed(noise(200, rnd), block) }
        assertFalse(d.feed(speech(6000), block))
        repeat(15) { assertFalse(d.feed(noise(200, rnd), block)) }  // only 1.5 s since speech
    }

    @Test fun quietSpeechInPocketStillCounts() {
        val d = SilenceDetector(rate, 1_000)
        val rnd = Random(3)
        repeat(5) { d.feed(noise(60, rnd), block) }                 // muffled pocket floor
        repeat(30) { i -> assertFalse(d.feed(if (i % 5 == 0) speech(900) else noise(60, rnd), block)) }
    }
}
