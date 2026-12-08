package com.evolute.telemetrypro.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ServerTripsPageTest {
    @Test
    fun parsesSafeServerTripFieldsAndUsesSegmentTimesAsFallback() {
        val json = JSONObject(
            """
            {
              "ok": true,
              "total": 2,
              "offset": 0,
              "limit": 20,
              "rows": [
                {
                  "travel_id": 41,
                  "start_date": 1796392475000,
                  "end_date": 1796393675000,
                  "segment_start_time": 1796392475,
                  "segment_end_time": 1796393675,
                  "battery": {"first": 82, "last": 79},
                  "odometer": {"first": 1488, "last": 1491},
                  "server_distance_raw": 3,
                  "server_battery_consumption_raw": -3
                },
                {
                  "travel_id": 42,
                  "segment_start_time": 1796400000,
                  "segment_end_time": 1796400600,
                  "battery": {"first": 79, "last": 78},
                  "odometer": {"first": 1491, "last": 1492}
                }
              ]
            }
            """.trimIndent()
        )

        val page = ServerTripsPage.fromJson(json)

        assertEquals(2, page.total)
        assertEquals(20, page.limit)
        assertEquals(2, page.rows.size)
        assertEquals(41L, page.rows[0].travelId)
        assertEquals(1_796_392_475L, page.rows[0].segmentStartTimeSeconds)
        assertEquals(1_796_392_475_000L, page.rows[0].startedAtMs)
        assertEquals(1_796_393_675_000L, page.rows[0].endedAtMs)
        assertEquals(82.0, page.rows[0].startSocPercent!!, 0.001)
        assertEquals(79.0, page.rows[0].endSocPercent!!, 0.001)
        assertEquals(1488.0, page.rows[0].odometerFirstKm!!, 0.001)
        assertEquals(1491.0, page.rows[0].odometerLastKm!!, 0.001)
        assertEquals(1_796_400_000_000L, page.rows[1].startedAtMs)
        assertEquals(1_796_400_600_000L, page.rows[1].endedAtMs)
    }

    @Test
    fun parsesSafeTripDetailsWithoutAnyLocationFields() {
        val json = JSONObject(
            """
            {
              "server_distance_raw": 3,
              "server_battery_consumption_raw": -3,
              "points_total": 18,
              "battery": {"first": 56, "last": 53},
              "odometer": {"first": 1488, "last": 1491}
            }
            """.trimIndent()
        )

        val details = ServerTripDetails.fromJson(json)

        assertEquals(3.0, details.serverDistanceRaw!!, 0.001)
        assertEquals(-3.0, details.serverBatteryConsumptionRaw!!, 0.001)
        assertEquals(18, details.pointsTotal)
        assertEquals(56.0, details.startSocPercent!!, 0.001)
        assertEquals(53.0, details.endSocPercent!!, 0.001)
        assertEquals(1488.0, details.odometerFirstKm!!, 0.001)
        assertEquals(1491.0, details.odometerLastKm!!, 0.001)
    }

    @Test
    fun missingOptionalServerFieldsRemainUnknown() {
        val page = ServerTripsPage.fromJson(JSONObject("""{"rows":[{"travel_id":7}]}"""))

        assertEquals(1, page.rows.size)
        assertEquals(7L, page.rows.single().travelId)
        assertNull(page.rows.single().startedAtMs)
        assertNull(page.rows.single().startSocPercent)
        assertNull(page.rows.single().odometerFirstKm)
    }
}
