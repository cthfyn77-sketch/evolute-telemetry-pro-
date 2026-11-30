package com.evolute.telemetrypro.data

import org.junit.Assert.assertNull
import org.junit.Test

class VehicleTimeZoneResolverTest {
    @Test
    fun rejectsInvalidVehicleCoordinatesBeforeInitializingTheNativeEngine() {
        assertNull(VehicleTimeZoneResolver.zoneForCoordinates(Double.NaN, 2.0))
        assertNull(VehicleTimeZoneResolver.zoneForCoordinates(91.0, 2.0))
        assertNull(VehicleTimeZoneResolver.zoneForCoordinates(48.0, 181.0))
    }
}
