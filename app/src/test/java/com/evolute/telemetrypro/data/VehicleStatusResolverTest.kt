package com.evolute.telemetrypro.data

import org.junit.Assert.assertEquals
import org.junit.Test

class VehicleStatusResolverTest {
    @Test
    fun ignitionOffAndCentralLockOffMeansOpen() {
        assertEquals(
            VehicleStatusResolver.State.OPEN,
            VehicleStatusResolver.resolve(
                mapOf("isIgnitionOn" to "false", "isCentralLockingOn" to "false"),
                charging = false
            )
        )
    }

    @Test
    fun ignitionOffAndCentralLockOnMeansClosed() {
        assertEquals(
            VehicleStatusResolver.State.CLOSED,
            VehicleStatusResolver.resolve(
                mapOf("isIgnitionOn" to "false", "isCentralLockingOn" to "true"),
                charging = false
            )
        )
    }

    @Test
    fun ignitionOnAndParkedMeansReadyToDrive() {
        assertEquals(
            VehicleStatusResolver.State.READY_TO_DRIVE,
            VehicleStatusResolver.resolve(
                mapOf("isIgnitionOn" to "true", "isParkedOn" to "true"),
                charging = false
            )
        )
    }

    @Test
    fun ignitionOnAndNotParkedMeansInTransit() {
        assertEquals(
            VehicleStatusResolver.State.IN_TRANSIT,
            VehicleStatusResolver.resolve(
                mapOf("isIgnitionOn" to "true", "isParkedOn" to "false"),
                charging = false
            )
        )
    }

    @Test
    fun connectedCableHasPriorityRegardlessOfIgnitionAndParkedFlags() {
        assertEquals(
            VehicleStatusResolver.State.CHARGING,
            VehicleStatusResolver.resolve(
                mapOf(
                    "isIgnitionOn" to "true",
                    "isParkedOn" to "true",
                    "isChargingGunInserted" to "true"
                ),
                charging = true
            )
        )
    }

    @Test
    fun missingRequiredSensorProducesUnknownRatherThanGuessing() {
        assertEquals(
            VehicleStatusResolver.State.UNKNOWN,
            VehicleStatusResolver.resolve(mapOf("isIgnitionOn" to "false"), charging = false)
        )
    }

    @Test
    fun sensorKeyMatchingIgnoresCaseAndSeparators() {
        assertEquals(
            VehicleStatusResolver.State.CLOSED,
            VehicleStatusResolver.resolve(
                mapOf("is_central_locking_on" to "1", "IS_IGNITION_ON" to "0"),
                charging = false
            )
        )
    }
}
