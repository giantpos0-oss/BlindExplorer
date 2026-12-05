package com.willwalsh.treker.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import kotlinx.coroutines.delay

private val NUMBERS = Regex("[0-9.,]+")

/**
 * Text that changes on screen only when it means something new, so screen readers aren't slowed down.
 *
 * Every time text on screen changes, TalkBack and SandFly have to look at the screen again, which delays
 * what they say as you swipe or drag. Distances change with every GPS fix, about once a second, so
 * text that differs only in its numbers is updated at most every [everyMs]. New words, like the next
 * turn, show at once. [read] is checked once a second, outside of drawing the screen.
 */
@Composable
fun calmText(everyMs: Long = 15_000, read: () -> String): State<String> = produceState(read()) {
    var shownAt = System.currentTimeMillis()
    while (true) {
        delay(1000)
        val now = read()
        if (now == value) continue
        val newWords = NUMBERS.replace(now, "#") != NUMBERS.replace(value, "#")
        if (newWords || System.currentTimeMillis() - shownAt >= everyMs) { value = now; shownAt = System.currentTimeMillis() }
    }
}
