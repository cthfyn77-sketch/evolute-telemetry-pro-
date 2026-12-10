package com.evolute.telemetrypro.data

import org.json.JSONObject

/**
 * Reads the exact EVACONNECT outdoor-air sensor field: sensors.outsideTemp.
 * The root-level fallback supports snapshots that already contain only the sensors object.
 */
internal object OutsideTemperatureParser {
    /** Raw finite value for quality classification; does not apply the presentation range. */
    fun parseUnbounded(rawJson: String): Double? = runCatching {
        val root = JSONObject(rawJson)
        val sensors = root.optJSONObject("sensors") ?: root
        val value = sensors.opt("outsideTemp")
        val text = when (value) {
            null, JSONObject.NULL -> null
            else -> value.toString().trim()
        } ?: return@runCatching null
        text.replace("°", "")
            .replace(Regex("(?i)\\s*c$"), "")
            .trim()
            .toDoubleOrNull()
            ?.takeIf { it.isFinite() }
    }.getOrNull()

    fun parse(rawJson: String): Double? =
        parseUnbounded(rawJson)?.takeIf { it in -80.0..80.0 }
}
