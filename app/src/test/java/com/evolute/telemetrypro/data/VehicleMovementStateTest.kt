package com.evolute.telemetrypro.data

import org.junit.Assert.assertEquals
import org.junit.Test

class VehicleMovementStateTest {
    private fun sample(
        time: Long,
        ignitionOn: Boolean?,
        parked: Boolean?,
        online: Boolean = true
    ) = VehicleMovementState.Sample(time, online, ignitionOn, parked)

    @Test fun ignitionOnAndNotParkedMeansTripActiveWithoutOdometerMovement() {
        assertEquals(VehicleMovementState.State.IN_TRANSIT,
            VehicleMovementState.analyze(listOf(sample(1_000, true, false))))
    }

    @Test fun parkedMeansNotInTransit() {
        assertEquals(VehicleMovementState.State.PARKED,
            VehicleMovementState.analyze(listOf(sample(1_000, true, true))))
    }

    @Test fun ignitionOffMeansNotInTransit() {
        assertEquals(VehicleMovementState.State.PARKED,
            VehicleMovementState.analyze(listOf(sample(1_000, false, false))))
    }

    @Test fun missingIgnitionOrParkingStateIsUnknown() {
        assertEquals(VehicleMovementState.State.UNKNOWN,
            VehicleMovementState.analyze(listOf(sample(1_000, true, null))))
        assertEquals(VehicleMovementState.State.UNKNOWN,
            VehicleMovementState.analyze(listOf(sample(1_000, null, false))))
    }

    @Test fun offlineLatestSnapshotIsUnknown() {
        assertEquals(VehicleMovementState.State.UNKNOWN,
            VehicleMovementState.analyze(listOf(sample(1_000, true, false, online = false))))
    }
}