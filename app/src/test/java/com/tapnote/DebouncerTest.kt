package com.tapnote

import com.tapnote.trigger.Debouncer
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DebouncerTest {
    @Test fun ignoresPressesWithinWindow() {
        var now = 10_000L
        val d = Debouncer(1500) { now }
        assertTrue(d.accept())
        now += 1499; assertFalse(d.accept())
        now += 1; assertTrue(d.accept())   // 1500 ms after the last *accepted* press
        now += 200; assertFalse(d.accept())
    }

    @Test fun firstPressAtTimeZeroAccepted() {
        assertTrue(Debouncer(1500) { 0L }.accept())
    }
}
