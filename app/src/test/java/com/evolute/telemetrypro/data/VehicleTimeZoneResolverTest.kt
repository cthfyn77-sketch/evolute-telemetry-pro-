package com.evolute.telemetrypro.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VehicleTimeZoneResolverTest {
    @Test
    fun resolvesVehicleCoordinatesWithoutUsingDeviceLocation() {
        assertEquals("Europe/Paris",
            VehicleTimeZoneResolver.zoneForCoordinates(48.8566, 2.3522)?.id)
        assertEquals("Europe/Moscow",
            VehicleTimeZoneResolver.zoneForCoordinates(55.7558, 37.6173)?.id)
    }

    @Test
    fun rejectsInvalidVehicleCoordinates() {
        assertNull(VehicleTimeZoneResolver.zoneForCoordinates(Double.NaN, 2.0))
        assertNull(VehicleTimeZoneResolver.zoneForCoordinates(91.0, 2.0))
        assertNull(VehicleTimeZoneResolver.zoneForCoordinates(48.0, 181.0))
    }
}
