package com.evolute.telemetrypro.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class SnapshotDbPersistenceTest {
    @Test
    fun parsesVehicleWallTimeWithoutApplyingPhoneTimezone() {
        val expected = java.time.Instant.parse("2026-11-30T09:29:00Z").toEpochMilli()
        assertEquals(expected, SnapshotDb.parseTelemetryTimestampMillis("2026-11-30T09:29:00"))
    }

    @Test
    fun usesVehicleTimestampOffsetInsteadOfPhoneWallClock() {
        val context = RuntimeEnvironment.getApplication()
        SnapshotDb.resetForTests()
        context.deleteDatabase("evolute_telemetry_pro.sqlite")
        val db = SnapshotDb.get(context)
        try {
            db.insert(TelemetrySnapshot(
                soc = 92.0, odometer = 37523.0, stockRange = null,
                online = true, ready = true,
                updatedAt = "2026-11-30T09:29:00+03:00",
                sensors = emptyMap()
            ))

            val expected = java.time.Instant.parse("2026-11-30T06:29:00Z").toEpochMilli()
            assertEquals(expected, db.latestCapturedAtMs())
            assertEquals("2026-11-30T06:29:00Z", db.batteryHistory().single().capturedAt)
        } finally {
            SnapshotDb.resetForTests()
            context.deleteDatabase("evolute_telemetry_pro.sqlite")
        }
    }

    @Test
    fun offlineSnapshotsRemainInHistoryButAreExcludedFromRangeInputs() {
        val context = RuntimeEnvironment.getApplication()
        context.deleteDatabase("evolute_telemetry_pro.sqlite")
        val db = SnapshotDb.get(context)
        try {
            db.insert(TelemetrySnapshot(99.0, 1.0, 180.0, true, true, null, emptyMap()))
            Thread.sleep(2)
            db.insert(TelemetrySnapshot(98.5, 2.0, 175.0, false, false, null, emptyMap()))
            Thread.sleep(2)
            db.insert(TelemetrySnapshot(98.0, 3.0, 170.0, true, true, null, emptyMap()))

            assertEquals(3L, db.count())
            assertEquals(3, db.batteryHistory().size)
            val rangeSamples = db.recentSamples()
            assertEquals(2, rangeSamples.size)
            assertEquals(1.0, rangeSamples.first().odometerKm, 0.001)
            assertEquals(3.0, rangeSamples.last().odometerKm, 0.001)
        } finally {
            db.close()
            context.deleteDatabase("evolute_telemetry_pro.sqlite")
        }
    }


    @Test
    fun tripHistorySamplesPreserveChronologyAndOfflineBreakMarkers() {
        val context = RuntimeEnvironment.getApplication()
        SnapshotDb.resetForTests()
        context.deleteDatabase("evolute_telemetry_pro.sqlite")
        val db = SnapshotDb.get(context)
        try {
            db.insert(TelemetrySnapshot(90.0, 10.0, null, true, true, null, emptyMap()))
            Thread.sleep(2)
            db.insert(TelemetrySnapshot(89.0, 10.2, null, false, false, null, emptyMap()))
            Thread.sleep(2)
            db.insert(TelemetrySnapshot(88.0, 10.2, null, true, true, null, emptyMap()))

            val points = db.tripHistorySamples()
            assertEquals(3, points.size)
            assertEquals(10.0, points[0].odometerKm, 0.001)
            assertEquals(true, points[0].online)
            assertEquals(false, points[1].online)
            assertEquals(10.2, points[2].odometerKm, 0.001)
            assertTrue(points.zipWithNext().all { (a, b) -> b.capturedAtMs > a.capturedAtMs })
        } finally {
            SnapshotDb.resetForTests()
            context.deleteDatabase("evolute_telemetry_pro.sqlite")
        }
    }

    @Test
    fun telemetryHistoryAndRangeEstimatorInputsSurviveDatabaseReopen() {
        val context = RuntimeEnvironment.getApplication()
        context.deleteDatabase("evolute_telemetry_pro.sqlite")

        val db = SnapshotDb.get(context)
        try {
            (0..20).forEach { km ->
                db.insert(
                    TelemetrySnapshot(
                        soc = 100.0 - km * 0.5,
                        odometer = km.toDouble(),
                        stockRange = 180.0,
                        online = true,
                        ready = false,
                        updatedAt = "2026-11-27T12:" + km.toString().padStart(2, '0') + ":00Z",
                        sensors = mapOf("12VBatteryVoltage" to (12.0 + km * 0.1).toString())
                    )
                )
                // Telemetry timestamps advance with each synthetic kilometre,
                // so RangeEstimator replays samples in event-time order.
                Thread.sleep(2)
            }

            assertEquals(21L, db.count())
            db.close()

            // SQLiteOpenHelper reopens the same on-disk database, as it does
            // when the application process is recreated.
            val reopened = SnapshotDb.get(context)
            assertEquals(21L, reopened.count())

            val latest = reopened.latest()
            assertNotNull(latest)
            assertEquals(90.0, latest!!.soc, 0.001)
            assertEquals(20.0, latest.odometer, 0.001)
            assertEquals("14.0", latest.sensors["12VBatteryVoltage"])

            val history = reopened.batteryHistory()
            assertEquals(21, history.size)
            assertEquals(0.0, history.first().odometer, 0.001)
            assertEquals(20.0, history.last().odometer, 0.001)
            assertEquals(12.0, org.json.JSONObject(history.first().sensorsJson)
                .getDouble("12VBatteryVoltage"), 0.001)

            val estimator = RangeEstimator()
            reopened.recentSamples().forEach(estimator::add)
            val estimate = estimator.estimate(90.0, latest.stockRange)
            assertNotNull(estimate)
            assertEquals(RangeEstimator.Source.MEASURED_1_KM, estimate!!.source)
            assertEquals(180.0, estimate.rangeKm, 0.001)
        } finally {
            db.close()
            context.deleteDatabase("evolute_telemetry_pro.sqlite")
        }
    }

    @Test
    fun socHistoryKeepsOnlyOnlineMeasurementsAndParsesBatteryTemperature() {
        val context = RuntimeEnvironment.getApplication()
        SnapshotDb.resetForTests()
        context.deleteDatabase("evolute_telemetry_pro.sqlite")
        val db = SnapshotDb.get(context)
        try {
            db.insert(
                TelemetrySnapshot(
                    soc = 81.5, odometer = 120.0, stockRange = null,
                    online = true, ready = true, updatedAt = null, sensors = emptyMap(),
                    rawSensorsJson = """{"sensors":{"batteryTemp":25.5}}"""
                ),
                charging = true
            )
            Thread.sleep(2)
            db.insert(
                TelemetrySnapshot(
                    soc = 80.0, odometer = 120.1, stockRange = null,
                    online = false, ready = false, updatedAt = null, sensors = emptyMap()
                )
            )
            Thread.sleep(2)
            db.insert(
                TelemetrySnapshot(
                    soc = 80.5, odometer = 120.2, stockRange = null,
                    online = true, ready = null, updatedAt = null, sensors = emptyMap(),
                    rawSensorsJson = """{"sensors":{"batteryTemperature":"24.0"}}"""
                )
            )

            val points = db.recentSocSamples(System.currentTimeMillis() - 60_000L)
            assertEquals(2, points.size)
            assertEquals(81.5, points.first().soc, 0.001)
            assertEquals(80.5, points.last().soc, 0.001)
            assertEquals(true, points.first().ready)
            assertEquals(true, points.first().charging)
            assertEquals(25.5, points.first().batteryTemp!!, 0.001)
            assertEquals(null, points.last().ready)
            assertEquals(24.0, points.last().batteryTemp!!, 0.001)
            assertTrue(points.zipWithNext().all { (a, b) -> b.capturedAtMs > a.capturedAtMs })
        } finally {
            SnapshotDb.resetForTests()
            context.deleteDatabase("evolute_telemetry_pro.sqlite")
        }
    }


    @Test
    fun socHistoryKeepsGapMarkersWhenIntermediateRowsAreDownsampled() {
        val context = RuntimeEnvironment.getApplication()
        SnapshotDb.resetForTests()
        context.deleteDatabase("evolute_telemetry_pro.sqlite")
        val db = SnapshotDb.get(context)
        try {
            db.insert(TelemetrySnapshot(90.0, 10.0, null, true, true, null, emptyMap()))
            db.insert(TelemetrySnapshot(89.0, 10.1, null, true, true, null, emptyMap()))
            db.insert(TelemetrySnapshot(
                88.0, 10.2, null, true, true, null, emptyMap(),
                rawSensorsJson = """{"vehicle":{"battery":{"battery":{"batteryTemperature":"23.5"}}}}"""
            ))
            db.writableDatabase.execSQL(
                "UPDATE samples SET captured_ms = CASE id WHEN 1 THEN 1000 WHEN 2 THEN 200000 WHEN 3 THEN 201000 END"
            )

            val points = db.recentSocSamples(sinceMs = 0L, limit = 2)
            assertEquals(2, points.size)
            assertEquals(1000L, points.first().capturedAtMs)
            assertEquals(201000L, points.last().capturedAtMs)
            assertTrue("A skipped intermediate row must not hide a long plotted gap", points.last().gapBefore)
            assertEquals(23.5, points.last().batteryTemp!!, 0.001)
        } finally {
            SnapshotDb.resetForTests()
            context.deleteDatabase("evolute_telemetry_pro.sqlite")
        }
    }


    @Test
    fun socHistoryRespectsPointLimitAndKeepsBothEndpoints() {
        val context = RuntimeEnvironment.getApplication()
        SnapshotDb.resetForTests()
        context.deleteDatabase("evolute_telemetry_pro.sqlite")
        val db = SnapshotDb.get(context)
        try {
            repeat(4) { index ->
                db.insert(TelemetrySnapshot(
                    soc = 90.0 - index,
                    odometer = 10.0 + index,
                    stockRange = null,
                    online = true,
                    ready = true,
                    updatedAt = null,
                    sensors = emptyMap()
                ))
                Thread.sleep(2)
            }

            val limited = db.recentSocSamples(sinceMs = 0L, limit = 3)
            assertEquals(3, limited.size)
            assertEquals(90.0, limited.first().soc, 0.001)
            assertEquals(87.0, limited.last().soc, 0.001)

            val minimumLimit = db.recentSocSamples(sinceMs = 0L, limit = 0)
            assertEquals(2, minimumLimit.size)
            assertEquals(90.0, minimumLimit.first().soc, 0.001)
            assertEquals(87.0, minimumLimit.last().soc, 0.001)
        } finally {
            SnapshotDb.resetForTests()
            context.deleteDatabase("evolute_telemetry_pro.sqlite")
        }
    }


    @Test
    fun socHistoryDownsamplesEvenlyToTheConfiguredMaximum() {
        val context = RuntimeEnvironment.getApplication()
        SnapshotDb.resetForTests()
        context.deleteDatabase("evolute_telemetry_pro.sqlite")
        val db = SnapshotDb.get(context)
        try {
            repeat(1501) { index ->
                db.insert(TelemetrySnapshot(
                    soc = 100.0 - index / 100.0,
                    odometer = 10.0 + index / 1000.0,
                    stockRange = null,
                    online = true,
                    ready = true,
                    updatedAt = null,
                    sensors = emptyMap()
                ))
            }
            db.writableDatabase.execSQL(
                "UPDATE samples SET captured_ms = id * 1000"
            )

            val points = db.recentSocSamples(sinceMs = 0L, limit = 1500)
            assertEquals(1500, points.size)
            assertEquals(100.0, points.first().soc, 0.001)
            assertEquals(85.0, points.last().soc, 0.001)
            assertTrue(points.zipWithNext().all { (a, b) ->
                b.capturedAtMs > a.capturedAtMs && b.soc < a.soc
            })
            assertTrue("Regular one-second samples must not become artificial gaps when downsampled",
                points.none { it.gapBefore })
        } finally {
            SnapshotDb.resetForTests()
            context.deleteDatabase("evolute_telemetry_pro.sqlite")
        }
    }

    @Test
    fun socHistoryUsesInclusiveTimeBoundaryAndRejectsOutOfRangeValues() {
        val context = RuntimeEnvironment.getApplication()
        SnapshotDb.resetForTests()
        context.deleteDatabase("evolute_telemetry_pro.sqlite")
        val db = SnapshotDb.get(context)
        try {
            db.insert(TelemetrySnapshot(100.0, 1.0, null, true, true, null, emptyMap()))
            db.insert(TelemetrySnapshot(0.0, 2.0, null, true, true, null, emptyMap()))
            db.insert(TelemetrySnapshot(-0.1, 3.0, null, true, true, null, emptyMap()))
            db.insert(TelemetrySnapshot(100.1, 4.0, null, true, true, null, emptyMap()))
            db.insert(TelemetrySnapshot(50.0, 5.0, null, false, false, null, emptyMap()))
            db.writableDatabase.execSQL(
                "UPDATE samples SET captured_ms = CASE id WHEN 1 THEN 1000 WHEN 2 THEN 2000 WHEN 3 THEN 3000 WHEN 4 THEN 4000 WHEN 5 THEN 5000 END"
            )

            val points = db.recentSocSamples(sinceMs = 2000L)
            assertEquals("The cutoff timestamp is inclusive and SOC 0 is valid", 1, points.size)
            assertEquals(2000L, points.single().capturedAtMs)
            assertEquals(0.0, points.single().soc, 0.001)

            val allValid = db.recentSocSamples(sinceMs = 1000L)
            assertEquals(2, allValid.size)
            assertEquals(100.0, allValid.first().soc, 0.001)
            assertEquals(0.0, allValid.last().soc, 0.001)
        } finally {
            SnapshotDb.resetForTests()
            context.deleteDatabase("evolute_telemetry_pro.sqlite")
        }
    }


    @Test
    fun rangeHistoryLoadsTheWholeLastTwentyKilometresIncludingParkedSamples() {
        val context = RuntimeEnvironment.getApplication()
        SnapshotDb.resetForTests()
        context.deleteDatabase("evolute_telemetry_pro.sqlite")
        val db = SnapshotDb.get(context)
        try {
            // 35 telemetry records per kilometre: the latest 20 km contain
            // substantially more than the old 500-row limit.
            repeat(1051) { index ->
                db.insert(TelemetrySnapshot(
                    soc = 100.0 - index * 0.001,
                    odometer = (index / 35).toDouble(),
                    stockRange = null,
                    online = true,
                    ready = false,
                    updatedAt = null,
                    sensors = emptyMap()
                ))
            }
            db.writableDatabase.execSQL("UPDATE samples SET captured_ms = id * 1000")

            val history = db.recentSamples()
            assertTrue("The entire 20-km window must be restored, not just 500 rows", history.size > 500)
            assertTrue("Include the preceding odometer anchor", history.first().odometerKm < 10.0)
            assertEquals(30.0, history.last().odometerKm, 0.001)
            assertTrue("Repeated odometer values while parked must be retained",
                history.zipWithNext().any { (a, b) -> a.odometerKm == b.odometerKm })
            assertTrue("History must be replayed in telemetry event-time order",
                history.zipWithNext().all { (a, b) -> b.capturedAtMillis > a.capturedAtMillis })
        } finally {
            SnapshotDb.resetForTests()
            context.deleteDatabase("evolute_telemetry_pro.sqlite")
        }
    }

}
