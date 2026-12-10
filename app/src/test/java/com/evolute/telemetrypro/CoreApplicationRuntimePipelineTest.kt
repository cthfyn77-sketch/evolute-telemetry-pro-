package com.evolute.telemetrypro

import android.content.Context
import com.evolute.core.collection.TelemetrySource
import com.evolute.core.contracts.CoreResult
import com.evolute.core.contracts.DataQualityStatus
import com.evolute.core.contracts.RawObservation
import com.evolute.core.contracts.PresentationStatus
import com.evolute.telemetrypro.data.SnapshotDb
import com.evolute.telemetrypro.data.VehicleStatusResolver
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.Instant
import java.util.ArrayDeque

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CoreApplicationRuntimePipelineTest {
    private lateinit var context: Context

    private class QueueSource(observations: List<RawObservation>) : TelemetrySource {
        private val queue = ArrayDeque(observations)
        private val last = observations.last()
        override fun read(): RawObservation = if (queue.isEmpty()) last else queue.removeFirst()
    }

    @Before fun setUp() {
        context = RuntimeEnvironment.getApplication()
        SnapshotDb.resetForTests()
        context.deleteDatabase("evolute_telemetry_pro.sqlite")
    }

    @After fun tearDown() {
        SnapshotDb.resetForTests()
        context.deleteDatabase("evolute_telemetry_pro.sqlite")
    }

    private fun observation(
        id: String,
        at: String,
        soc: String = "",
        odometer: String = "",
        ignitionOn: Boolean,
        parked: Boolean,
        cableInserted: Boolean,
        batteryTemp: String = ""
    ) = RawObservation(
        observationId = id,
        sourceId = "test-vehicle",
        schemaVersion = "test-v1",
        measuredAtUtc = Instant.parse(at),
        capturedAtUtc = Instant.parse(at),
        storedAtUtc = Instant.parse(at),
        values = mapOf(
            "soc" to soc,
            "odometer" to odometer,
            "stock_range" to "220",
            "online" to "true",
            "ready" to "",
            "updated_at" to at
        ),
        payloadDigest = "digest-$id",
        payloadJson = """{"sensors":{
            "isIgnitionOn":$ignitionOn,
            "isParkedOn":$parked,
            "isChargingGunInserted":$cableInserted,
            "batteryTemp":"$batteryTemp"
        }}"""
    )


    @Test fun lifecycleAndCableStateProcessEvenWhenSocAndOdometerAreUnavailable() {
        val start = observation(
            "state-start", "2026-12-09T10:00:00Z",
            ignitionOn = true, parked = false, cableInserted = true
        )
        val stop = observation(
            "state-stop", "2026-12-09T10:10:00Z",
            ignitionOn = false, parked = true, cableInserted = false
        )
        val runtime = CoreApplicationRuntime(context, QueueSource(listOf(start, start, stop)))

        val started = runtime.collectAndProcessOnce()
        assertTrue(started.result is CoreResult.Success)
        assertEquals(DataQualityStatus.SUSPECT, (started.result as CoreResult.Success).value.quality.status)
        assertEquals(null, started.snapshot)
        assertTrue(started.stateSignalsProcessed)
        assertFalse(started.snapshotInserted)
        assertNotNull(runtime.trips.current())
        assertNull(runtime.trips.current()!!.startOdometerKm)
        assertNotNull(runtime.chargingSessions.current())

        val duplicateStart = runtime.collectAndProcessOnce()
        assertTrue((duplicateStart.result as CoreResult.Success).value.duplicate)
        assertEquals(1, runtime.snapshotDb.loadTrips().size)
        assertNotNull(runtime.chargingSessions.current())

        val stopped = runtime.collectAndProcessOnce()
        assertTrue(stopped.result is CoreResult.Success)
        assertEquals(null, stopped.snapshot)
        assertNull(runtime.trips.current())
        assertNull(runtime.chargingSessions.current())
        val trip = runtime.snapshotDb.loadTrips().single()
        assertEquals("COMPLETED", trip.status)
        assertNull(trip.startOdometerKm)
        assertNull(trip.endOdometerKm)
        assertEquals(0L, runtime.snapshotDb.count())
        val journal = runtime.tripHistoryReport()
        assertEquals(1, journal.trips.size)
        assertTrue(journal.trips.single().completed)
        assertFalse(journal.trips.single().distanceAvailable)
        assertEquals(0.0, journal.trips.single().distanceKm, 0.001)
        assertEquals(Instant.parse("2026-12-09T10:00:00Z").toEpochMilli(), journal.trips.single().startedAtMs)
    }


    @Test
    fun rawObservationSurvivesProcessRecreationEvenWhenNormalizationIsUnavailable() {
        val raw = observation(
            "raw-durable-1", "2026-12-10T09:00:00Z",
            ignitionOn = true, parked = false, cableInserted = false
        )
        val firstRuntime = CoreApplicationRuntime(context, QueueSource(listOf(raw)))

        val outcome = firstRuntime.collectAndProcessOnce()
        assertTrue(outcome.result is CoreResult.Success)
        assertNull(outcome.snapshot)
        assertFalse(outcome.snapshotInserted)

        val stored = firstRuntime.snapshotDb.find(raw.observationId)
        assertNotNull(stored)
        assertEquals(raw.payloadDigest, stored!!.payloadDigest)
        assertEquals(raw.payloadJson, stored.payloadJson)
        assertEquals(raw.values, stored.values)

        SnapshotDb.resetForTests()
        val restoredRuntime = CoreApplicationRuntime(context)
        val restored = restoredRuntime.snapshotDb.find(raw.observationId)

        assertNotNull(restored)
        assertEquals(raw.payloadDigest, restored!!.payloadDigest)
        assertEquals(raw.payloadJson, restored.payloadJson)
        assertEquals(raw.values, restored.values)
        assertEquals(raw.capturedAtUtc, restored.capturedAtUtc)
    }

    @Test
    fun rawObservationIdCannotBeReusedWithDifferentPayloadDigest() {
        val raw = observation(
            "raw-integrity-1", "2026-12-10T09:10:00Z",
            soc = "82", odometer = "100",
            ignitionOn = true, parked = false, cableInserted = false
        )
        val runtime = CoreApplicationRuntime(context, QueueSource(listOf(raw)))
        assertTrue(runtime.collectAndProcessOnce().result is CoreResult.Success)

        val conflict = raw.copy(payloadDigest = "different-digest", payloadJson = """{"tampered":true}""")
        val result = runtime.snapshotDb.append(conflict)

        assertTrue(result is CoreResult.Rejected)
        assertEquals(
            com.evolute.core.contracts.CoreErrorCode.INTEGRITY_ERROR,
            (result as CoreResult.Rejected).error.code
        )
        assertEquals(raw.payloadJson, runtime.snapshotDb.find(raw.observationId)!!.payloadJson)
    }

    @Test fun normalizedSnapshotsArePersistedOnceAcrossDuplicateRawObservations() {
        val sample = observation(
            "sample-1", "2026-12-09T11:00:00Z",
            soc = "82", odometer = "150.5",
            ignitionOn = true, parked = false, cableInserted = false
        )
        val runtime = CoreApplicationRuntime(context, QueueSource(listOf(sample, sample)))

        val first = runtime.collectAndProcessOnce()
        assertTrue(first.result is CoreResult.Success)
        assertEquals(DataQualityStatus.VALID, (first.result as CoreResult.Success).value.quality.status)
        assertNotNull(first.snapshot)
        assertTrue(first.snapshotInserted)
        assertEquals(1L, runtime.snapshotDb.count())

        val duplicate = runtime.collectAndProcessOnce()
        assertTrue(duplicate.result is CoreResult.Success)
        assertTrue((duplicate.result as CoreResult.Success).value.duplicate)
        assertNotNull(duplicate.snapshot)
        assertFalse(duplicate.snapshotInserted)
        assertEquals(1L, runtime.snapshotDb.count())
        assertEquals(82.0, runtime.snapshotDb.latest()!!.soc, 0.001)
        assertEquals(150.5, runtime.snapshotDb.latest()!!.odometer, 0.001)
        assertEquals(150.5, runtime.trips.current()!!.endOdometerKm!!, 0.001)
        assertEquals(82.0, runtime.trips.current()!!.endSocPercent!!, 0.001)
        assertEquals(1, runtime.tripHistoryReport().trips.size)
    }

    @Test fun stateDrivenTripUsesSocForEnergyButNeverInventsDistance() {
        val start = observation(
            "energy-start", "2026-12-09T12:00:00Z",
            soc = "80", ignitionOn = true, parked = false, cableInserted = false
        )
        val stop = observation(
            "energy-stop", "2026-12-09T12:30:00Z",
            soc = "78", ignitionOn = false, parked = true, cableInserted = false
        )
        val runtime = CoreApplicationRuntime(context, QueueSource(listOf(start, stop)))
        runtime.collectAndProcessOnce()
        runtime.collectAndProcessOnce()

        val trip = runtime.tripHistoryReport().trips.single()
        assertTrue(trip.completed)
        assertFalse(trip.distanceAvailable)
        assertEquals(1.04, trip.energyConsumedKwh!!, 0.001)
    }


    @Test fun operationsAuditAndConfigurationSurviveDatabaseReopen() {
        val runtime = CoreApplicationRuntime(context)
        val definition = com.evolute.core.contracts.OperationDefinition(
            operationType = "ANALYTICS_EXPORT",
            definitionVersion = "1",
            ownerComponentId = "core-analytics",
            idempotencyPolicy = com.evolute.core.contracts.IdempotencyPolicy.NATURALLY_IDEMPOTENT,
            safetyClass = com.evolute.core.contracts.SafetyClass.STANDARD
        )
        val registered = runtime.operations.register(definition, "local-user", "core-test", "input-digest")
            as CoreResult.Success
        val operation = registered.value
        val transitioned = runtime.operations.transition(
            operation.operationId, 0, com.evolute.core.contracts.OperationState.VALIDATING
        ) as CoreResult.Success
        assertEquals(1L, transitioned.value.stateVersion)
        val versionGap = runCatching {
            runtime.snapshotDb.saveOperation(
                transitioned.value.copy(
                    state = com.evolute.core.contracts.OperationState.SUCCEEDED,
                    stateVersion = 3
                )
            )
        }.exceptionOrNull()
        assertTrue(versionGap is IllegalStateException)

        val audit = com.evolute.core.contracts.AuditRecord(
            auditId = "audit-reopen",
            operationId = operation.operationId,
            action = "VALIDATE",
            actorId = "local-user",
            occurredAtUtc = Instant.parse("2026-12-09T13:00:00Z"),
            outcome = "STARTED",
            details = mapOf("source" to "test")
        )
        assertTrue(runtime.auditTrail.append(audit) is CoreResult.Success)

        val configuration = com.evolute.core.contracts.ConfigurationSnapshot(
            configurationId = "core-test",
            schemaVersion = "1",
            version = 1,
            values = mapOf("polling" to "adaptive"),
            digest = "configuration-digest",
            createdAtUtc = Instant.parse("2026-12-09T13:00:00Z"),
            updatedAtUtc = Instant.parse("2026-12-09T13:00:00Z")
        )
        assertTrue(runtime.configuration.replace(0, configuration) is CoreResult.Success)

        SnapshotDb.resetForTests()
        val restored = CoreApplicationRuntime(context)
        val restoredOperation = restored.operations.get(operation.operationId)
        assertEquals(com.evolute.core.contracts.OperationState.VALIDATING, restoredOperation!!.state)
        assertEquals(1L, restoredOperation.stateVersion)
        val appendOnlyHistory = runCatching {
            restored.snapshotDb.writableDatabase.execSQL(
                "UPDATE operation_transitions SET state='FAILED' WHERE operation_id=? AND state_version=1",
                arrayOf(operation.operationId)
            )
        }.isFailure
        assertTrue(appendOnlyHistory)
        assertEquals(
            listOf(
                com.evolute.core.contracts.OperationState.REGISTERED,
                com.evolute.core.contracts.OperationState.VALIDATING
            ),
            restored.snapshotDb.loadOperationTransitions(operation.operationId).map { it.state }
        )
        val restoredAuditRecords = restored.auditTrail.recordsForOperation(operation.operationId)
        assertTrue(restoredAuditRecords.contains(audit))
        assertEquals(
            listOf("OPERATION_REGISTERED", "OPERATION_STATE_CHANGED", "VALIDATE"),
            restoredAuditRecords.map { it.action }
        )
        assertTrue(restored.snapshotDb.verifyAuditIntegrity())
        assertEquals(1L, restored.configuration.current("core-test")!!.version)
        assertEquals("adaptive", restored.configuration.current("core-test")!!.values["polling"])
    }


    @Test fun activeTripAndCableSessionRecoverAfterProcessRecreation() {
        val start = observation(
            "restart-start", "2026-12-09T15:00:00Z",
            soc = "80", odometer = "120.0",
            ignitionOn = true, parked = false, cableInserted = true
        )
        val firstRuntime = CoreApplicationRuntime(context, QueueSource(listOf(start)))
        firstRuntime.collectAndProcessOnce()
        val tripId = firstRuntime.trips.current()!!.tripId
        val sessionId = firstRuntime.chargingSessions.current()!!.sessionId

        // Closing and reopening SQLite simulates process death without deleting app data.
        SnapshotDb.resetForTests()
        val resumed = observation(
            "restart-resumed", "2026-12-09T15:10:00Z",
            soc = "79", odometer = "121.5",
            ignitionOn = true, parked = false, cableInserted = true
        )
        val stop = observation(
            "restart-stop", "2026-12-09T15:20:00Z",
            soc = "78", odometer = "122.0",
            ignitionOn = false, parked = true, cableInserted = false
        )
        val restoredRuntime = CoreApplicationRuntime(context, QueueSource(listOf(resumed, stop)))
        assertEquals(tripId, restoredRuntime.trips.current()!!.tripId)
        assertEquals(sessionId, restoredRuntime.chargingSessions.current()!!.sessionId)

        restoredRuntime.collectAndProcessOnce()
        assertEquals(121.5, restoredRuntime.trips.current()!!.endOdometerKm!!, 0.001)
        restoredRuntime.collectAndProcessOnce()

        assertNull(restoredRuntime.trips.current())
        assertNull(restoredRuntime.chargingSessions.current())
        assertEquals("COMPLETED", restoredRuntime.snapshotDb.loadTrips().single().status)
        assertEquals("COMPLETED", restoredRuntime.snapshotDb.loadChargingSessions().single().status)
        assertEquals(122.0, restoredRuntime.snapshotDb.loadTrips().single().endOdometerKm!!, 0.001)
    }


    @Test fun interruptedRunningOperationBecomesUnknownAndRequiresReconciliationAfterRestart() {
        val runtime = CoreApplicationRuntime(context)
        val definition = com.evolute.core.contracts.OperationDefinition(
            operationType = "EXTERNAL_READ",
            definitionVersion = "1",
            ownerComponentId = "core-data",
            idempotencyPolicy = com.evolute.core.contracts.IdempotencyPolicy.SAFE_RETRY_AFTER_RECONCILIATION,
            safetyClass = com.evolute.core.contracts.SafetyClass.STANDARD
        )
        val registered = runtime.operations.register(definition, "local-user", "core-test", "digest")
            as CoreResult.Success
        val id = registered.value.operationId
        assertTrue(runtime.operations.transition(id, 0, com.evolute.core.contracts.OperationState.VALIDATING) is CoreResult.Success)
        assertTrue(runtime.operations.transition(id, 1, com.evolute.core.contracts.OperationState.AUTHORIZED) is CoreResult.Success)
        assertTrue(runtime.operations.transition(id, 2, com.evolute.core.contracts.OperationState.PENDING) is CoreResult.Success)
        assertTrue(runtime.operations.transition(id, 3, com.evolute.core.contracts.OperationState.RUNNING) is CoreResult.Success)

        SnapshotDb.resetForTests()
        val restarted = CoreApplicationRuntime(context)
        restarted.start()

        val recovered = restarted.operations.get(id)!!
        assertEquals(com.evolute.core.contracts.OperationState.UNKNOWN, recovered.state)
        assertEquals(5L, recovered.stateVersion)
        assertEquals("PROCESS_RESTART_REQUIRES_RECONCILIATION", recovered.resultCode)
        assertEquals(
            com.evolute.core.contracts.OperationState.UNKNOWN,
            restarted.snapshotDb.loadOperationTransitions(id).last().state
        )
        assertTrue(
            restarted.operations.transition(id, 5, com.evolute.core.contracts.OperationState.RUNNING)
                is CoreResult.Rejected
        )
        assertTrue(
            restarted.operations.transition(id, 5, com.evolute.core.contracts.OperationState.RECONCILING)
                is CoreResult.Success
        )
    }


    @Test fun chargingSessionPersistsTemperatureBeforeAndAtFinalMeasuredEnergyTransfer() {
        val first = observation(
            "temp-charge-1", "2026-12-09T17:00:00Z",
            soc = "80", ignitionOn = false, parked = true, cableInserted = true, batteryTemp = "30.0"
        )
        val second = observation(
            "temp-charge-2", "2026-12-09T17:01:00Z",
            soc = "80.1", ignitionOn = false, parked = true, cableInserted = true, batteryTemp = "31.0"
        )
        val third = observation(
            "temp-charge-3", "2026-12-09T17:02:00Z",
            soc = "80.2", ignitionOn = false, parked = true, cableInserted = true, batteryTemp = "32.0"
        )
        val unplug = observation(
            "temp-charge-4", "2026-12-09T17:03:00Z",
            soc = "80.2", ignitionOn = false, parked = true, cableInserted = false, batteryTemp = "32.0"
        )
        val runtime = CoreApplicationRuntime(context, QueueSource(listOf(first, second, third, unplug)))
        repeat(4) { runtime.collectAndProcessOnce() }

        val session = runtime.snapshotDb.loadChargingSessions().single()
        assertEquals("COMPLETED", session.status)
        assertEquals(Instant.parse("2026-12-09T17:01:00Z"), session.firstEnergyAtUtc)
        assertEquals(Instant.parse("2026-12-09T17:02:00Z"), session.lastEnergyAtUtc)
        assertEquals(30.0, session.batteryTemperatureBeforeC!!, 0.001)
        assertEquals(32.0, session.batteryTemperatureAfterC!!, 0.001)
    }


    @Test
    fun dashboardDistinguishesCableWaitFromMeasuredEnergyTransfer() {
        val first = observation(
            "charge-state-wait", "2026-12-10T18:00:00Z",
            soc = "80.0", odometer = "300.0",
            ignitionOn = false, parked = true, cableInserted = true
        )
        val second = observation(
            "charge-state-active", "2026-12-10T18:01:00Z",
            soc = "80.1", odometer = "300.0",
            ignitionOn = false, parked = true, cableInserted = true
        )
        val runtime = CoreApplicationRuntime(context, QueueSource(listOf(first, second)))

        runtime.collectAndProcessOnce()
        val waiting = runtime.dashboardSnapshot(
            Instant.parse("2026-12-10T18:00:30Z").toEpochMilli()
        )
        assertFalse(waiting.charging)
        assertEquals(VehicleStatusResolver.State.CHARGING_WAIT, waiting.vehicleStatus)

        runtime.collectAndProcessOnce()
        val active = runtime.dashboardSnapshot(
            Instant.parse("2026-12-10T18:01:30Z").toEpochMilli()
        )
        assertTrue(active.charging)
        assertEquals(VehicleStatusResolver.State.CHARGING, active.vehicleStatus)
    }


    @Test fun dashboardSnapshotComposesHomeDataThroughCoreRuntime() {
        val sample = observation(
            "dashboard-core", "2026-12-09T20:00:00Z",
            soc = "82", odometer = "250.0",
            ignitionOn = true, parked = false, cableInserted = false
        )
        val runtime = CoreApplicationRuntime(context, QueueSource(listOf(sample)))
        runtime.collectAndProcessOnce()

        val dashboard = runtime.dashboardSnapshot(Instant.parse("2026-12-09T20:00:30Z").toEpochMilli())

        assertEquals(1L, dashboard.count)
        assertEquals(82.0, dashboard.snapshot!!.soc, 0.001)
        assertEquals(250.0, dashboard.snapshot.odometer, 0.001)
        assertEquals(Instant.parse("2026-12-09T20:00:00Z").toEpochMilli(), dashboard.capturedAtMs)
        assertNotNull(dashboard.rangeEstimate)
        assertFalse(dashboard.charging)
    }


    @Test fun diagnosticExportIsStructuredAndExcludesRawVehiclePayload() {
        val runtime = CoreApplicationRuntime(context)
        val export = org.json.JSONObject(runtime.diagnosticExportJson())

        assertEquals(1, export.getInt("format_version"))
        assertEquals(SnapshotDb.SCHEMA_VERSION, export.getInt("database_schema_version"))
        assertTrue(export.has("active_restrictions"))
        assertTrue(export.has("findings"))
        assertTrue(export.has("collection"))
        assertFalse(export.toString().contains("sensors"))
        assertFalse(export.toString().contains("payloadJson"))
        val restrictions = runtime.start().activeRestrictions
        assertFalse(restrictions.contains("DIAGNOSTICS_EXPORT_PENDING"))
        assertFalse(restrictions.contains("UNIFIED_PRESENTATION_PIPELINE_PENDING"))
        // Database-only restore validates archive digest, schema, SQLite integrity and audit chain;
        // it does not require binding a backup to the Android device identity.
        assertFalse(restrictions.contains("BACKUP_RESTORE_DEVICE_VALIDATION_PENDING"))
        assertFalse(restrictions.contains("SAFETY_TOKEN_SIGNER_KEY_NOT_PROVISIONED"))
        assertFalse(runtime.diagnosticReport().findings.any { it.reasonCode == "SAFETY_TOKEN_SIGNER_KEY_NOT_PROVISIONED" })
    }


    @Test fun authenticationFailureProducesOnePreciseCollectionFinding() {
        context.getSharedPreferences("collection_diagnostics", Context.MODE_PRIVATE).edit().clear().commit()
        val runtime = CoreApplicationRuntime(
            context,
            telemetrySourceOverride = TelemetrySource {
                throw com.evolute.core.collection.CollectionSourceException(
                    com.evolute.core.collection.PollingFailureCategory.AUTHENTICATION,
                    "AUTH_REQUIRED"
                )
            }
        )
        runtime.start()
        val result = runtime.collectAndProcessOnce().result
        assertTrue(result is CoreResult.Failure)
        CollectionDiagnostics.record(context, "Требуется повторная авторизация EvaAssist", false, "AUTH_REQUIRED")

        val findings = runtime.diagnosticReport().findings
        assertEquals(1, findings.count { it.reasonCode == "AUTH_REQUIRED" })
        assertFalse(findings.any { it.reasonCode == "COLLECTION_FAILED" })
    }

    @Test fun analyticsReportsShareOneRevisionUntilNewCollection() {
        val first = observation(
            "analytics-snapshot-1", "2026-12-10T08:00:00Z",
            soc = "82", odometer = "300.0",
            ignitionOn = true, parked = false, cableInserted = false
        )
        val second = observation(
            "analytics-snapshot-2", "2026-12-10T08:01:00Z",
            soc = "81.9", odometer = "300.2",
            ignitionOn = true, parked = false, cableInserted = false
        )
        val runtime = CoreApplicationRuntime(context, QueueSource(listOf(first, second)))
        runtime.collectAndProcessOnce()

        val dashboard = runtime.dashboardSnapshot(
            Instant.parse("2026-12-10T08:00:30Z").toEpochMilli()
        )
        val firstModel = runtime.analyticsSnapshot()
        val firstScreenModels = firstModel.screenModelsAt(Instant.parse("2026-12-10T08:00:30Z").toEpochMilli())
        val firstScreenRevisions = listOf(
            firstScreenModels.dashboard.revision,
            firstScreenModels.battery.revision,
            firstScreenModels.trips.revision,
            firstScreenModels.charging.revision,
            firstScreenModels.analytics.revision,
            firstScreenModels.technical.revision
        )
        assertEquals(firstModel.revision, firstScreenModels.revision)
        assertTrue(firstScreenRevisions.all { it == firstModel.revision })
        assertEquals(1L, firstModel.sampleCount)
        assertEquals(firstModel.sampleCount, dashboard.count)
        assertEquals(VehicleStatusResolver.State.DRIVING, dashboard.vehicleStatus)
        assertEquals(
            dashboard.telemetryGaps,
            runtime.telemetryGapReport(Instant.parse("2026-12-10T08:00:30Z").toEpochMilli())
        )
        assertSame(firstModel.tripConsumption, runtime.tripConsumptionReport())
        assertSame(firstModel.chargingTimeline, runtime.chargingTimeline())
        assertEquals(firstModel.tripHistory, runtime.tripHistoryReport(Instant.parse("2026-12-10T08:00:30Z").toEpochMilli()))
        assertSame(firstModel.chargingHistory, runtime.chargingHistoryReport())
        assertSame(firstModel.drivingEfficiency, runtime.drivingEfficiencyReport())
        assertSame(firstModel.batteryConsumption, runtime.batteryConsumptionReport(Instant.parse("2026-12-10T08:00:30Z").toEpochMilli()))
        assertSame(firstModel.tripBatteryComparison, runtime.tripBatteryComparisonReport())
        assertSame(firstModel.batteryHistory, firstModel.batteryHistoryForPeriod(null))
        assertEquals(firstModel.socSamples, firstModel.socSamplesSince(0L))
        val metricIds = firstModel.metricPresentations.map { it.metricId }.toSet()
        assertTrue(metricIds.containsAll(setOf(
            "vehicle.soc", "vehicle.odometer", "vehicle.oem_range",
            "battery.temperature", "vehicle.outside_temperature"
        )))
        val socMetric = firstModel.metricPresentations.single { it.metricId == "vehicle.soc" }
        assertEquals(82.0, socMetric.value!!, 0.001)
        assertEquals(DataQualityStatus.VALID, socMetric.quality)
        assertEquals(PresentationStatus.AVAILABLE, socMetric.status)
        assertEquals("evolute.metric.v1", socMetric.definitionVersion)
        assertEquals(firstModel.revision, runtime.analyticsSnapshot().revision)
        assertSame(firstModel, runtime.analyticsSnapshot())
        runtime.dashboardSnapshot(
            Instant.parse("2026-12-10T08:00:31Z").toEpochMilli()
        )
        assertSame(firstModel, runtime.analyticsSnapshot())

        runtime.collectAndProcessOnce()
        val secondModel = runtime.analyticsSnapshot()
        val secondScreenModels = secondModel.screenModelsAt()
        assertTrue(listOf(
            secondScreenModels.dashboard.revision,
            secondScreenModels.battery.revision,
            secondScreenModels.trips.revision,
            secondScreenModels.charging.revision,
            secondScreenModels.analytics.revision,
            secondScreenModels.technical.revision
        ).all { it == secondModel.revision })
        assertNotSame(firstModel, secondModel)
        assertTrue(secondModel.revision > firstModel.revision)
        assertEquals(2L, secondModel.sampleCount)
        assertEquals(secondModel.sampleCount, secondModel.dashboard.count)
        assertSame(secondModel.tripHistory, runtime.tripHistoryReport())
        assertSame(secondModel.chargingHistory, runtime.chargingHistoryReport())
        assertSame(secondModel.drivingEfficiency, runtime.drivingEfficiencyReport())
        assertSame(secondModel.batteryConsumption, runtime.batteryConsumptionReport())
        assertSame(secondModel.tripBatteryComparison, runtime.tripBatteryComparisonReport())
        assertSame(secondModel.tripConsumption, runtime.tripConsumptionReport())
        assertSame(secondModel.chargingTimeline, runtime.chargingTimeline())
        assertSame(secondModel, runtime.analyticsSnapshot())
    }


    @Test
    fun outOfOrderTelemetryIsStoredButCannotRewindActiveTripState() {
        val newest = observation(
            "ordered-newest", "2026-12-10T12:10:00Z",
            soc = "80", odometer = "300",
            ignitionOn = true, parked = false, cableInserted = false
        )
        val lateOlder = observation(
            "ordered-older", "2026-12-10T12:05:00Z",
            soc = "79", odometer = "299",
            ignitionOn = false, parked = true, cableInserted = false
        )
        val runtime = CoreApplicationRuntime(context, QueueSource(listOf(newest, lateOlder)))

        val started = runtime.collectAndProcessOnce()
        assertTrue(started.stateSignalsProcessed)
        assertNotNull(runtime.trips.current())
        val stale = runtime.collectAndProcessOnce()

        assertFalse(stale.stateSignalsProcessed)
        assertNotNull(runtime.trips.current())
        assertEquals(2L, runtime.snapshotDb.count())
        assertEquals(80.0, runtime.snapshotDb.latest()!!.soc, 0.001)
        assertEquals(300.0, runtime.snapshotDb.latest()!!.odometer, 0.001)
    }


    @Test
    fun invalidOptionalMetricIsUnavailableEvenWhenRawValueExists() {
        val valid = observation(
            "invalid-range-metric", "2026-12-10T12:20:00Z",
            soc = "82", odometer = "300",
            ignitionOn = true, parked = false, cableInserted = false
        )
        val invalidRange = valid.copy(
            values = valid.values + ("stock_range" to "1200"),
            payloadJson = """{"sensors":{
                "isIgnitionOn":true,"isParkedOn":false,"isChargingGunInserted":false,
                "batteryTemp":"101","outsideTemp":"81"
            }}"""
        )
        val runtime = CoreApplicationRuntime(context, QueueSource(listOf(invalidRange)))

        runtime.collectAndProcessOnce()
        val analytics = runtime.analyticsSnapshot()
        val rangeMetric = analytics.metricPresentations.single { it.metricId == "vehicle.oem_range" }
        val batteryMetric = analytics.metricPresentations.single { it.metricId == "battery.temperature" }
        val outsideMetric = analytics.metricPresentations.single { it.metricId == "vehicle.outside_temperature" }

        assertEquals(1200.0, rangeMetric.value!!, 0.001)
        assertEquals(DataQualityStatus.INVALID, rangeMetric.quality)
        assertEquals(PresentationStatus.UNAVAILABLE, rangeMetric.status)
        assertEquals(DataQualityStatus.INVALID, batteryMetric.quality)
        assertEquals(PresentationStatus.UNAVAILABLE, batteryMetric.status)
        assertEquals(DataQualityStatus.INVALID, outsideMetric.quality)
        assertEquals(PresentationStatus.UNAVAILABLE, outsideMetric.status)
        assertNull(analytics.dashboard.batteryTempC)
        assertNull(analytics.dashboard.outsideTempC)
    }


    @Test
    fun dashboardTilesRetainLastValidReadingsWhenApiMeasurementBecomesStale() {
        val measuredAt = Instant.parse("2026-12-10T10:00:00Z")
        val sample = observation(
            "dashboard-freshness",
            measuredAt.toString(),
            soc = "82",
            odometer = "250.0",
            ignitionOn = true,
            parked = false,
            cableInserted = false,
            batteryTemp = "28.0"
        )
        val runtime = CoreApplicationRuntime(context, QueueSource(listOf(sample)))
        runtime.collectAndProcessOnce()

        val generatedAt = measuredAt.plusSeconds(30).toEpochMilli()
        val analytics = runtime.refreshAnalyticsSnapshot(generatedAt)
        val fresh = analytics.screenModelsAt(generatedAt)
        assertEquals(
            com.evolute.core.contracts.FreshnessStatus.FRESH,
            fresh.dashboard.dashboard.freshnessStatus
        )
        assertEquals(82.0, fresh.dashboard.metricValue("vehicle.soc")!!, 0.001)
        assertEquals(250.0, fresh.dashboard.metricValue("vehicle.odometer")!!, 0.001)

        val staleAt = measuredAt.plusSeconds(181).toEpochMilli()
        val stale = analytics.screenModelsAt(staleAt)
        assertEquals(
            com.evolute.core.contracts.FreshnessStatus.STALE,
            stale.dashboard.dashboard.freshnessStatus
        )
        assertEquals(82.0, stale.dashboard.metricValue("vehicle.soc")!!, 0.001)
        assertEquals(250.0, stale.dashboard.metricValue("vehicle.odometer")!!, 0.001)
        assertEquals(PresentationStatus.STALE, stale.dashboard.metrics.single { it.metricId == "vehicle.soc" }.status)
        assertEquals(PresentationStatus.STALE, stale.dashboard.metrics.single { it.metricId == "vehicle.odometer" }.status)
        assertEquals(fresh.dashboard.dashboard.rangeEstimate, stale.dashboard.dashboard.rangeEstimate)
        assertEquals(fresh.dashboard.dashboard.dailyMileageKm, stale.dashboard.dashboard.dailyMileageKm)
        assertEquals(fresh.dashboard.dashboard.distanceSinceLastChargeKm, stale.dashboard.dashboard.distanceSinceLastChargeKm)
        assertEquals(fresh.dashboard.dashboard.batteryTempC, stale.dashboard.dashboard.batteryTempC)
        assertEquals(fresh.dashboard.dashboard.outsideTempC, stale.dashboard.dashboard.outsideTempC)
    }

    @Test
    fun dashboardTilesRetainLastValidReadingsWhenEvaAssistReportsOffline() {
        val measuredAt = Instant.parse("2026-12-10T10:05:00Z")
        val sample = observation(
            "dashboard-offline",
            measuredAt.toString(),
            soc = "81",
            odometer = "251.0",
            ignitionOn = true,
            parked = false,
            cableInserted = false
        ).copy(values = observation(
            "dashboard-offline-copy",
            measuredAt.toString(),
            soc = "81",
            odometer = "251.0",
            ignitionOn = true,
            parked = false,
            cableInserted = false
        ).values + ("online" to "false"))
        val runtime = CoreApplicationRuntime(context, QueueSource(listOf(sample)))
        runtime.collectAndProcessOnce()

        val analytics = runtime.refreshAnalyticsSnapshot(measuredAt.plusSeconds(10).toEpochMilli())
        val screen = analytics.screenModelsAt(measuredAt.plusSeconds(10).toEpochMilli())

        assertEquals(81.0, screen.dashboard.metricValue("vehicle.soc")!!, 0.001)
        assertEquals(251.0, screen.dashboard.metricValue("vehicle.odometer")!!, 0.001)
        assertEquals(PresentationStatus.STALE, screen.dashboard.metrics.single { it.metricId == "vehicle.soc" }.status)
        assertEquals(PresentationStatus.STALE, screen.dashboard.metrics.single { it.metricId == "vehicle.odometer" }.status)
        assertEquals(
            com.evolute.core.contracts.FreshnessStatus.STALE,
            screen.dashboard.dashboard.freshnessStatus
        )
        assertEquals(VehicleStatusResolver.State.UNKNOWN, screen.dashboard.dashboard.vehicleStatus)
    }

}
