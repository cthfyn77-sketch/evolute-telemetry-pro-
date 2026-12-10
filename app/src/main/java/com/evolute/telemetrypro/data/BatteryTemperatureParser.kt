package com.evolute.telemetrypro.data

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/** Resolves only the explicit traction-battery temperature fields used by the battery graphs. */
object BatteryTemperatureParser {
    private val acceptedNames = setOf("batterytemp", "batterytemperature", "tractionbatterytemp")

    fun parse(sensors: Map<String, String>): Double? =
        sensors.entries.firstNotNullOfOrNull { (name, raw) ->
            normalize(name).takeIf { it in acceptedNames }
                ?.let { raw.toDoubleOrNull()?.takeIf { value -> value.isFinite() && value in -50.0..100.0 } }
        }

    fun parseJson(rawJson: String): Double? = runCatching {
        fun find(value: Any?): Double? = when (value) {
            is JSONObject -> {
                val keys = value.keys().asSequence().toList()
                keys.firstNotNullOfOrNull { key ->
                    normalize(key).takeIf { it in acceptedNames }
                        ?.let { value.optString(key).toDoubleOrNull()?.takeIf { number -> number.isFinite() && number in -50.0..100.0 } }
                } ?: keys.firstNotNullOfOrNull { key -> find(value.opt(key)) }
            }
            is JSONArray -> (0 until value.length()).asSequence()
                .mapNotNull { find(value.opt(it)) }.firstOrNull()
            else -> null
        }
        find(JSONObject(rawJson))
    }.getOrNull()

    private fun normalize(value: String): String =
        value.lowercase(Locale.ROOT).filter(Char::isLetterOrDigit)
}
