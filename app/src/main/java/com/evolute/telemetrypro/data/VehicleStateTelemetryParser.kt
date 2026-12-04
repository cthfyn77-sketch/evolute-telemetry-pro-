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
        return fromValues(
            ignition = drive?.opt("ignition"),
            parked = drive?.opt("parked")
        )
    }

    /** Pure signal conversion, kept separate so unit tests do not depend on Android JSON stubs. */
    internal fun fromValues(ignition: Any?, parked: Any?): Signals = Signals(
        ignition = ignition as? Boolean,
        parked = parked as? Boolean
    )
}
