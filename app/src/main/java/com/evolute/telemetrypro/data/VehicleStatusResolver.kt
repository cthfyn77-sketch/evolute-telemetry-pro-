package com.evolute.telemetrypro.data

import java.util.Locale

/**
 * Resolves the canonical vehicle operating state.
 * Cable connection and measured energy transfer are independent signals:
 * a connected cable without measured SOC growth is CHARGING_WAIT, not CHARGING.
 * Door/central-lock state is deliberately not mixed into the operating-state enum.
 */
object VehicleStatusResolver {
    enum class State {
        UNKNOWN,
        PARKED,
        DRIVING,
        CHARGING_WAIT,
        CHARGING,
        CHARGING_PAUSED
    }

    fun ignitionOn(sensors: Map<String, String>): Boolean? = readBoolean(sensors, "isIgnitionOn")

    fun parked(sensors: Map<String, String>): Boolean? = readBoolean(sensors, "isParkedOn")

    fun resolve(
        sensors: Map<String, String>,
        energyActive: Boolean,
        cableConnected: Boolean = false,
        energyPaused: Boolean = false
    ): State {
        // Charging state takes precedence over ignition and parking flags.
        if (energyActive) return State.CHARGING
        if (cableConnected && energyPaused) return State.CHARGING_PAUSED
        if (cableConnected) return State.CHARGING_WAIT

        val ignitionOn = readBoolean(sensors, "isIgnitionOn") ?: return State.UNKNOWN
        if (!ignitionOn) return State.UNKNOWN

        return when (readBoolean(sensors, "isParkedOn")) {
            true -> State.PARKED
            false -> State.DRIVING
            null -> State.UNKNOWN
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
