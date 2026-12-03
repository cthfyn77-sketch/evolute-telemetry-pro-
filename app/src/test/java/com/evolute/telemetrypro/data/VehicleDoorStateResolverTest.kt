package com.evolute.telemetrypro.data

import org.junit.Assert.assertEquals
import org.junit.Test

class VehicleDoorStateResolverTest {
    @Test fun centralLockTrueMeansLockedAndClosedLabel() {
        assertEquals(VehicleDoorStateResolver.State.CLOSED,
            VehicleDoorStateResolver.resolve(mapOf("centralLock" to "true")))
        assertEquals(VehicleDoorStateResolver.State.CLOSED,
            VehicleDoorStateResolver.resolve(mapOf("centralLock" to "locked")))
    }

    @Test fun centralLockFalseMeansUnlockedAndOpenLabel() {
        assertEquals(VehicleDoorStateResolver.State.OPEN,
            VehicleDoorStateResolver.resolve(mapOf("centralLock" to "false")))
        assertEquals(VehicleDoorStateResolver.State.OPEN,
            VehicleDoorStateResolver.resolve(mapOf("centralLock" to "unlocked")))
    }

    @Test fun physicalDoorSensorsDoNotAffectCentralLockLabel() {
        assertEquals(VehicleDoorStateResolver.State.UNKNOWN,
            VehicleDoorStateResolver.resolve(mapOf("driverDoorOpen" to "true")))
        assertEquals(VehicleDoorStateResolver.State.UNKNOWN,
            VehicleDoorStateResolver.resolve(mapOf("doorState" to "open")))
    }

    @Test fun unrelatedLockSensorsAreNotTreatedAsCentralLock() {
        assertEquals(VehicleDoorStateResolver.State.UNKNOWN,
            VehicleDoorStateResolver.resolve(mapOf("doorLock" to "true")))
    }

    @Test fun unknownOrConflictingCentralLockSignalsRemainUnknown() {
        assertEquals(VehicleDoorStateResolver.State.UNKNOWN,
            VehicleDoorStateResolver.resolve(mapOf("centralLock" to "unknown")))
        assertEquals(VehicleDoorStateResolver.State.UNKNOWN,
            VehicleDoorStateResolver.resolve(mapOf("centralLock" to "false", "centralLockState" to "true")))
        assertEquals(VehicleDoorStateResolver.State.UNKNOWN,
            VehicleDoorStateResolver.resolve(emptyMap()))
    }
}
