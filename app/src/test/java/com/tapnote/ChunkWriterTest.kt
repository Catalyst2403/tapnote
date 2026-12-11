package com.tapnote

import com.tapnote.audio.ChunkWriter
import com.tapnote.audio.Wav
import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.file.Files

class ChunkWriterTest {
    @Test fun splitsIntoFixedSizeChunksInOrder() {
        val dir = Files.createTempDirectory("chunks").toFile()
        val opened = mutableListOf<Int>()
        val closed = mutableListOf<Pair<Int, Long>>()
        val w = ChunkWriter(dir, sampleRate = 1000, maxChunkSamples = 2500,
            onChunkOpened = { i, _ -> opened += i },
            onChunkClosed = { i, _, d -> closed += i to d })
        var next = 0
        val buf = ShortArray(700)
        repeat(9) { // 6300 samples in odd-sized writes
            for (i in buf.indices) buf[i] = (next++).toShort()
            w.write(buf, buf.size)
        }
        w.close()

        assertEquals(listOf(0, 1, 2), opened)
        assertEquals(listOf(0 to 2500L, 1 to 2500L, 2 to 1300L), closed)
        val files = dir.listFiles()!!.sortedBy { it.name }
        assertEquals(listOf("chunk_000.wav", "chunk_001.wav", "chunk_002.wav"), files.map { it.name })
        val all = files.flatMap { Wav.read(it).samples.toList() }
        assertEquals(6300, all.size)
        all.forEachIndexed { i, s -> assertEquals(i.toShort(), s) } // continuous, nothing lost or duplicated
        assertEquals(1000, Wav.read(files[0]).sampleRate)
        dir.deleteRecursively()
    }

    @Test fun headerIsValidWhileStillRecording() {
        val dir = Files.createTempDirectory("live").toFile()
        val w = ChunkWriter(dir, sampleRate = 100)
        w.write(ShortArray(250), 250) // 2.5 s; header flushed at the 1 s marks
        val pcm = Wav.read(dir.listFiles()!!.single()) // read before close, as after a crash
        assertEquals(250, pcm.samples.size)
        w.close()
        dir.deleteRecursively()
    }

    @Test fun startIndexContinuesNumbering() {
        val dir = Files.createTempDirectory("cont").toFile()
        val w = ChunkWriter(dir, sampleRate = 100, startIndex = 3)
        w.write(ShortArray(10), 10)
        w.close()
        assertEquals(3, w.lastIndex)
        assertEquals("chunk_003.wav", dir.listFiles()!!.single().name)
        dir.deleteRecursively()
    }
}
