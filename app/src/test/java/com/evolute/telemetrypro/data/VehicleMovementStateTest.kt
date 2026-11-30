package com.evolute.telemetrypro.data

import org.junit.Assert.assertEquals
import org.junit.Test

class VehicleMovementStateTest {
    private fun sample(
        time: Long,
        odometer: Double,
        ready: Boolean? = true,
        online: Boolean = true,
        charging: Boolean = false
    ) = VehicleMovementState.Sample(time, online, ready, odometer, charging)

    @Test fun readyAloneMeansReadyToDriveNotInTransit() {
        assertEquals(VehicleMovementState.State.READY_TO_DRIVE,
            VehicleMovementState.analyze(listOf(sample(1_000, 100.0))))
    }

    @Test fun movementRequiresOdometerIncreaseAcrossReadySamples() {
        assertEquals(VehicleMovementState.State.IN_TRANSIT,
            VehicleMovementState.analyze(listOf(
                sample(1_000, 100.0),
                sample(31_000, 100.1)
            )))
    }

    @Test fun movementIsHeldBrieflyAfterLastConfirmedIncrease() {
        assertEquals(VehicleMovementState.State.IN_TRANSIT,
            VehicleMovementState.analyze(listOf(
                sample(1_000, 100.0),
                sample(31_000, 100.1),
                sample(61_000, 100.1),
                sample(91_000, 100.1)
            )))
    }

    @Test fun afterMovementHoldExpiresVehicleIsReadyToDrive() {
        assertEquals(VehicleMovementState.State.READY_TO_DRIVE,
            VehicleMovementState.analyze(listOf(
                sample(1_000, 100.0),
                sample(31_000, 100.1),
                sample(61_000, 100.1),
                sample(91_000, 100.1),
                sample(151_001, 100.1)
            )))
    }

    @Test fun readyOffMeansParked() {
        assertEquals(VehicleMovementState.State.PARKED,
            VehicleMovementState.analyze(listOf(sample(1_000, 100.0, ready = false))))
    }

    @Test fun unknownReadyMeansUnknown() {
        assertEquals(VehicleMovementState.State.UNKNOWN,
            VehicleMovementState.analyze(listOf(sample(1_000, 100.0, ready = null))))
    }

    @Test fun chargingIntervalsDoNotConfirmMovement() {
        assertEquals(VehicleMovementState.State.READY_TO_DRIVE,
            VehicleMovementState.analyze(listOf(
                sample(1_000, 100.0),
                sample(31_000, 100.1, charging = true)
            )))
    }

    @Test fun implausibleJumpsDoNotConfirmMovement() {
        assertEquals(VehicleMovementState.State.READY_TO_DRIVE,
            VehicleMovementState.analyze(listOf(
                sample(1_000, 100.0),
                sample(31_000, 110.0)
            )))
    }

    @Test fun largeSamplingGapsDoNotConfirmMovement() {
        assertEquals(VehicleMovementState.State.READY_TO_DRIVE,
            VehicleMovementState.analyze(listOf(
                sample(1_000, 100.0),
                sample(121_001, 100.1)
            )))
    }

    @Test fun offlineSamplesBreakMovementConfirmation() {
        assertEquals(VehicleMovementState.State.READY_TO_DRIVE,
            VehicleMovementState.analyze(listOf(
                sample(1_000, 100.0),
                sample(31_000, 100.1, online = false),
                sample(61_000, 100.1)
            )))
    }
}
