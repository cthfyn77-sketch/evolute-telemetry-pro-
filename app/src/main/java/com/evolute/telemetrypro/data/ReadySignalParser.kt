package com.evolute.telemetrypro.data

/** Parses READY without coercing missing, malformed, or unsupported values to false. */
object ReadySignalParser {
    fun parse(value: Any?): Boolean? = value as? Boolean
}
