package com.evolute.telemetrypro.data

import org.json.JSONObject

/** Reads only explicit Boolean values from the EVACONNECT drive/body objects. */
object VehicleStateTelemetryParser {
    data class Signals(
        val ignition: Boolean?,
        val parked: Boolean?,
        val locked: Boolean?
    )

    fun parse(rawJson: String?): Signals {
        if (rawJson.isNullOrBlank()) return Signals(null, null, null)
        val root = runCatching { JSONObject(rawJson) }.getOrNull()
            ?: return Signals(null, null, null)
        val sensors = root.optJSONObject("sensors")
        val drive = root.optJSONObject("drive") ?: sensors?.optJSONObject("drive")
        val body = root.optJSONObject("body") ?: sensors?.optJSONObject("body")
        return Signals(
            ignition = drive?.opt("ignition") as? Boolean,
            parked = drive?.opt("parked") as? Boolean,
            locked = body?.opt("locked") as? Boolean
        )
    }
}
