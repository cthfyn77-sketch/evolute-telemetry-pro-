package com.evolute.telemetrypro

import com.evolute.telemetrypro.data.SensorDiagnosticPoint
import org.junit.Assert.assertTrue
import org.junit.Test

class SensorDiagnosticsCsvTest {
    @Test
    fun exportsMetadataAndEscapesSensorValuesForExcel() {
        val csv = SensorDiagnosticsCsv.build(
            listOf(
                SensorDiagnosticPoint(
                    capturedAtMs = 1_798_000_000_000L,
                    socPercent = 82.0,
                    odometerKm = 1234.5,
                    online = true,
                    ready = false,
                    charging = false,
                    sensorKey = "custom.sensor",
                    sensorValue = "a;\"b\"\nline"
                )
            )
        )

        assertTrue(csv.startsWith("\uFEFF"))
        assertTrue(csv.contains("captured_at_utc;captured_at_ms;soc_percent;odometer_km;online;ready;charging;sensor_key;sensor_value"))
        assertTrue(csv.contains("custom.sensor"))
        assertTrue(csv.contains("\"a;\"\"b\"\"\nline\""))
        assertTrue(csv.contains(";82.0;1234.5;true;false;false;"))
    }
}
