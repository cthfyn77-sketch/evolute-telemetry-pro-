package com.evolute.telemetrypro.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VehicleStateTelemetryParserTest {
    @Test fun explicitBooleanDriveSignalsArePreserved() {
        assertEquals(
            VehicleStateTelemetryParser.Signals(true, false),
            VehicleStateTelemetryParser.fromValues(true, false)
        )
        assertEquals(
            VehicleStateTelemetryParser.Signals(false, true),
            VehicleStateTelemetryParser.fromValues(false, true)
        )
    }

    @Test fun missingAndMalformedSignalsRemainUnknown() {
        val missing = VehicleStateTelemetryParser.fromValues(null, null)
        assertNull(missing.ignition)
        assertNull(missing.parked)

        val malformed = VehicleStateTelemetryParser.fromValues("true", 1)
        assertNull(malformed.ignition)
        assertNull(malformed.parked)
    }
}
