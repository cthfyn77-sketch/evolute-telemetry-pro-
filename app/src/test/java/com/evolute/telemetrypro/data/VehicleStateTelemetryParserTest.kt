package com.evolute.telemetrypro.data

import org.junit.Assert.assertEquals
import org.junit.Test

class VehicleStateTelemetryParserTest {
    @Test fun readsExplicitDriveAndBodyBooleans() {
        assertEquals(
            VehicleStateTelemetryParser.Signals(true, false, true),
            VehicleStateTelemetryParser.parse(
                """{"drive":{"ignition":true,"parked":false},"body":{"locked":true}}"""
            )
        )
    }

    @Test fun readsSignalsWhenNestedInSensorsObject() {
        assertEquals(
            VehicleStateTelemetryParser.Signals(false, true, false),
            VehicleStateTelemetryParser.parse(
                """{"sensors":{"drive":{"ignition":false,"parked":true},"body":{"locked":false}}}"""
            )
        )
    }

    @Test fun missingAndMalformedSignalsRemainUnknown() {
        assertEquals(
            VehicleStateTelemetryParser.Signals(null, null, null),
            VehicleStateTelemetryParser.parse("""{"drive":{"ignition":"true","parked":1},"body":{"locked":"false"}}""")
        )
        assertEquals(
            VehicleStateTelemetryParser.Signals(null, null, null),
            VehicleStateTelemetryParser.parse(null)
        )
    }
}
