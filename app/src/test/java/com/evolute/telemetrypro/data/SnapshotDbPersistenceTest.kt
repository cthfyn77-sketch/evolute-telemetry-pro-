package com.evolute.telemetrypro.data

import com.evolute.core.contracts.DataQualityAssessment
import com.evolute.core.contracts.DataQualityStatus
import com.evolute.core.contracts.RawObservation
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import android.database.sqlite.SQLiteDatabase
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class SnapshotDbPersistenceTest {
    @Test
    fun offlineSnapshotsRemainInHistoryAsRangeContinuityMarkers() {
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
            assertEquals(2.0, rangeSamples[1].odometerKm, 0.001)
            assertEquals(3.0, rangeSamples.last().odometerKm, 0.001)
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
    fun telemetryHistoryAndRangeEstimatorInputsSurviveDatabaseReopen() {
        val context = RuntimeEnvironment.getApplication()
        context.deleteDatabase("evolute_telemetry_pro.sqlite")

        val db = SnapshotDb.get(context)
        try {
            (0..3).forEach { km ->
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

            assertEquals(4L, db.count())
            SnapshotDb.resetForTests()

            // SQLiteOpenHelper reopens the same on-disk database, as it does
            // when the application process is recreated.
            val reopened = SnapshotDb.get(context)
            assertEquals(4L, reopened.count())

            val latest = reopened.latest()
            assertNotNull(latest)
            assertEquals(97.0, latest!!.soc, 0.001)
            assertEquals(3.0, latest.odometer, 0.001)
            assertEquals("12.3", latest.sensors["12VBatteryVoltage"])

            val history = reopened.batteryHistory()
            assertEquals(4, history.size)
            assertEquals(0.0, history.first().odometer, 0.001)
            assertEquals(3.0, history.last().odometer, 0.001)
            assertEquals(12.0, org.json.JSONObject(history.first().sensorsJson)
                .getDouble("12VBatteryVoltage"), 0.001)

            val estimator = RangeEstimator()
            // The database test inserts snapshots milliseconds apart. Replay
            // their persisted values on a realistic synthetic one-minute cadence
            // so the shared 180 km/h odometer validator is tested, not wall-clock jitter.
            reopened.recentSamples().forEachIndexed { index, sample ->
                estimator.add(sample.copy(capturedAtMillis = index * 60_000L + 1L))
            }
            val estimate = estimator.estimate(97.0, latest.stockRange)
            assertNotNull(estimate)
            assertEquals(RangeEstimator.Source.CORE_RANGE_ESTIMATOR_3_SOC_CHANGES, estimate!!.source)
            assertEquals(97.0, estimate.rangeKm, 0.001)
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


    @Test
    fun activeTripAndChargingSessionRecoverAfterDatabaseReopen() {
        val context = RuntimeEnvironment.getApplication()
        SnapshotDb.resetForTests()
        context.deleteDatabase("evolute_telemetry_pro.sqlite")
        val db = SnapshotDb.get(context)
        val trip = com.evolute.core.contracts.TripRecord(
            tripId = "trip-recovery",
            startedAtUtc = java.time.Instant.parse("2026-12-09T10:00:00Z"),
            endedAtUtc = null,
            startOdometerKm = 123.4,
            endOdometerKm = null,
            startSocPercent = 78.0,
            endSocPercent = null,
            status = "ACTIVE"
        )
        val charging = com.evolute.core.contracts.ChargingSessionRecord(
            sessionId = "charging-recovery",
            cableConnectedAtUtc = java.time.Instant.parse("2026-12-09T11:00:00Z"),
            cableDisconnectedAtUtc = null,
            firstEnergyAtUtc = java.time.Instant.parse("2026-12-09T11:03:00Z"),
            lastEnergyAtUtc = java.time.Instant.parse("2026-12-09T11:20:00Z"),
            status = "ENERGY_ACTIVE"
        )
        try {
            db.saveTrip(trip)
            db.saveChargingSession(charging)
            SnapshotDb.resetForTests()

            val reopened = SnapshotDb.get(context)
            assertEquals(trip, reopened.loadActiveTrip())
            assertEquals(charging, reopened.loadActiveChargingSession())
            assertEquals(trip, com.evolute.core.trips.charging.TripLifecycleTracker(reopened).current())
            assertEquals(charging, com.evolute.core.trips.charging.ChargingSessionTracker(reopened).current())
        } finally {
            SnapshotDb.resetForTests()
            context.deleteDatabase("evolute_telemetry_pro.sqlite")
        }
    }


    @Test
    fun operationRegistryStateAndVersionRecoverAfterDatabaseReopen() {
        val context = RuntimeEnvironment.getApplication()
        SnapshotDb.resetForTests()
        context.deleteDatabase("evolute_telemetry_pro.sqlite")
        val db = SnapshotDb.get(context)
        try {
            val definition = com.evolute.core.contracts.OperationDefinition(
                operationType = "ANALYTICS_REFRESH",
                definitionVersion = "1.0",
                ownerComponentId = "core-analytics",
                idempotencyPolicy = com.evolute.core.contracts.IdempotencyPolicy.NATURALLY_IDEMPOTENT,
                safetyClass = com.evolute.core.contracts.SafetyClass.STANDARD
            )
            val registry = com.evolute.core.operations.OperationRegistry(repository = db)
            val registered = registry.register(definition, "test", "core", "input-digest")
                as com.evolute.core.contracts.CoreResult.Success
            val operationId = registered.value.operationId
            val validating = registry.transition(operationId, 0, com.evolute.core.contracts.OperationState.VALIDATING)
                as com.evolute.core.contracts.CoreResult.Success
            assertEquals(1L, validating.value.stateVersion)

            SnapshotDb.resetForTests()
            val reopened = SnapshotDb.get(context)
            val recovered = com.evolute.core.operations.OperationRegistry(repository = reopened)
            val state = recovered.get(operationId)
            assertNotNull(state)
            assertEquals(com.evolute.core.contracts.OperationState.VALIDATING, state!!.state)
            assertEquals(1L, state.stateVersion)

            val authorized = recovered.transition(
                operationId, 1, com.evolute.core.contracts.OperationState.AUTHORIZED
            )
            assertTrue(authorized is com.evolute.core.contracts.CoreResult.Success)
            assertEquals(2L, recovered.get(operationId)!!.stateVersion)
            assertEquals("Every durable operation version must have an audit event", 3,
                reopened.recordsForOperation(operationId).size)
            assertTrue(reopened.verifyAuditIntegrity())
        } finally {
            SnapshotDb.resetForTests()
            context.deleteDatabase("evolute_telemetry_pro.sqlite")
        }
    }


    @Test
    fun operationPersistenceFailsClosedWhenAuditChainIsCorrupt() {
        val context = RuntimeEnvironment.getApplication()
        SnapshotDb.resetForTests()
        context.deleteDatabase("evolute_telemetry_pro.sqlite")
        val db = SnapshotDb.get(context)
        try {
            val seed = com.evolute.core.contracts.AuditRecord(
                auditId = "audit-seed",
                operationId = "prior-operation",
                action = "SEED",
                actorId = "test",
                occurredAtUtc = java.time.Instant.parse("2026-12-10T00:00:00Z"),
                outcome = "SUCCESS",
                details = emptyMap()
            )
            assertTrue(db.append(seed) is com.evolute.core.contracts.CoreResult.Success)
            db.writableDatabase.execSQL("DROP TRIGGER trg_audit_no_update")
            db.writableDatabase.execSQL("UPDATE audit_records SET record_digest='tampered' WHERE audit_id='audit-seed'")
            assertTrue(!db.verifyAuditIntegrity())

            val definition = com.evolute.core.contracts.OperationDefinition(
                operationType = "ANALYTICS_REFRESH",
                definitionVersion = "1.0",
                ownerComponentId = "core-analytics",
                idempotencyPolicy = com.evolute.core.contracts.IdempotencyPolicy.NATURALLY_IDEMPOTENT,
                safetyClass = com.evolute.core.contracts.SafetyClass.STANDARD
            )
            val registry = com.evolute.core.operations.OperationRegistry(repository = db)
            val result = registry.register(definition, "test", "core", "input-digest")
            assertTrue("An operation must not persist without a valid audit chain",
                result is com.evolute.core.contracts.CoreResult.Rejected)
            assertTrue(db.loadOperations().isEmpty())
            assertTrue(!db.verifyAuditIntegrity())
        } finally {
            SnapshotDb.resetForTests()
            context.deleteDatabase("evolute_telemetry_pro.sqlite")
        }
    }

    @Test
    fun auditTrailIsDurableAppendOnlyAndIntegrityChecked() {
        val context = RuntimeEnvironment.getApplication()
        SnapshotDb.resetForTests()
        context.deleteDatabase("evolute_telemetry_pro.sqlite")
        val db = SnapshotDb.get(context)
        val audit = com.evolute.core.contracts.AuditRecord(
            auditId = "audit-recovery",
            operationId = "operation-1",
            action = "ANALYSIS_COMPLETED",
            actorId = "core-analytics",
            occurredAtUtc = java.time.Instant.parse("2026-12-09T12:00:00Z"),
            outcome = "SUCCESS",
            details = mapOf("metric" to "range", "version" to "3")
        )
        try {
            assertTrue(db.append(audit) is com.evolute.core.contracts.CoreResult.Success)
            assertTrue(db.verifyAuditIntegrity())
            SnapshotDb.resetForTests()

            val reopened = SnapshotDb.get(context)
            assertEquals(listOf(audit), reopened.recordsForOperation("operation-1"))
            assertTrue(reopened.verifyAuditIntegrity())
            assertTrue(reopened.append(audit) is com.evolute.core.contracts.CoreResult.Rejected)
            assertTrue(
                runCatching {
                    reopened.writableDatabase.execSQL(
                        "UPDATE audit_records SET outcome='TAMPERED' WHERE audit_id='audit-recovery'"
                    )
                }.isFailure
            )
            assertTrue(reopened.verifyAuditIntegrity())
        } finally {
            SnapshotDb.resetForTests()
            context.deleteDatabase("evolute_telemetry_pro.sqlite")
        }
    }


    @Test
    fun configurationSnapshotPersistsAndCompareAndSetSurvivesRestart() {
        val context = RuntimeEnvironment.getApplication()
        SnapshotDb.resetForTests()
        context.deleteDatabase("evolute_telemetry_pro.sqlite")
        val db = SnapshotDb.get(context)
        val now = java.time.Instant.parse("2026-12-09T13:00:00Z")
        val snapshot = com.evolute.core.contracts.ConfigurationSnapshot(
            configurationId = "core",
            schemaVersion = "1",
            version = 1,
            values = mapOf("polling" to "adaptive", "units" to "metric"),
            digest = "config-digest",
            createdAtUtc = now,
            updatedAtUtc = now
        )
        try {
            assertTrue(db.replace(0, snapshot) is com.evolute.core.contracts.CoreResult.Success)
            SnapshotDb.resetForTests()

            val reopened = SnapshotDb.get(context)
            val restored = reopened.current("core")
            assertNotNull(restored)
            assertEquals(1L, restored!!.version)
            assertEquals(snapshot.values, restored.values)
            assertEquals("config-digest", restored.digest)
            assertTrue(reopened.replace(0, snapshot) is com.evolute.core.contracts.CoreResult.Rejected)
        } finally {
            SnapshotDb.resetForTests()
            context.deleteDatabase("evolute_telemetry_pro.sqlite")
        }
    }


    @Test
    fun schemaV6MigratesTripOdometerToNullableAndPersistsMissingEvidence() {
        val context = RuntimeEnvironment.getApplication()
        SnapshotDb.resetForTests()
        context.deleteDatabase("evolute_telemetry_pro.sqlite")
        val file = context.getDatabasePath("evolute_telemetry_pro.sqlite")
        file.parentFile?.mkdirs()
        val legacy = SQLiteDatabase.openOrCreateDatabase(file, null)
        legacy.execSQL("""CREATE TABLE trip_records(
            trip_id TEXT PRIMARY KEY NOT NULL,
            started_at_utc TEXT NOT NULL,
            ended_at_utc TEXT,
            start_odometer_km REAL NOT NULL,
            end_odometer_km REAL,
            start_soc_percent REAL,
            end_soc_percent REAL,
            status TEXT NOT NULL
        )""")
        legacy.execSQL("CREATE INDEX idx_trip_records_started ON trip_records(started_at_utc)")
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
        legacy.execSQL("""INSERT INTO trip_records VALUES(
            'legacy-trip','2026-12-09T10:00:00Z',NULL,123.4,NULL,80.0,NULL,'ACTIVE'
        )""")
        legacy.version = 6
        legacy.close()

        try {
            val migrated = SnapshotDb.get(context)
            val oldRecord = migrated.loadActiveTrip()
            assertNotNull(oldRecord)
            assertEquals(123.4, oldRecord!!.startOdometerKm!!, 0.001)
            val migratedRawAt = Instant.parse("2026-12-10T07:00:00.100Z")
            val migratedRaw = RawObservation(
                observationId = "post-migration-raw",
                sourceId = "evaassist",
                schemaVersion = "1",
                measuredAtUtc = migratedRawAt,
                capturedAtUtc = migratedRawAt,
                storedAtUtc = migratedRawAt,
                values = emptyMap(),
                payloadDigest = "post-migration-digest",
                payloadJson = "{}"
            )
            assertTrue(migrated.append(migratedRaw) is com.evolute.core.contracts.CoreResult.Success)
            assertTrue(migrated.isLatestRawObservation("post-migration-raw"))

            val noOdometer = com.evolute.core.contracts.TripRecord(
                tripId = "state-only-trip",
                startedAtUtc = java.time.Instant.parse("2026-12-09T11:00:00Z"),
                endedAtUtc = null,
                startOdometerKm = null,
                endOdometerKm = null,
                startSocPercent = null,
                endSocPercent = null,
                status = "ACTIVE"
            )
            migrated.saveTrip(noOdometer)
            migrated.saveChargingSession(
                com.evolute.core.contracts.ChargingSessionRecord(
                    "migrated-charge",
                    java.time.Instant.parse("2026-12-09T12:00:00Z"),
                    java.time.Instant.parse("2026-12-09T13:00:00Z"),
                    java.time.Instant.parse("2026-12-09T12:10:00Z"),
                    java.time.Instant.parse("2026-12-09T12:50:00Z"),
                    "COMPLETED",
                    27.5,
                    31.0
                )
            )
            SnapshotDb.resetForTests()

            val reopened = SnapshotDb.get(context)
            assertNull(reopened.loadTrips().single { it.tripId == "state-only-trip" }.startOdometerKm)
            val migratedCharge = reopened.loadChargingSessions().single()
            assertEquals(27.5, migratedCharge.batteryTemperatureBeforeC!!, 0.001)
            assertEquals(31.0, migratedCharge.batteryTemperatureAfterC!!, 0.001)
        } finally {
            SnapshotDb.resetForTests()
            context.deleteDatabase("evolute_telemetry_pro.sqlite")
        }
    }


    @Test
    fun qualityAssessmentSurvivesReopenAndIsBoundToLatestNormalizedObservation() {
        val context = RuntimeEnvironment.getApplication()
        SnapshotDb.resetForTests()
        context.deleteDatabase("evolute_telemetry_pro.sqlite")
        val db = SnapshotDb.get(context)
        try {
            val capturedAt = Instant.parse("2026-12-10T08:00:00Z")
            db.insert(
                TelemetrySnapshot(82.0, 300.0, 220.0, true, true, capturedAt.toString(), emptyMap()),
                observationId = "quality-observation-1",
                capturedAtMs = capturedAt.toEpochMilli()
            )
            val assessment = DataQualityAssessment(
                observationId = "quality-observation-1",
                status = DataQualityStatus.VALID,
                assessedAtUtc = capturedAt.plusSeconds(1),
                reasons = setOf("test"),
                fieldStatuses = mapOf(
                    "soc" to DataQualityStatus.VALID,
                    "odometer" to DataQualityStatus.SUSPECT
                )
            )
            assertTrue(db.saveQualityAssessment(assessment) is com.evolute.core.contracts.CoreResult.Success)
            SnapshotDb.resetForTests()

            val reopened = SnapshotDb.get(context)
            val restored = reopened.qualityAssessmentForLatestSample()
            assertNotNull(restored)
            assertEquals(assessment.observationId, restored!!.observationId)
            assertEquals(DataQualityStatus.VALID, restored.status)
            assertEquals(DataQualityStatus.VALID, restored.fieldStatuses["soc"])
            assertEquals(DataQualityStatus.SUSPECT, restored.fieldStatuses["odometer"])
            assertEquals(setOf("test"), restored.reasons)
        } finally {
            SnapshotDb.resetForTests()
            context.deleteDatabase("evolute_telemetry_pro.sqlite")
        }
    }


    @Test
    fun outOfOrderRawObservationCannotBecomeLiveStateWatermark() {
        val context = RuntimeEnvironment.getApplication()
        SnapshotDb.resetForTests()
        context.deleteDatabase("evolute_telemetry_pro.sqlite")
        val db = SnapshotDb.get(context)
        try {
            val newerAt = Instant.parse("2026-12-10T08:10:00.000100Z")
            val olderAt = Instant.parse("2026-12-10T08:10:00Z")
            fun raw(id: String, at: Instant) = RawObservation(
                observationId = id,
                sourceId = "evaassist-vehicle",
                schemaVersion = "1",
                measuredAtUtc = at,
                capturedAtUtc = at,
                storedAtUtc = at,
                values = emptyMap(),
                payloadDigest = "digest-$id",
                payloadJson = "{}"
            )

            assertTrue(db.append(raw("newer", newerAt)) is com.evolute.core.contracts.CoreResult.Success)
            assertTrue(db.isLatestRawObservation("newer"))
            assertTrue(db.append(raw("older", olderAt)) is com.evolute.core.contracts.CoreResult.Success)
            assertFalse(db.isLatestRawObservation("older"))
            assertTrue(db.isLatestRawObservation("newer"))
            assertEquals("newer", db.latest("evaassist-vehicle")?.observationId)
            assertFalse(db.isLatestRawObservation("unknown"))
        } finally {
            SnapshotDb.resetForTests()
            context.deleteDatabase("evolute_telemetry_pro.sqlite")
        }
    }



    @Test
    fun rawRepositoryLatestUsesCaptureMillisNotVariablePrecisionIsoText() {
        val context = RuntimeEnvironment.getApplication()
        SnapshotDb.resetForTests()
        context.deleteDatabase("evolute_telemetry_pro.sqlite")
        val db = SnapshotDb.get(context)
        try {
            fun raw(id: String, at: Instant) = RawObservation(
                observationId = id,
                sourceId = "evaassist-vehicle",
                schemaVersion = "1",
                measuredAtUtc = at,
                capturedAtUtc = at,
                storedAtUtc = at,
                values = emptyMap(),
                payloadDigest = "digest-$id",
                payloadJson = "{}"
            )
            val wholeSecond = Instant.parse("2026-12-10T08:10:00Z")
            val laterFraction = Instant.parse("2026-12-10T08:10:00.900Z")

            assertTrue(db.append(raw("whole-second", wholeSecond)) is com.evolute.core.contracts.CoreResult.Success)
            assertTrue(db.append(raw("later-fraction", laterFraction)) is com.evolute.core.contracts.CoreResult.Success)

            assertEquals("later-fraction", db.latest("evaassist-vehicle")?.observationId)
        } finally {
            SnapshotDb.resetForTests()
            context.deleteDatabase("evolute_telemetry_pro.sqlite")
        }
    }

    @Test
    fun latestNormalizedSnapshotUsesCaptureTimeNotInsertOrder() {
        val context = RuntimeEnvironment.getApplication()
        SnapshotDb.resetForTests()
        context.deleteDatabase("evolute_telemetry_pro.sqlite")
        val db = SnapshotDb.get(context)
        try {
            db.insert(
                TelemetrySnapshot(80.0, 300.0, 210.0, true, true, null, emptyMap()),
                charging = true,
                capturedAtMs = 2_000L
            )
            db.insert(
                TelemetrySnapshot(75.0, 299.0, 205.0, true, false, null, emptyMap()),
                charging = false,
                capturedAtMs = 1_000L
            )

            val latest = db.latest()
            assertNotNull(latest)
            assertEquals(80.0, latest!!.soc, 0.001)
            assertEquals(300.0, latest.odometer, 0.001)
            assertEquals(2_000L, db.latestCapturedAtMs())
        } finally {
            SnapshotDb.resetForTests()
            context.deleteDatabase("evolute_telemetry_pro.sqlite")
        }
    }



    @Test
    fun normalizedSnapshotInsertIsAtomicAndIdempotentByObservationId() {
        val context = RuntimeEnvironment.getApplication()
        SnapshotDb.resetForTests()
        context.deleteDatabase("evolute_telemetry_pro.sqlite")
        val db = SnapshotDb.get(context)
        try {
            val first = TelemetrySnapshot(82.0, 300.0, 220.0, true, true, null, emptyMap())
            val duplicate = TelemetrySnapshot(10.0, 999.0, 20.0, false, false, null, emptyMap())

            assertTrue(db.insertIfAbsent(first, false, "same-observation", 2_000L))
            assertFalse(db.insertIfAbsent(duplicate, true, "same-observation", 3_000L))

            val stored = db.latest()
            assertNotNull(stored)
            assertEquals(82.0, stored!!.soc, 0.001)
            assertEquals(300.0, stored.odometer, 0.001)
            assertEquals(2_000L, db.latestCapturedAtMs())
            assertEquals(1L, db.count())
        } finally {
            SnapshotDb.resetForTests()
            context.deleteDatabase("evolute_telemetry_pro.sqlite")
        }
    }


    @Test
    fun updateInstallStateAndAuditSurviveProcessDatabaseReopen() {
        val context = RuntimeEnvironment.getApplication()
        SnapshotDb.resetForTests()
        context.deleteDatabase("evolute_telemetry_pro.sqlite")
        val digest = "a".repeat(64)
        try {
            var db = SnapshotDb.get(context)
            assertTrue(db.saveUpdateInstallState("0.4.3", digest, "APPLYING"))
            assertEquals("APPLYING", db.updateInstallState("0.4.3")?.state)
            SnapshotDb.resetForTests()

            db = SnapshotDb.get(context)
            val restored = db.updateInstallState("0.4.3")
            assertNotNull(restored)
            assertEquals(digest, restored!!.packageDigest)
            assertEquals("APPLYING", restored.state)

            assertTrue(db.saveUpdateInstallState("0.4.3", digest, "APPLIED"))
            assertEquals("APPLIED", db.updateInstallState("0.4.3")?.state)
            assertFalse(db.saveUpdateInstallState("0.4.3", digest, "APPLIED"))
            assertTrue(db.verifyAuditIntegrity())
        } finally {
            SnapshotDb.resetForTests()
            context.deleteDatabase("evolute_telemetry_pro.sqlite")
        }
    }

    @Test
    fun qualityAssessmentPersistenceFailureIsRejected() {
        val context = RuntimeEnvironment.getApplication()
        SnapshotDb.resetForTests()
        context.deleteDatabase("evolute_telemetry_pro.sqlite")
        val db = SnapshotDb.get(context)
        try {
            db.writableDatabase.execSQL("DROP TABLE quality_assessments")
            val captured = Instant.parse("2026-12-10T09:00:00Z")
            val assessment = DataQualityAssessment(
                observationId = "quality-write-failure",
                status = DataQualityStatus.VALID,
                assessedAtUtc = captured,
                reasons = emptySet(),
                fieldStatuses = mapOf("soc" to DataQualityStatus.VALID)
            )
            assertTrue(
                "A failed SQLite insert must not be reported as a successful durable assessment",
                db.saveQualityAssessment(assessment) is com.evolute.core.contracts.CoreResult.Rejected
            )
        } finally {
            SnapshotDb.resetForTests()
            context.deleteDatabase("evolute_telemetry_pro.sqlite")
        }
    }

}
