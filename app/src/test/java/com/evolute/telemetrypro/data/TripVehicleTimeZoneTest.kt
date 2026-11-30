package com.evolute.telemetrypro.data

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.ZoneId

class TripVehicleTimeZoneTest {
    @Test
    fun assignsEachTripToItsVehicleGpsTimezone() {
        val paris = ZoneId.of("Europe/Paris")
        val moscow = ZoneId.of("Europe/Moscow")
        val report = TripHistoryAnalyzer.analyze(
            listOf(
                TripHistorySample(1_000, 10.0, 90.0, true, latitude = 48.8566, longitude = 2.3522),
                TripHistorySample(31_000, 10.2, 89.0, true, latitude = 48.8566, longitude = 2.3522),
                // A long gap deliberately separates the two trips.
                TripHistorySample(300_000, 20.0, 85.0, true, latitude = 55.7558, longitude = 37.6173),
                TripHistorySample(330_000, 20.3, 84.0, true, latitude = 55.7558, longitude = 37.6173)
            ),
            zoneId = ZoneId.of("UTC"),
            zoneForCoordinates = { latitude, _ -> if (latitude > 50.0) moscow else paris }
        )

        assertEquals(2, report.trips.size)
        assertEquals("Europe/Moscow", report.trips[0].timeZoneId)
        assertEquals("Europe/Paris", report.trips[1].timeZoneId)
        assertEquals("Europe/Moscow", report.dailySummaries[0].timeZoneId)
        assertEquals("Europe/Paris", report.dailySummaries[1].timeZoneId)
    }
}
