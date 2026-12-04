package com.evolute.telemetrypro.data

import org.junit.Assert.assertEquals
import org.junit.Test

class VehicleMovementStateTest {
    private fun sample(
        time: Long,
        ignition: Boolean?,
        parked: Boolean?,
        online: Boolean = true
    ) = VehicleMovementState.Sample(time, online, ignition, parked)

    @Test fun ignitionOnAndParkedFalseMeansInTransitWithoutOdometerDelta() {
        assertEquals(VehicleMovementState.State.IN_TRANSIT,
            VehicleMovementState.analyze(listOf(sample(1_000, true, false))))
    }

    @Test fun ignitionOnAndParkedTrueMeansReadyToDrive() {
        assertEquals(VehicleMovementState.State.READY_TO_DRIVE,
            VehicleMovementState.analyze(listOf(sample(1_000, true, true))))
    }

    @Test fun ignitionOffMeansUseCentralLockState() {
        assertEquals(VehicleMovementState.State.IGNITION_OFF,
            VehicleMovementState.analyze(listOf(sample(1_000, false, false))))
        assertEquals(VehicleMovementState.State.IGNITION_OFF,
            VehicleMovementState.analyze(listOf(sample(1_000, false, null))))
    }

    @Test fun missingIgnitionRemainsUnknown() {
        assertEquals(VehicleMovementState.State.UNKNOWN,
            VehicleMovementState.analyze(listOf(sample(1_000, null, true))))
    }

    @Test fun missingParkedWithIgnitionOnRemainsUnknown() {
        assertEquals(VehicleMovementState.State.UNKNOWN,
            VehicleMovementState.analyze(listOf(sample(1_000, true, null))))
    }

    @Test fun latestOnlineSampleWinsAndOfflineSamplesDoNotReplaceIt() {
        assertEquals(VehicleMovementState.State.READY_TO_DRIVE,
            VehicleMovementState.analyze(listOf(
                sample(1_000, true, true),
                sample(31_000, true, false, online = false)
            )))
    }

    @Test fun noOnlineSamplesMeansUnknown() {
        assertEquals(VehicleMovementState.State.UNKNOWN,
            VehicleMovementState.analyze(listOf(sample(1_000, true, false, online = false))))
    }
}
