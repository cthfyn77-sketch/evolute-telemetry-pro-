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
    fun offlineSnapshotsRemainInHistoryAndBreakRangeContinuity() {
        val context = RuntimeEnvironment.getApplication()
        SnapshotDb.resetForTests()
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
            assertEquals(3, rangeSamples.size)
            assertEquals(1.0, rangeSamples.first().odometerKm, 0.001)
            assertEquals(false, rangeSamples[1].online)
            assertEquals(3.0, rangeSamples.last().odometerKm, 0.001)

            // The offline row is a break marker: a short outage must not be
            // interpolated as if the two online readings were continuous.
            val estimator = RangeEstimator()
            rangeSamples.forEach(estimator::add)
            // The offline marker breaks continuity, and three snapshots
            // are not enough to produce the minimum eight measured intervals.
            assertEquals(null, estimator.estimate(98.0, 170.0))
        } finally {
            db.close()
            SnapshotDb.resetForTests()
            context.deleteDatabase("evolute_telemetry_pro.sqlite")
        }
    }


    @Test
    fun failedTelemetryPollCreatesOnlyOneOfflineContinuityMarker() {
        val context = RuntimeEnvironment.getApplication()
        SnapshotDb.resetForTests()
        context.deleteDatabase("evolute_telemetry_pro.sqlite")
        val db = SnapshotDb.get(context)
        try {
            db.insert(TelemetrySnapshot(98.0, 12.0, 175.0, true, true, null, emptyMap()))
            assertTrue(db.markOfflineIfNeeded())
            assertEquals(false, db.markOfflineIfNeeded())

            val samples = db.recentSamples()
            assertEquals(2, samples.size)
            assertEquals(true, samples[0].online)
            assertEquals(false, samples[1].online)
            assertEquals(12.0, samples[1].odometerKm, 0.001)
            assertEquals(98.0, samples[1].socPercent, 0.001)
        } finally {
            SnapshotDb.resetForTests()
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
    fun downsampledSocHistoryKeepsOfflineBoundaryAndRecoveryPoint() {
        val context = RuntimeEnvironment.getApplication()
        SnapshotDb.resetForTests()
        context.deleteDatabase("evolute_telemetry_pro.sqlite")
        val db = SnapshotDb.get(context)
        try {
            db.insert(TelemetrySnapshot(99.0, 1.0, 180.0, true, true, null, emptyMap()))
            Thread.sleep(2)
            db.insert(TelemetrySnapshot(98.8, 1.0, 180.0, false, false, null, emptyMap()))
            Thread.sleep(2)
            db.insert(TelemetrySnapshot(98.7, 1.1, 180.0, true, true, null, emptyMap()))
            Thread.sleep(2)
            db.insert(TelemetrySnapshot(98.6, 1.2, 180.0, true, true, null, emptyMap()))
            Thread.sleep(2)
            db.insert(TelemetrySnapshot(98.5, 1.3, 180.0, true, true, null, emptyMap()))

            // With five rows and a limit of two, ordinary stride sampling
            // would keep ids 1, 3 and 5, dropping the offline marker at id 2.
            val points = db.recentSocSamples(sinceMs = 0L, limit = 2)
            assertEquals(4, points.size)
            assertEquals(true, points[0].online)
            assertEquals(false, points[1].online)
            assertEquals(true, points[2].online)
            assertEquals(true, points[3].online)
            assertEquals(false, points[0].gapBefore)
            assertEquals(true, points[1].gapBefore)
            assertEquals(true, points[2].gapBefore)
        } finally {
            db.close()
            SnapshotDb.resetForTests()
            context.deleteDatabase("evolute_telemetry_pro.sqlite")
        }
    }

    @Test
    fun telemetryHistoryAndRangeEstimatorInputsSurviveDatabaseReopen() {
        val context = RuntimeEnvironment.getApplication()
        SnapshotDb.resetForTests()
        context.deleteDatabase("evolute_telemetry_pro.sqlite")

        val db = SnapshotDb.get(context)
        try {
            (0..8).forEach { km ->
                db.insert(
                    TelemetrySnapshot(
                        soc = 100.0 - km * 0.5,
                        odometer = km.toDouble(),
                        stockRange = 180.0,
                        online = true,
                        ready = false,
                        updatedAt = "2026-11-27T12:00:00Z",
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
            assertEquals(96.0, latest!!.soc, 0.001)
            assertEquals(8.0, latest.odometer, 0.001)
            assertEquals("12.8", latest.sensors["12VBatteryVoltage"])

            val history = reopened.batteryHistory()
            assertEquals(9, history.size)
            assertEquals(0.0, history.first().odometer, 0.001)
            assertEquals(8.0, history.last().odometer, 0.001)
            assertEquals(12.0, org.json.JSONObject(history.first().sensorsJson)
                .getDouble("12VBatteryVoltage"), 0.001)

            val estimator = RangeEstimator()
            reopened.recentSamples().forEach(estimator::add)
            val estimate = estimator.estimate(96.0, latest.stockRange)
            assertNotNull(estimate)
            assertEquals(RangeEstimator.Source.MEASURED_1_KM, estimate!!.source)
            assertEquals(192.0, estimate.rangeKm, 0.001)
        } finally {
            db.close()
            SnapshotDb.resetForTests()
            context.deleteDatabase("evolute_telemetry_pro.sqlite")
        }
    }


    @Test
    fun telemetrySnapshotHistoryIsCappedAtTwentyThousandRows() {
        val context = RuntimeEnvironment.getApplication()
        SnapshotDb.resetForTests()
        context.deleteDatabase("evolute_telemetry_pro.sqlite")
        val db = SnapshotDb.get(context)
        try {
            (0..20_004).forEach { index ->
                db.insert(
                    TelemetrySnapshot(
                        soc = 80.0,
                        odometer = index.toDouble(),
                        stockRange = 180.0,
                        online = true,
                        ready = false,
                        updatedAt = null,
                        sensors = emptyMap()
                    )
                )
            }

            assertEquals(20_000L, db.count())
            val retained = db.recentSamples()
            assertEquals(20_000, retained.size)
            assertEquals(5.0, retained.first().odometerKm, 0.001)
            assertEquals(20_004.0, retained.last().odometerKm, 0.001)
        } finally {
            SnapshotDb.resetForTests()
            context.deleteDatabase("evolute_telemetry_pro.sqlite")
        }
    }

    @Test
    fun sampleRetentionDoesNotDeleteTripOrChargingSessionHistory() {
        val context = RuntimeEnvironment.getApplication()
        SnapshotDb.resetForTests()
        context.deleteDatabase("evolute_telemetry_pro.sqlite")
        val db = SnapshotDb.get(context)
        try {
            val tripId = db.startTrip(1_000L, 10.0, 90.0, null, null)
            db.insert(
                TelemetrySnapshot(
                    soc = 80.0,
                    odometer = 10.0,
                    stockRange = 180.0,
                    online = true,
                    ready = true,
                    updatedAt = null,
                    sensors = emptyMap()
                ),
                charging = true
            )
            val initialSession = db.recentChargingSessions().single()
            assertEquals(80.0, initialSession.cableInsertedSoc!!, 0.001)

            // Push the samples table past its retention limit. The trip and
            // charging records are independent history and must remain intact.
            (1..20_000).forEach { index ->
                db.insert(
                    TelemetrySnapshot(
                        soc = 80.0,
                        odometer = 10.0 + index,
                        stockRange = 180.0,
                        online = true,
                        ready = false,
                        updatedAt = null,
                        sensors = emptyMap()
                    )
                )
            }

            assertEquals(20_000L, db.count())
            assertEquals(tripId, db.activeTrip()?.id)
            assertEquals(1, db.recentTrips().size)
            val sessions = db.recentChargingSessions()
            assertEquals(1, sessions.size)
            assertEquals(initialSession.id, sessions.single().id)
            assertEquals(80.0, sessions.single().cableInsertedSoc!!, 0.001)
        } finally {
            db.close()
            SnapshotDb.resetForTests()
            context.deleteDatabase("evolute_telemetry_pro.sqlite")
        }
    }

    @Test
    fun measuredRangeHistoryRestoresAcrossChargeCompletedWhileAppWasClosed() {
        val context = RuntimeEnvironment.getApplication()
        SnapshotDb.resetForTests()
        context.deleteDatabase("evolute_telemetry_pro.sqlite")
        var db = SnapshotDb.get(context)
        try {
            // Eight valid discharge intervals before the charging session.
            (0..8).forEach { km ->
                db.insert(
                    TelemetrySnapshot(
                        soc = 100.0 - km * 0.4,
                        odometer = km.toDouble(),
                        stockRange = 180.0,
                        online = true,
                        ready = false,
                        updatedAt = null,
                        sensors = emptyMap()
                    )
                )
                Thread.sleep(2)
            }

            // Cable is connected; this sample must split, not erase, history.
            db.insert(
                TelemetrySnapshot(96.8, 8.0, 180.0, true, false, null, emptyMap()),
                charging = true
            )
            db.close()
            SnapshotDb.resetForTests()

            // The app is closed for the whole charge. On restart the first
            // sample reports unplugged and a higher SOC, marking the boundary.
            db = SnapshotDb.get(context)
            db.insert(TelemetrySnapshot(100.0, 8.0, 250.0, true, false, null, emptyMap()))
            Thread.sleep(2)
            (1..7).forEach { km ->
                db.insert(
                    TelemetrySnapshot(
                        soc = 100.0 - km * 0.4,
                        odometer = 8.0 + km,
                        stockRange = 250.0,
                        online = true,
                        ready = false,
                        updatedAt = null,
                        sensors = emptyMap()
                    )
                )
                Thread.sleep(2)
            }

            val estimator = RangeEstimator()
            db.recentSamples().forEach(estimator::add)
            val estimate = estimator.estimate(97.2, 250.0)
            assertNotNull(estimate)
            assertEquals(RangeEstimator.Source.MEASURED_1_KM, estimate!!.source)
            // Latest pre-charge interval (0.4%) plus seven post-charge intervals.
            assertEquals(40.0, estimate.socPer100Km, 0.001)
            assertEquals(97.2 / 0.4, estimate.rangeKm, 0.001)
        } finally {
            db.close()
            SnapshotDb.resetForTests()
            context.deleteDatabase("evolute_telemetry_pro.sqlite")
        }
    }

    @Test
    fun rangeHistoryRestoresMoreThanPrevious500SampleLimitAfterReopen() {
        val context = RuntimeEnvironment.getApplication()
        SnapshotDb.resetForTests()
        context.deleteDatabase("evolute_telemetry_pro.sqlite")

        val db = SnapshotDb.get(context)
        try {
            (0..519).forEach { index ->
                db.insert(
                    TelemetrySnapshot(
                        soc = 80.0 - (index % 10) * 0.1,
                        odometer = index.toDouble(),
                        stockRange = 180.0,
                        online = true,
                        ready = false,
                        updatedAt = null,
                        sensors = emptyMap()
                    )
                )
                Thread.sleep(2)
            }

            assertEquals(520L, db.count())
            db.close()

            val reopened = SnapshotDb.get(context)
            val restored = reopened.recentSamples()
            assertEquals(520, restored.size)
            assertEquals(0.0, restored.first().odometerKm, 0.001)
            assertEquals(519.0, restored.last().odometerKm, 0.001)
        } finally {
            db.close()
            SnapshotDb.resetForTests()
            context.deleteDatabase("evolute_telemetry_pro.sqlite")
        }
    }


    @Test
    fun measuredRangeEstimateIsRestoredFromPersistedSamplesAfterReopen() {
        val context = RuntimeEnvironment.getApplication()
        SnapshotDb.resetForTests()
        context.deleteDatabase("evolute_telemetry_pro.sqlite")

        val db = SnapshotDb.get(context)
        try {
            (0..8).forEach { index ->
                db.insert(
                    TelemetrySnapshot(
                        soc = 80.0 - index * 0.4,
                        odometer = index.toDouble(),
                        stockRange = 180.0,
                        online = true,
                        ready = false,
                        updatedAt = null,
                        sensors = emptyMap()
                    )
                )
                Thread.sleep(2)
            }

            assertEquals(9L, db.count())
            db.close()

            val reopened = SnapshotDb.get(context)
            val estimator = RangeEstimator()
            reopened.recentSamples().forEach(estimator::add)

            val estimate = estimator.estimate(76.8, 180.0)
            assertNotNull(estimate)
            assertEquals(RangeEstimator.Source.MEASURED_1_KM, estimate!!.source)
            assertEquals(40.0, estimate.socPer100Km, 0.001)
            assertEquals(192.0, estimate.rangeKm, 0.01)
        } finally {
            db.close()
            SnapshotDb.resetForTests()
            context.deleteDatabase("evolute_telemetry_pro.sqlite")
        }
    }


    @Test
    fun upgradingVersionFiveDatabasePrunesHistoryToTwentyThousandRows() {
        val context = RuntimeEnvironment.getApplication()
        SnapshotDb.resetForTests()
        context.deleteDatabase("evolute_telemetry_pro.sqlite")
        val file = context.getDatabasePath("evolute_telemetry_pro.sqlite")
        file.parentFile?.mkdirs()

        val legacy = android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(file, null)
        try {
            legacy.execSQL("""CREATE TABLE samples(
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                captured_at TEXT NOT NULL,
                captured_ms INTEGER NOT NULL,
                api_updated_at TEXT,
                soc REAL NOT NULL,
                odometer REAL NOT NULL,
                stock_range REAL,
                online INTEGER NOT NULL,
                ready INTEGER NOT NULL,
                charging INTEGER NOT NULL,
                sensors_json TEXT NOT NULL
            )""")
            legacy.beginTransaction()
            try {
                for (index in 0..20_004) {
                    legacy.execSQL(
                        "INSERT INTO samples(captured_at,captured_ms,soc,odometer,online,ready,charging,sensors_json) VALUES(?,?,?,?,?,?,?,?)",
                        arrayOf("legacy-$index", index.toLong(), 80.0, index.toDouble(), 1, 0, 0, "{}")
                    )
                }
                legacy.setTransactionSuccessful()
            } finally {
                legacy.endTransaction()
            }
            legacy.version = 5
        } finally {
            legacy.close()
        }

        val upgraded = SnapshotDb.get(context)
        try {
            assertEquals(20_000L, upgraded.count())
            val retained = upgraded.recentSamples()
            assertEquals(20_000, retained.size)
            assertEquals(5.0, retained.first().odometerKm, 0.001)
            assertEquals(20_004.0, retained.last().odometerKm, 0.001)
        } finally {
            upgraded.close()
            SnapshotDb.resetForTests()
            context.deleteDatabase("evolute_telemetry_pro.sqlite")
        }
    }
}
