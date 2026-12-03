package com.evolute.telemetrypro.data

import java.util.Locale

/** Resolves door state only from explicit door-open/closed or central-lock telemetry fields. */
object VehicleDoorStateResolver {
    enum class State { OPEN, CLOSED, UNKNOWN }

    fun resolve(sensors: Map<String, String>): State {
        val states = sensors.mapNotNull { (key, rawValue) -> parse(key, rawValue) }
        return when {
            states.any { it == State.OPEN } -> State.OPEN
            states.isNotEmpty() && states.all { it == State.CLOSED } -> State.CLOSED
            else -> State.UNKNOWN
        }
    }

    private fun parse(key: String, rawValue: String): State? {
        val name = key.lowercase(Locale.ROOT).filter(Char::isLetterOrDigit)
        val value = rawValue.trim().lowercase(Locale.ROOT)
        val isDoor = name.contains("door") || name.contains("двер")
        val isLock = name.contains("lock") || name.contains("замок")
        if (!isDoor && !isLock) return null

        when (value) {
            "open", "opened", "открыт", "открыта", "открыто", "unlocked", "разблокирован" -> return State.OPEN
            "closed", "close", "закрыт", "закрыта", "закрыто", "locked", "заблокирован" -> return State.CLOSED
        }

        val booleanValue = when (value) {
            "true", "1", "yes", "да" -> true
            "false", "0", "no", "нет" -> false
            else -> null
        } ?: return null

        return when {
            isDoor && (name.contains("open") || name.contains("открыт")) ->
                if (booleanValue) State.OPEN else State.CLOSED
            isLock -> if (booleanValue) State.CLOSED else State.OPEN
            else -> null
        }
    }
}
