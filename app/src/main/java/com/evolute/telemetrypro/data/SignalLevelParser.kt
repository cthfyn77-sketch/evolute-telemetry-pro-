package com.evolute.telemetrypro.data

/** Converts the modem's 0..31 GSM signal-level reading into five display bars. */
object SignalLevelParser {
    fun bars(rawValue: String?): Int? {
        val level = rawValue?.trim()?.toIntOrNull()?.takeIf { it in 0..31 } ?: return null
        return when (level) {
            0 -> 0
            in 1..6 -> 1
            in 7..12 -> 2
            in 13..18 -> 3
            in 19..24 -> 4
            else -> 5
        }
    }
}
