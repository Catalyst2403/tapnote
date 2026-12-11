package com.tapnote.trigger

/** Ignores presses within [windowMs] of the last accepted one (FR-5). */
class Debouncer(private val windowMs: Long = 1500, private val clock: () -> Long) {
    private var last: Long? = null

    @Synchronized
    fun accept(): Boolean {
        val now = clock()
        val prev = last
        if (prev != null && now - prev < windowMs) return false
        last = now
        return true
    }
}
