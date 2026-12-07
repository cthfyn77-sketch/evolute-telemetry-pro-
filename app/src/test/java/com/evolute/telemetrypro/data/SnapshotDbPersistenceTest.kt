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
    fun repeatedSourceSnapshotIsNotPersistedButChangedTelemetryIs() {
        val context = RuntimeEnvironment.getApplication()
        SnapshotDb.resetForTests()
        context.deleteDatabase("evolute_telemetry_pro.sqlite")
        val db = SnapshotDb.get(context)
        try {
            val first = TelemetrySnapshot(
                soc = 82.0,
                odometer = 120.5,
                stockRange = 190.0,
                online = true,
                ready = true,
                updatedAt = "2026-12-07T12:00:00Z",
                sensors = mapOf("batteryTemp" to "24.0")
            )
            db.insert(first, charging = false)
            db.insert(first, charging = false)
            assertEquals("Repeated polling of one source observation is not new history", 1L, db.count())

            db.insert(first.copy(soc = 81.9), charging = false)
            assertEquals("A real SOC change is retained even if the source timestamp is unchanged", 2L, db.count())
        } finally {
            SnapshotDb.resetForTests()
            context.deleteDatabase("evolute_telemetry_pro.sqlite")
        }
    }

    @Test
    fun offlineSnapshotsRemainInHistoryAsRangeContinuityMarkers() {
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
            assertEquals(2, db.batteryHistory().size)
            val rangeSamples = db.recentSamples()
            assertEquals(3, rangeSamples.size)
            assertEquals(1.0, rangeSamples.first().odometerKm, 0.001)
            assertEquals(false, rangeSamples[1].online)
            assertEquals(2.0, rangeSamples[1].odometerKm, 0.001)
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
            (0..8).forEach { km ->
                db.insert(
                    TelemetrySnapshot(
                        soc = 100.0 - km * 1.0,
                        odometer = km.toDouble(),
                        stockRange = 180.0,
                        online = true,
                        ready = false,
                        updatedAt = "2026-11-27T12:${"%02d".format(km)}:00Z",
                        sensors = mapOf("12VBatteryVoltage" to (12.0 + km * 0.1).toString())
                    )
                )
                // SnapshotDb timestamps rows with the wall clock. Keep each
                // synthetic sample distinct so RangeEstimator can replay them
                // in strictly increasing capture-time order.
                Thread.sleep(2)
            }

            assertEquals(9L, db.count())
            db.close()

            // SQLiteOpenHelper reopens the same on-disk database, as it does
            // when the application process is recreated.
            val reopened = SnapshotDb.get(context)
            assertEquals(9L, reopened.count())

            val latest = reopened.latest()
            assertNotNull(latest)
            assertEquals(92.0, latest!!.soc, 0.001)
            assertEquals(8.0, latest.odometer, 0.001)
            assertEquals("12.8", latest.sensors["12VBatteryVoltage"])

            val history = reopened.batteryHistory()
            assertEquals(9, history.size)
            assertEquals(0.0, history.first().odometer, 0.001)
            assertEquals(8.0, history.last().odometer, 0.001)
            assertEquals(12.0, org.json.JSONObject(history.first().sensorsJson)
                .getDouble("12VBatteryVoltage"), 0.001)

            val estimator = RangeEstimator()
            // The database test inserts snapshots milliseconds apart. Replay
            // their persisted values on a realistic synthetic one-minute cadence
            // so the shared 180 km/h odometer validator is tested, not wall-clock jitter.
            reopened.recentSamples().forEachIndexed { index, sample ->
                estimator.add(sample.copy(capturedAtMillis = index * 60_000L + 1L))
            }
            val estimate = estimator.estimate(92.0, latest.stockRange)
            assertNotNull(estimate)
            assertEquals(RangeEstimator.Source.MEASURED_1_KM, estimate!!.source)
            assertEquals(92.0, estimate.rangeKm, 0.001)
        } finally {
            db.close()
            context.deleteDatabase("evolute_telemetry_pro.sqlite")
        }
    }

    @Test
    fun batteryHistoryDownsamplingKeepsEvenlySpacedEndpoints() {
        val context = RuntimeEnvironment.getApplication()
        SnapshotDb.resetForTests()
        context.deleteDatabase("evolute_telemetry_pro.sqlite")
        val db = SnapshotDb.get(context)
        try {
            (0..4).forEach { index ->
                db.insert(
                    TelemetrySnapshot(
                        soc = 90.0 - index,
                        odometer = 10.0 + index,
                        stockRange = null,
                        online = true,
                        ready = false,
                        updatedAt = "2026-12-07T12:0$index:00Z",
                        sensors = emptyMap()
                    )
                )
                Thread.sleep(2)
            }

            val sampled = db.batteryHistory(limit = 3)
            assertEquals(3, sampled.size)
            assertEquals(10.0, sampled.first().odometer, 0.001)
            assertEquals(12.0, sampled[1].odometer, 0.001)
            assertEquals(14.0, sampled.last().odometer, 0.001)
        } finally {
            SnapshotDb.resetForTests()
            context.deleteDatabase("evolute_telemetry_pro.sqlite")
        }
    }

    @Test
    fun rangeHistoryCanLoadOnlyRowsInsertedAfterTheProcessedId() {
        val context = RuntimeEnvironment.getApplication()
        SnapshotDb.resetForTests()
        context.deleteDatabase("evolute_telemetry_pro.sqlite")
        val db = SnapshotDb.get(context)
        try {
            (0..2).forEach { index ->
                db.insert(
                    TelemetrySnapshot(
                        soc = 90.0 - index,
                        odometer = 10.0 + index,
                        stockRange = null,
                        online = true,
                        ready = false,
                        updatedAt = "2026-12-07T12:0$index:00Z",
                        sensors = emptyMap()
                    )
                )
                Thread.sleep(2)
            }

            assertEquals(3L, db.latestSampleId())
            val appended = db.recentSamplesAfterId(1L)
            assertEquals(2, appended.size)
            assertEquals(11.0, appended.first().odometerKm, 0.001)
            assertEquals(12.0, appended.last().odometerKm, 0.001)
        } finally {
            SnapshotDb.resetForTests()
            context.deleteDatabase("evolute_telemetry_pro.sqlite")
        }
    }

    @Test
    fun tripHistoryCanReadOnlyRowsInsertedAfterTheLastProcessedId() {
        val context = RuntimeEnvironment.getApplication()
        SnapshotDb.resetForTests()
        context.deleteDatabase("evolute_telemetry_pro.sqlite")
        val db = SnapshotDb.get(context)
        try {
            db.insert(TelemetrySnapshot(90.0, 10.0, null, true, true, null, emptyMap()))
            Thread.sleep(2)
            val first = db.tripHistorySamples()
            assertEquals(1, first.size)
            val lastProcessedId = first.last().sampleId

            db.insert(TelemetrySnapshot(89.0, 11.0, null, true, true, null, emptyMap()))
            Thread.sleep(2)
            db.insert(TelemetrySnapshot(88.0, 12.0, null, true, true, null, emptyMap()))

            val appended = db.tripHistorySamplesAfterId(lastProcessedId)
            assertEquals(2, appended.size)
            assertEquals(11.0, appended.first().odometerKm, 0.001)
            assertEquals(12.0, appended.last().odometerKm, 0.001)
            assertTrue(appended.first().sampleId > lastProcessedId)
            assertTrue(appended.zipWithNext().all { (a, b) -> b.sampleId > a.sampleId })
        } finally {
            SnapshotDb.resetForTests()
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

}
