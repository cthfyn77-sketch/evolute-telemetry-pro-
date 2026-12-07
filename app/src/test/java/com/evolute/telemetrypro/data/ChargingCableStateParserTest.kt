package com.evolute.telemetrypro.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChargingCableStateParserTest {
    @Test
    fun parsesExplicitConnectedAndDisconnectedValues() {
        assertEquals(true, ChargingCableStateParser.parse(mapOf("isChargingGunInserted" to "true")))
        assertEquals(true, ChargingCableStateParser.parse(mapOf("isChargingGunInserted" to "1")))
        assertEquals(false, ChargingCableStateParser.parse(mapOf("isChargingGunInserted" to "false")))
        assertEquals(false, ChargingCableStateParser.parse(mapOf("isChargingGunInserted" to "0")))
    }

    @Test
    fun missingOrMalformedSensorRemainsUnknown() {
        assertNull(ChargingCableStateParser.parse(emptyMap()))
        assertNull(ChargingCableStateParser.parse(mapOf("isChargingGunInserted" to "null")))
        assertNull(ChargingCableStateParser.parse(mapOf("isChargingGunInserted" to "")))
    }

    @Test
    fun conflictingDuplicateSensorValuesRemainUnknown() {
        assertNull(ChargingCableStateParser.parse(mapOf(
            "isChargingGunInserted" to "true",
            "IS_CHARGING_GUN_INSERTED" to "false"
        )))
    }
}
