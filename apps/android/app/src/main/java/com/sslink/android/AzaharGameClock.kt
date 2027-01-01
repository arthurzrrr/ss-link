package com.sslink.android

import java.time.Duration
import java.time.LocalDateTime

/**
 * Azahar's console clock uses milliseconds since 2000-01-01 in local wall-clock time.
 * The value is refreshed immediately before each emulated frame, so emulation speed
 * and save-state restores do not make the in-game clock drift.
 */
object AzaharGameClock {
    private val epoch = LocalDateTime.of(2000, 1, 1, 0, 0)

    fun millisecondsSince2000(): Long =
        Duration.between(epoch, LocalDateTime.now()).toMillis().coerceAtLeast(0L)
}
