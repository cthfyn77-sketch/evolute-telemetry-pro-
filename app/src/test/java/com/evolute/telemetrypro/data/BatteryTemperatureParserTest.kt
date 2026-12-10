package com.evolute.telemetrypro.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BatteryTemperatureParserTest {
    @Test fun resolvesOnlyExplicitTractionBatteryTemperatureNames() {
        assertEquals(
            31.5,
            BatteryTemperatureParser.parse(mapOf("batteryTemp" to "31.5", "outsideTemp" to "4.0"))!!,
            0.001
        )
        assertEquals(
            29.0,
            BatteryTemperatureParser.parseJson(
                """{"sensors":{"climate":{"outsideTemp":5},"battery":{"tractionBatteryTemp":"29.0"}}}"""
            )!!,
            0.001
        )
        assertEquals(
            30.0,
            BatteryTemperatureParser.parseJson("""{"battery":{"batteryTemperature":30}}""")!!,
            0.001
        )
    }

    @Test fun rejectsTemperaturesOutsideQualityBounds() {
        assertNull(BatteryTemperatureParser.parse(mapOf("batteryTemp" to "101")))
        assertNull(BatteryTemperatureParser.parse(mapOf("batteryTemp" to "-51")))
        assertNull(BatteryTemperatureParser.parseJson("""{"sensors":{"batteryTemp":200}}"""))
    }

    @Test fun missingOrMalformedBatteryTemperatureRemainsUnknown() {
        assertNull(BatteryTemperatureParser.parse(mapOf("outsideTemp" to "10")))
        assertNull(BatteryTemperatureParser.parseJson("""{"batteryTemperature":"unknown"}"""))
    }
}
