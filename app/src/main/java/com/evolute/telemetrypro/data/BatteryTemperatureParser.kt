package com.evolute.telemetrypro.data

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/** Resolves only the explicit traction-battery temperature fields used by the battery graphs. */
object BatteryTemperatureParser {
    private val acceptedNames = setOf("batterytemp", "batterytemperature", "tractionbatterytemp")

    /** Raw finite value for quality classification; does not apply the presentation range. */
    fun parseUnbounded(sensors: Map<String, String>): Double? =
        sensors.entries.firstNotNullOfOrNull { (name, raw) ->
            normalize(name).takeIf { it in acceptedNames }
                ?.let { raw.toDoubleOrNull()?.takeIf(Double::isFinite) }
        }

    /** Analytics-facing value; implausible temperatures remain unavailable. */
    fun parse(sensors: Map<String, String>): Double? =
        parseUnbounded(sensors)?.takeIf { it in -50.0..100.0 }

    /** Raw finite value for quality classification; does not apply the presentation range. */
    fun parseJsonUnbounded(rawJson: String): Double? = runCatching {
        fun find(value: Any?): Double? = when (value) {
            is JSONObject -> {
                val keys = value.keys().asSequence().toList()
                keys.firstNotNullOfOrNull { key ->
                    normalize(key).takeIf { it in acceptedNames }
                        ?.let { value.optString(key).toDoubleOrNull()?.takeIf(Double::isFinite) }
                } ?: keys.firstNotNullOfOrNull { key -> find(value.opt(key)) }
            }
            is JSONArray -> (0 until value.length()).asSequence()
                .mapNotNull { find(value.opt(it)) }.firstOrNull()
            else -> null
        }
        find(JSONObject(rawJson))
    }.getOrNull()

    fun parseJson(rawJson: String): Double? =
        parseJsonUnbounded(rawJson)?.takeIf { it in -50.0..100.0 }

    private fun normalize(value: String): String =
        value.lowercase(Locale.ROOT).filter(Char::isLetterOrDigit)
}
