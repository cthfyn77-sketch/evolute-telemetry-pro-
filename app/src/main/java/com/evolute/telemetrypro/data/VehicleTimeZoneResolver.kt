package com.evolute.telemetrypro.data

import net.iakovlev.timeshape.TimeZoneEngine
import java.time.ZoneId

/**
 * Resolves the vehicle's IANA time zone from GPS coordinates in EVACONNECT
 * telemetry. Uses the bundled offline boundary database; it never reads the
 * phone's location or device time zone.
 */
object VehicleTimeZoneResolver {
    private val engine: TimeZoneEngine by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        TimeZoneEngine.initialize()
    }

    fun zoneForCoordinates(latitude: Double, longitude: Double): ZoneId? {
        if (!latitude.isFinite() || latitude !in -90.0..90.0 ||
            !longitude.isFinite() || longitude !in -180.0..180.0) return null
        return runCatching { engine.query(latitude, longitude).orElse(null) }.getOrNull()
    }
}
