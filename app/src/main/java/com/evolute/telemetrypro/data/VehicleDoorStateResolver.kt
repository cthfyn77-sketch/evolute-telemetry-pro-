package com.evolute.telemetrypro.data

import java.util.Locale

/** Resolves the vehicle's central-lock state only; physical door sensors are not used. */
object VehicleDoorStateResolver {
    enum class State { OPEN, CLOSED, UNKNOWN }

    fun resolve(sensors: Map<String, String>): State {
        val lockSignals = sensors.entries.filter { (key, _) ->
            key.lowercase(Locale.ROOT).filter(Char::isLetterOrDigit) in
                setOf("centrallock", "centrallockstate")
        }
        if (lockSignals.isEmpty()) return State.UNKNOWN

        val parsed = lockSignals.map { parse(it.value) ?: return State.UNKNOWN }.distinct()
        return parsed.singleOrNull() ?: State.UNKNOWN
    }

    private fun parse(rawValue: String): State? {
        return when (rawValue.trim().lowercase(Locale.ROOT)) {
            "true", "1", "yes", "да", "locked", "заблокирован", "заблокирована", "заблокировано" ->
                State.CLOSED
            "false", "0", "no", "нет", "unlocked", "разблокирован", "разблокирована", "разблокировано" ->
                State.OPEN
            else -> null
        }
    }
}
