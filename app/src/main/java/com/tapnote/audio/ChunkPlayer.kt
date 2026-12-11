package com.tapnote.audio

import android.media.MediaPlayer
import java.io.File

/** Plays a recording's chunk files back to back. */
object ChunkPlayer {
    private var player: MediaPlayer? = null

    fun playAll(files: List<File>, onDone: () -> Unit) {
        stop()
        val queue = files.filter { it.exists() }.toMutableList()
        fun next() {
            val f = queue.removeFirstOrNull() ?: run { stop(); onDone(); return }
            player?.release()
            player = MediaPlayer().apply {
                setDataSource(f.absolutePath)
                setOnCompletionListener { next() }
                setOnErrorListener { _, _, _ -> next(); true }
                prepare()
                start()
            }
        }
        next()
    }

    fun stop() {
        player?.release()
        player = null
    }
}
