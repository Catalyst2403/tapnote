package com.tapnote.audio

import android.content.Context
import android.media.MediaPlayer
import com.tapnote.data.MicSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Records a short test clip from a given source/rate and plays it back (Spike 1, FR-20). */
class MicTester(private val ctx: Context) {
    class Result(val file: File, val source: MicSource, val sampleRate: Int, val fellBack: Boolean, val peak: Int)

    suspend fun record(source: MicSource, rate: Int?, seconds: Int, label: String, phoneMic: com.tapnote.settings.PhoneMic? = null): Result? = withContext(Dispatchers.IO) {
        val router = AudioRouter(ctx)
        val opened = router.open(source, rate, allowFallback = false, phoneMic = phoneMic) ?: return@withContext null
        val file = File(ctx.cacheDir, "mictest_$label.wav")
        val total = opened.sampleRate * seconds
        val all = ShortArray(total)
        var got = 0
        var peak = 0
        try {
            while (got < total) {
                val n = opened.record.read(all, got, minOf(opened.sampleRate / 10, total - got))
                if (n <= 0) break
                for (i in got until got + n) peak = maxOf(peak, kotlin.math.abs(all[i].toInt()))
                got += n
            }
        } finally {
            router.release(opened)
        }
        file.writeBytes(Wav.encode(opened.sampleRate, all.copyOf(got)))
        Result(file, opened.source, opened.sampleRate, opened.fellBack, peak)
    }

    companion object {
        private var player: MediaPlayer? = null

        fun play(file: File, onDone: () -> Unit = {}) {
            stop()
            player = MediaPlayer().apply {
                setDataSource(file.absolutePath)
                setOnCompletionListener { onDone(); stop() }
                prepare()
                start()
            }
        }

        fun stop() {
            player?.release()
            player = null
        }
    }
}
