package com.evolute.telemetrypro.data

import java.util.Locale

/**
 * Resolves the dashboard vehicle label from the agreed EVACONNECT sensor flags.
 * Cable insertion is passed separately because it remains true while charging
 * energy transfer is temporarily paused.
 */
object VehicleStatusResolver {
    enum class State {
        CHARGING,
        OPEN,
        CLOSED,
        READY_TO_DRIVE,
        IN_TRANSIT,
        UNKNOWN
    }

    fun ignitionOn(sensors: Map<String, String>): Boolean? = readBoolean(sensors, "isIgnitionOn")

    fun parked(sensors: Map<String, String>): Boolean? = readBoolean(sensors, "isParkedOn")

    fun resolve(sensors: Map<String, String>, charging: Boolean): State {
        if (charging) return State.CHARGING

        val ignitionOn = readBoolean(sensors, "isIgnitionOn") ?: return State.UNKNOWN
        return if (!ignitionOn) {
            when (readBoolean(sensors, "isCentralLockingOn")) {
                false -> State.OPEN
                true -> State.CLOSED
                null -> State.UNKNOWN
            }
        } else {
            when (readBoolean(sensors, "isParkedOn")) {
                true -> State.READY_TO_DRIVE
                false -> State.IN_TRANSIT
                null -> State.UNKNOWN
            }
        }
    }

    private fun readBoolean(sensors: Map<String, String>, expectedName: String): Boolean? {
        val expected = normalizeKey(expectedName)
        val matching = sensors.entries.filter { normalizeKey(it.key) == expected }
        if (matching.isEmpty()) return null

        val parsed = matching.map { parseBoolean(it.value) ?: return null }.distinct()
        return parsed.singleOrNull()
    }

    private fun normalizeKey(value: String): String =
        value.lowercase(Locale.ROOT).filter(Char::isLetterOrDigit)

    private fun parseBoolean(value: String): Boolean? = when (value.trim().lowercase(Locale.ROOT)) {
        "true", "1", "yes", "да" -> true
        "false", "0", "no", "нет" -> false
        else -> null
    }
}
