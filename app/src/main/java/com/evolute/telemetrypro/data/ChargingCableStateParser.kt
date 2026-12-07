package com.evolute.telemetrypro.data

/**
 * Parses the EVACONNECT cable-inserted sensor without treating missing or malformed
 * values as an unplug event. Null means "unknown"; SnapshotDb retains the last
 * confirmed state in that case.
 */
object ChargingCableStateParser {
    fun parse(sensors: Map<String, String>): Boolean? {
        val expected = "ischargingguninserted"
        val values = sensors.entries
            .filter { it.key.lowercase(java.util.Locale.ROOT).filter(Char::isLetterOrDigit) == expected }
            .mapNotNull { (_, raw) ->
                when (raw.trim().lowercase(java.util.Locale.ROOT)) {
                    "true", "1", "yes", "да" -> true
                    "false", "0", "no", "нет" -> false
                    else -> null
                }
            }
            .distinct()
        return values.singleOrNull()
    }
}
