package com.evolute.telemetrypro.data

import org.junit.Assert.assertEquals
import org.junit.Test

class VehicleStatusResolverTest {
    @Test fun ignitionOnAndParkedMeansParked() {
        assertEquals(
            VehicleStatusResolver.State.PARKED,
            VehicleStatusResolver.resolve(
                mapOf("isIgnitionOn" to "true", "isParkedOn" to "true"),
                energyActive = false
            )
        )
    }

    @Test fun ignitionOnAndNotParkedMeansDriving() {
        assertEquals(
            VehicleStatusResolver.State.DRIVING,
            VehicleStatusResolver.resolve(
                mapOf("isIgnitionOn" to "true", "isParkedOn" to "false"),
                energyActive = false
            )
        )
    }

    @Test fun cableConnectionWithoutEnergyMeansWaiting() {
        assertEquals(
            VehicleStatusResolver.State.CHARGING_WAIT,
            VehicleStatusResolver.resolve(
                mapOf("isIgnitionOn" to "true", "isParkedOn" to "true"),
                energyActive = false,
                cableConnected = true
            )
        )
    }

    @Test fun energyTransferHasPriorityOverVehicleFlags() {
        assertEquals(
            VehicleStatusResolver.State.CHARGING,
            VehicleStatusResolver.resolve(
                mapOf("isIgnitionOn" to "true", "isParkedOn" to "false"),
                energyActive = true,
                cableConnected = true
            )
        )
    }

    @Test fun confirmedPausedEnergyHasSeparateState() {
        assertEquals(
            VehicleStatusResolver.State.CHARGING_PAUSED,
            VehicleStatusResolver.resolve(
                mapOf("isIgnitionOn" to "false", "isParkedOn" to "true"),
                energyActive = false,
                cableConnected = true,
                energyPaused = true
            )
        )
    }

    @Test fun cableDisconnectedAndIgnitionOffIsUnknown() {
        assertEquals(
            VehicleStatusResolver.State.UNKNOWN,
            VehicleStatusResolver.resolve(
                mapOf("isIgnitionOn" to "false", "isCentralLockingOn" to "true"),
                energyActive = false
            )
        )
    }

    @Test fun missingRequiredSensorProducesUnknownRatherThanGuessing() {
        assertEquals(
            VehicleStatusResolver.State.UNKNOWN,
            VehicleStatusResolver.resolve(mapOf("isIgnitionOn" to "true"), energyActive = false)
        )
    }

    @Test fun sensorKeyMatchingIgnoresCaseAndSeparators() {
        assertEquals(
            VehicleStatusResolver.State.UNKNOWN,
            VehicleStatusResolver.resolve(
                mapOf("is_central_locking_on" to "1", "IS_IGNITION_ON" to "0"),
                energyActive = false
            )
        )
    }
}
