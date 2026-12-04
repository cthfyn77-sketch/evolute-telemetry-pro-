package com.evolute.telemetrypro.data

import java.util.Locale

/** Resolves Open/Closed only from body.locked; physical door sensors are ignored. */
object VehicleDoorStateResolver {
    enum class State { OPEN, CLOSED, UNKNOWN }

    fun resolve(sensors: Map<String, String>): State {
        val lockSignals = sensors.entries.filter { (key, _) ->
            key.lowercase(Locale.ROOT).filter(Char::isLetterOrDigit) == "bodylocked"
        }
        if (lockSignals.isEmpty()) return State.UNKNOWN

        val parsed = lockSignals.map { parse(it.value) ?: return State.UNKNOWN }.distinct()
        return parsed.singleOrNull() ?: State.UNKNOWN
    }

    private fun parse(rawValue: String): State? = when (rawValue.trim().lowercase(Locale.ROOT)) {
        "true", "1" -> State.CLOSED
        "false", "0" -> State.OPEN
        else -> null
    }
}
