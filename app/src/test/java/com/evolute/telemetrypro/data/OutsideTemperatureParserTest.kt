package com.evolute.telemetrypro.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class OutsideTemperatureParserTest {
    @Test fun readsNestedNumericOutsideTemp() {
        assertEquals(12.5, OutsideTemperatureParser.parse("""{"sensors":{"outsideTemp":12.5}}""")!!, 0.0001)
    }

    @Test fun readsNumericStringWithCelsiusUnit() {
        assertEquals(-7.0, OutsideTemperatureParser.parse("""{"sensors":{"outsideTemp":"-7.0 °C"}}""")!!, 0.0001)
    }

    @Test fun readsSensorsObjectWhenItIsTheRoot() {
        assertEquals(3.0, OutsideTemperatureParser.parse("""{"outsideTemp":"3 C"}""")!!, 0.0001)
    }

    @Test fun rejectsOutsideTemperaturesOutsideQualityBounds() {
        assertNull(OutsideTemperatureParser.parse("""{"sensors":{"outsideTemp":81}}"""))
        assertNull(OutsideTemperatureParser.parse("""{"sensors":{"outsideTemp":-81}}"""))
    }

    @Test fun ignoresCabinTemperatureWhenOutsideTempIsMissing() {
        assertNull(OutsideTemperatureParser.parse("""{"sensors":{"cabinTemp":22.0,"climateTemp":20.0}}"""))
    }

    @Test fun ignoresInvalidAndNonFiniteValues() {
        assertNull(OutsideTemperatureParser.parse("""{"sensors":{"outsideTemp":"unknown"}}"""))
        assertNull(OutsideTemperatureParser.parse("""{"sensors":{"outsideTemp":"NaN"}}"""))
    }
}
