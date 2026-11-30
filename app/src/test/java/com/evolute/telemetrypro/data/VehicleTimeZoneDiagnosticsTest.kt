package com.evolute.telemetrypro.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
class VehicleTimeZoneDiagnosticsTest {
    @Test
    fun resolvesTimezoneFromNestedVehicleGpsAndKeepsCoordinatesPrivate() {
        val context = RuntimeEnvironment.getApplication()
        SnapshotDb.resetForTests()
        context.deleteDatabase("evolute_telemetry_pro.sqlite")
        val db = SnapshotDb.get(context)
        try {
            db.insert(
                TelemetrySnapshot(
                    soc = 82.0,
                    odometer = 1234.0,
                    stockRange = 328.0,
                    online = true,
                    ready = true,
                    updatedAt = "1796032800000",
                    sensors = emptyMap(),
                    rawSensorsJson = """{"sensors":{"lat":48.8566,"lon":2.3522}}"""
                )
            )

            val report = db.timezoneDiagnostics { _, _ -> ZoneId.of("Europe/Paris") }
            assertTrue(report.contains("carStateUpdatedAt: 1796032800000"))
            assertTrue(report.contains("Время обновления автомобиля (UTC)"))
            assertTrue(report.contains("Europe/Paris"))
            assertFalse(report.contains("48.8566"))
            assertFalse(report.contains("2.3522"))
        } finally {
            SnapshotDb.resetForTests()
            context.deleteDatabase("evolute_telemetry_pro.sqlite")
        }
    }
}
