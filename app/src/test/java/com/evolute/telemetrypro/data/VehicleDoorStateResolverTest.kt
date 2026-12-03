package com.evolute.telemetrypro.data

import org.junit.Assert.assertEquals
import org.junit.Test

class VehicleDoorStateResolverTest {
    @Test fun explicitDoorStateIsRecognized() {
        assertEquals(VehicleDoorStateResolver.State.OPEN, VehicleDoorStateResolver.resolve(mapOf("doorState" to "open")))
        assertEquals(VehicleDoorStateResolver.State.CLOSED, VehicleDoorStateResolver.resolve(mapOf("doorState" to "closed")))
    }

    @Test fun explicitDoorOpenBooleanIsRecognized() {
        assertEquals(VehicleDoorStateResolver.State.OPEN, VehicleDoorStateResolver.resolve(mapOf("driverDoorOpen" to "true")))
        assertEquals(VehicleDoorStateResolver.State.CLOSED, VehicleDoorStateResolver.resolve(mapOf("driverDoorOpen" to "false")))
    }

    @Test fun centralLockBooleanUsesLockedAsClosed() {
        assertEquals(VehicleDoorStateResolver.State.CLOSED, VehicleDoorStateResolver.resolve(mapOf("centralLock" to "true")))
        assertEquals(VehicleDoorStateResolver.State.OPEN, VehicleDoorStateResolver.resolve(mapOf("centralLock" to "false")))
    }

    @Test fun anyOpenDoorMakesWholeVehicleOpen() {
        assertEquals(VehicleDoorStateResolver.State.OPEN, VehicleDoorStateResolver.resolve(mapOf(
            "frontLeftDoorState" to "closed", "frontRightDoorState" to "open"
        )))
    }

    @Test fun ambiguousOrMissingSignalsRemainUnknown() {
        assertEquals(VehicleDoorStateResolver.State.UNKNOWN, VehicleDoorStateResolver.resolve(mapOf("doorSensor" to "1")))
        assertEquals(VehicleDoorStateResolver.State.UNKNOWN, VehicleDoorStateResolver.resolve(emptyMap()))
    }
}
