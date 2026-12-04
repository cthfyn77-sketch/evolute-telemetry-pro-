package com.evolute.telemetrypro.data

import org.junit.Assert.assertEquals
import org.junit.Test

class VehicleDoorStateResolverTest {
    @Test fun bodyLockedTrueMeansClosed() {
        assertEquals(VehicleDoorStateResolver.State.CLOSED,
            VehicleDoorStateResolver.resolve(mapOf("body.locked" to "true")))
    }

    @Test fun bodyLockedFalseMeansOpen() {
        assertEquals(VehicleDoorStateResolver.State.OPEN,
            VehicleDoorStateResolver.resolve(mapOf("body.locked" to "false")))
    }

    @Test fun physicalDoorSensorsDoNotAffectCentralLockLabel() {
        assertEquals(VehicleDoorStateResolver.State.UNKNOWN,
            VehicleDoorStateResolver.resolve(mapOf("driverDoorOpen" to "true")))
        assertEquals(VehicleDoorStateResolver.State.UNKNOWN,
            VehicleDoorStateResolver.resolve(mapOf("doorState" to "open")))
    }

    @Test fun oldCentralLockAliasesAreNotUsed() {
        assertEquals(VehicleDoorStateResolver.State.UNKNOWN,
            VehicleDoorStateResolver.resolve(mapOf("centralLock" to "true")))
    }

    @Test fun unknownOrConflictingBodyLockSignalsRemainUnknown() {
        assertEquals(VehicleDoorStateResolver.State.UNKNOWN,
            VehicleDoorStateResolver.resolve(mapOf("body.locked" to "unknown")))
        assertEquals(VehicleDoorStateResolver.State.UNKNOWN,
            VehicleDoorStateResolver.resolve(mapOf("body.locked" to "false", "bodyLocked" to "true")))
        assertEquals(VehicleDoorStateResolver.State.UNKNOWN,
            VehicleDoorStateResolver.resolve(emptyMap()))
    }
}
