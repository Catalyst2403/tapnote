package com.tapnote.trigger

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Diagnostic log of every trigger/audio event (Spike 2). Kept in memory and in
 * files/trigger_log.txt. Never write secrets here.
 */
object EventLog {
    private const val MAX = 400
    private val fmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    private val _lines = MutableStateFlow<List<String>>(emptyList())
    val lines: StateFlow<List<String>> = _lines
    private var file: File? = null

    fun init(ctx: Context) {
        val f = File(ctx.filesDir, "trigger_log.txt")
        file = f
        if (f.exists()) _lines.value = f.readLines().takeLast(MAX)
    }

    @Synchronized
    fun add(msg: String) {
        val line = "${fmt.format(Date())} $msg"
        android.util.Log.i("TapNote", line)
        _lines.value = (_lines.value + line).takeLast(MAX)
        runCatching {
            val f = file ?: return
            f.appendText(line + "\n")
            if (f.length() > 200_000) f.writeText(_lines.value.joinToString("\n", postfix = "\n"))
        }
    }

    @Synchronized
    fun clear() {
        _lines.value = emptyList()
        runCatching { file?.writeText("") }
    }
}
