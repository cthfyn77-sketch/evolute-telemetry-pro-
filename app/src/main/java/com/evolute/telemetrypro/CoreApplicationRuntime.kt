package com.evolute.telemetrypro

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.os.Build
import android.net.Uri
import com.evolute.core.architecture.ArchitectureDependency
import com.evolute.core.architecture.DependencyGraphValidator
import com.evolute.core.collection.CollectionManager
import com.evolute.core.collection.CollectionReceipt
import com.evolute.core.collection.TelemetrySource
import com.evolute.core.collection.ObservationQualityEvaluator
import com.evolute.core.compatibility.CompatibilityChecker
import com.evolute.core.configuration.ConfigurationRepository
import com.evolute.core.contracts.*
import com.evolute.core.diagnostics.ComponentHealth
import com.evolute.core.diagnostics.DiagnosticAggregator
import com.evolute.core.diagnostics.DiagnosticComponentStatus
import com.evolute.core.diagnostics.DiagnosticInput
import com.evolute.core.diagnostics.DiagnosticReport
import com.evolute.core.diagnostics.TelemetryHealth
import com.evolute.core.observability.AuditTrail
import com.evolute.core.security.SafetyTokenVerifier
import com.evolute.core.update.JcaUpdateSignatureVerifier
import com.evolute.core.update.UpdateCoordinator
import com.evolute.core.update.UpdateCandidate
import com.evolute.core.update.UpdateState
import com.evolute.core.update.UpdateSnapshot
import com.evolute.core.operations.OperationRegistry
import com.evolute.core.presentation.FreshnessEvaluator
import com.evolute.core.runtime.LifecycleCoordinator
import com.evolute.core.trips.charging.ChargingSessionTracker
import com.evolute.core.trips.charging.TripLifecycleTracker
import com.evolute.core.trips.charging.TripStartEvidence
import com.evolute.core.trips.charging.TripStopEvidence
import com.evolute.telemetrypro.data.KeystoreTokenStore
import com.evolute.telemetrypro.data.TelemetrySnapshot
import com.evolute.telemetrypro.data.ChargingCableStateParser
import com.evolute.telemetrypro.data.VehicleStatusResolver
import org.json.JSONObject
import com.evolute.telemetrypro.data.KeystoreSafetyTokenReplayStore
import com.evolute.telemetrypro.data.PinnedSignerKeyLoader
import com.evolute.telemetrypro.data.SnapshotBackupManager
import com.evolute.telemetrypro.data.SnapshotDb
import com.evolute.telemetrypro.data.VerifiedUpdatePackageInstaller
import com.evolute.telemetrypro.data.UpdatePackageInstallResultReceiver
import com.evolute.telemetrypro.data.AndroidUpdatePackageInstallSessionFactory
import java.io.File
import java.util.UUID

/**
 * Application-scoped composition root. Android components obtain the same Core services
 * from this object; they must not construct parallel collection or analytics pipelines.
 */
class CoreApplicationRuntime(
    context: Context,
    private val telemetrySourceOverride: TelemetrySource? = null,
    private val observationQualityEvaluator: ObservationQualityEvaluator = VehicleObservationQualityEvaluator()
) {
    private val appContext = context.applicationContext
    private val coreInstanceId = UUID.randomUUID().toString()
    data class DashboardSnapshot(
        val snapshot: TelemetrySnapshot?,
        val charging: Boolean,
        val count: Long,
        val rangeEstimate: com.evolute.telemetrypro.data.RangeEstimator.Estimate?,
        val homeConsumption: com.evolute.telemetrypro.data.HomeConsumptionAnalyzer.Result,
        val batteryTempC: Double?,
        val outsideTempC: Double?,
        val dailyMileageKm: Double?,
        val distanceSinceLastChargeKm: Double?,
        val capturedAtMs: Long?,
        val telemetryGaps: TelemetryGapAnalyzer.Report
    )

    private val processSessionId = UUID.randomUUID().toString()
    private var operationRecoveryVerified = false
    private var operationRecoveryFailureCode: String? = null

    val lifecycle = LifecycleCoordinator(coreInstanceId, processSessionId)
    val operations: OperationRegistry by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        OperationRegistry(repository = snapshotDb)
    }
    val configuration: ConfigurationRepository by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { snapshotDb }
    val compatibility = CompatibilityChecker()
    /** Public verification material is release-controlled; missing certificates keep gates closed. */
    private val safetyTokenSignerKey by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        PinnedSignerKeyLoader.loadCertificatePublicKey(appContext, "safety_token_signer_cert")
    }
    private val updateSignerKey by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        PinnedSignerKeyLoader.loadCertificatePublicKey(
            appContext,
            "update_signer_cert",
            PinnedSignerKeyLoader.PERMANENT_UPDATE_SIGNER_SHA256
        )
    }
    val safetyTokenVerifier: SafetyTokenVerifier by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        SafetyTokenVerifier(safetyTokenSignerKey, KeystoreSafetyTokenReplayStore(appContext))
    }
    val updateSignatureVerifier by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        JcaUpdateSignatureVerifier(updateSignerKey)
    }
    val updateCoordinator = UpdateCoordinator(compatibility, updateSignatureVerifier)

    /**
     * Submit an update only after hashing the exact APK bytes streamed into
     * PackageInstaller, then verifying the pinned release signature and compatibility.
     * Android reports the final install result asynchronously through statusReceiver.
     */
    fun submitVerifiedUpdate(
        candidate: UpdateCandidate,
        packageFile: File,
        componentVersions: Map<String, String>,
        contractVersions: Map<String, String>
    ): CoreResult<String> = submitVerifiedUpdate(
        candidate,
        packageFile,
        componentVersions,
        contractVersions,
        updateInstallStatusIntentSender(candidate.version)
    )

    fun submitVerifiedUpdate(
        candidate: UpdateCandidate,
        packageFile: File,
        componentVersions: Map<String, String>,
        contractVersions: Map<String, String>,
        statusReceiver: IntentSender
    ): CoreResult<String> = VerifiedUpdatePackageInstaller(
        packageName = appContext.packageName,
        coordinator = updateCoordinator,
        sessionFactory = AndroidUpdatePackageInstallSessionFactory(appContext, statusReceiver),
        persistState = { update, state, reason ->
            snapshotDb.saveUpdateInstallState(
                update.version,
                update.packageDigest,
                state.name,
                reason
            )
        }
    ).submit(candidate, packageFile, componentVersions, contractVersions)

    /** Create the explicit mutable callback token required by PackageInstaller. */
    fun updateInstallStatusIntentSender(version: String): IntentSender {
        require(version.isNotBlank())
        val callbackIntent = Intent(appContext, UpdatePackageInstallResultReceiver::class.java).apply {
            action = UpdatePackageInstallResultReceiver.ACTION_UPDATE_INSTALL_RESULT
            data = Uri.parse("evolute-update://install-result/${Uri.encode(version)}")
            putExtra(UpdatePackageInstallResultReceiver.EXTRA_VERSION, version)
        }
        return PendingIntent.getBroadcast(
            appContext,
            0,
            callbackIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        ).intentSender
    }

    /** Called by the PackageInstaller status receiver after the system reports the result. */
    fun recordUpdateInstallResult(
        version: String,
        applied: Boolean,
        reasonCode: String? = null
    ): UpdateSnapshot {
        val persisted = snapshotDb.updateInstallState(version)
        if (persisted == null || persisted.state != UpdateState.APPLYING.name) {
            return UpdateSnapshot(
                UpdateState.UNKNOWN,
                version,
                "UPDATE_RESULT_WITHOUT_DURABLE_APPLYING_STATE",
                java.time.Instant.now()
            )
        }
        val current = updateCoordinator.snapshot()
        if (current.state != UpdateState.APPLYING || current.candidateVersion != version) {
            if (current.state != UpdateState.IDLE && current.state != UpdateState.UNKNOWN) {
                return UpdateSnapshot(
                    UpdateState.UNKNOWN,
                    version,
                    "UPDATE_RESULT_STATE_MISMATCH",
                    java.time.Instant.now()
                )
            }
            updateCoordinator.restoreApplying(version)
        }
        val terminalState = if (applied) UpdateState.APPLIED else UpdateState.REJECTED
        val terminalReason = if (applied) null else reasonCode ?: "UPDATE_INSTALL_FAILED"
        if (!snapshotDb.saveUpdateInstallState(
                version,
                persisted.packageDigest,
                terminalState.name,
                terminalReason
            )
        ) {
            return UpdateSnapshot(
                UpdateState.UNKNOWN,
                version,
                "UPDATE_RESULT_PERSIST_FAILED",
                java.time.Instant.now()
            )
        }
        return updateCoordinator.completeInstallation(version, applied, reasonCode)
    }
    val auditTrail: AuditTrail by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { snapshotDb }
    val backupManager: SnapshotBackupManager by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        SnapshotBackupManager(appContext)
    }
    val freshness = FreshnessEvaluator()
    val trips: TripLifecycleTracker by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        TripLifecycleTracker(snapshotDb)
    }
    val chargingSessions: ChargingSessionTracker by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        ChargingSessionTracker(snapshotDb)
    }

    /** One application-scoped database and collection manager for all Android adapters. */
    val snapshotDb: SnapshotDb by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        SnapshotDb.get(appContext)
    }
    val collectionManager: CollectionManager by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        CollectionManager(
            telemetrySourceOverride ?: EvaAssistTelemetrySource(KeystoreTokenStore(appContext)),
            snapshotDb,
            observationQualityEvaluator
        )
    }


    data class CoreCollectionOutcome(
        val result: CoreResult<CollectionReceipt>,
        val snapshot: TelemetrySnapshot?,
        val stateSignalsProcessed: Boolean,
        val snapshotInserted: Boolean
    )

    /**
     * The single application pipeline: collect RAW, assess quality, process vehicle-state
     * transitions, normalize valid analytics fields and persist a deduplicated snapshot.
     * Lifecycle evidence is processed independently of SOC/odometer availability.
     */
    fun collectAndProcessOnce(): CoreCollectionOutcome {
        val result = collectionManager.collectOnce()
        if (result !is CoreResult.Success) {
            return CoreCollectionOutcome(result, null, false, false)
        }
        val receipt = result.value
        val raw = receipt.observation
        val sensors = parseSensors(raw.payloadJson)
        when (val qualityPersistence = snapshotDb.saveQualityAssessment(receipt.quality)) {
            is CoreResult.Success -> Unit
            is CoreResult.Rejected -> return CoreCollectionOutcome(
                CoreResult.Rejected(qualityPersistence.error), null, false, false
            )
            is CoreResult.Failure -> return CoreCollectionOutcome(
                CoreResult.Failure(qualityPersistence.error), null, false, false
            )
            else -> return CoreCollectionOutcome(
                CoreResult.Rejected(CoreError(CoreErrorCode.INTERNAL_ERROR, "QUALITY_ASSESSMENT_PERSIST_FAILED")),
                null, false, false
            )
        }
        val capturedAt = raw.capturedAtUtc
        val online = raw.values["online"] == "true"
        val cableInserted = ChargingCableStateParser.parse(sensors)
        val batteryTemperatureC = com.evolute.telemetrypro.data.BatteryTemperatureParser.parse(sensors)
        var stateSignalsProcessed = false

        val newestForSource = snapshotDb.isLatestRawObservation(raw.observationId)
        if (newestForSource && online) {
            val ignitionOn = VehicleStatusResolver.ignitionOn(sensors)
            val parked = VehicleStatusResolver.parked(sensors)
            val odometer = raw.values["odometer"]?.toDoubleOrNull()
            val soc = raw.values["soc"]?.toDoubleOrNull()
            if (ignitionOn == true && parked == false) {
                trips.observeStart(TripStartEvidence(ignitionOn, parked, odometer, soc), capturedAt)
            }
            if (parked == true) {
                trips.observeStop(TripStopEvidence(parked, odometer, soc), capturedAt)
            } else if (trips.current() != null) {
                trips.observeProgress(odometer, soc)
            }
            chargingSessions.observeTelemetry(
                cableInserted,
                raw.values["soc"]?.toDoubleOrNull(),
                capturedAt,
                batteryTemperatureC
            )
            stateSignalsProcessed = ignitionOn != null || parked != null || cableInserted != null
        } else if (newestForSource) {
            // An offline sample is not evidence of unplugging and cannot be paired
            // with a later SOC reading to infer energy transfer.
            chargingSessions.observeTelemetry(null, null, capturedAt)
        }

        val soc = raw.values["soc"]?.toDoubleOrNull()?.takeIf { it.isFinite() && it in 0.0..100.0 }
        val odometer = raw.values["odometer"]?.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 }
        val stockRange = raw.values["stock_range"]?.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 }
        val snapshot = if (receipt.quality.status != DataQualityStatus.INVALID && soc != null && odometer != null) {
            TelemetrySnapshot(
                soc = soc,
                odometer = odometer,
                stockRange = stockRange,
                online = online,
                ready = raw.values["ready"]?.toBooleanStrictOrNull(),
                updatedAt = raw.values["updated_at"]?.takeIf { it.isNotBlank() },
                sensors = sensors,
                rawSensorsJson = raw.payloadJson
            )
        } else null

        val snapshotInserted = snapshot != null && snapshotDb.insertIfAbsent(
            snapshot,
            charging = cableInserted,
            observationId = raw.observationId,
            capturedAtMs = capturedAt.toEpochMilli()
        )
        cachedAnalyticsSnapshot = null
        return CoreCollectionOutcome(result, snapshot, stateSignalsProcessed, snapshotInserted)
    }

    private fun parseSensors(payloadJson: String): Map<String, String> = runCatching {
        val root = JSONObject(payloadJson)
        val sensorObject = root.optJSONObject("sensors") ?: root
        buildMap {
            val keys = sensorObject.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val value = sensorObject.opt(key)
                put(key, if (value is JSONObject || value is org.json.JSONArray) value.toString() else value?.toString().orEmpty())
            }
        }
    }.getOrDefault(emptyMap())

    private val graphValidator = DependencyGraphValidator()
    private val diagnosticAggregator = DiagnosticAggregator()


    /**
     * Immutable application-wide analytics read model. Every report below is calculated
     * from the same SQLite read transaction and carries the same revision.
     */
    data class AnalyticsSnapshot(
        val revision: Long,
        val generatedAtMs: Long,
        val sampleCount: Long,
        val latestCapturedAtMs: Long?,
        val dashboard: DashboardSnapshot,
        val tripHistory: com.evolute.telemetrypro.data.TripHistoryAnalyzer.Report,
        val chargingHistory: com.evolute.telemetrypro.data.ChargingSessionAnalyzer.Report,
        val drivingEfficiency: com.evolute.telemetrypro.data.DrivingEfficiencyAnalyzer.Report,
        val batteryConsumption: com.evolute.telemetrypro.data.BatteryConsumptionAnalyzer.Report,
        val tripBatteryComparison: com.evolute.telemetrypro.data.TripBatteryComparisonAnalyzer.Report,
        val batteryHistory: com.evolute.telemetrypro.data.BatteryHistoryAnalyzer.Report,
        val batteryHistorySamples: List<com.evolute.telemetrypro.data.BatteryHistorySample>,
        val telemetryCaptureTimes: List<Long>,
        val socSamples: List<com.evolute.telemetrypro.data.SocSample>,
        val currentDriving: Boolean?,
        val metricPresentations: List<MetricPresentation>
    )

    @Volatile
    private var cachedAnalyticsSnapshot: AnalyticsSnapshot? = null
    private var analyticsRevision: Long = 0L
    private companion object { const val ANALYTICS_SNAPSHOT_TTL_MS = 30_000L }

    /**
     * Refresh all analytics from one SQLite transaction. The returned object is immutable
     * and shared by every report callback until the next successful collection refresh.
     */
    fun refreshAnalyticsSnapshot(nowMs: Long = System.currentTimeMillis()): AnalyticsSnapshot =
        synchronized(this) {
            cachedAnalyticsSnapshot = null
            val db = snapshotDb.writableDatabase
            db.beginTransactionNonExclusive()
            try {
                val latest = snapshotDb.latest()
                val rangeSamples = snapshotDb.recentSamples()
                val tripSamples = snapshotDb.tripHistorySamples()
                val persistedTrips = snapshotDb.loadTrips()
                val persistedCharging = snapshotDb.loadChargingSessions()
                val tripHistory = com.evolute.telemetrypro.data.TripHistoryAnalyzer.analyze(
                    tripSamples,
                    nowMs,
                    java.time.ZoneId.of("Europe/Moscow"),
                    persistedTrips,
                    persistedCharging
                )
                val currentDriving = when {
                    trips.current() != null -> true
                    persistedTrips.maxByOrNull { it.startedAtUtc }?.endedAtUtc != null -> false
                    else -> com.evolute.telemetrypro.data.TripHistoryAnalyzer.currentDrivingState(tripSamples, nowMs)
                }
                val homeMileage = com.evolute.telemetrypro.data.HomeMileageAnalyzer.analyze(tripSamples, nowMs)
                val latestChargingSample = tripSamples.maxByOrNull { it.capturedAtMs }
                val charging = latestChargingSample?.let {
                    it.online && it.charging && nowMs - it.capturedAtMs <=
                        com.evolute.telemetrypro.data.ChargingSessionAnalyzer.MAX_SAMPLE_GAP_MS
                } == true
                val qualityAssessment = snapshotDb.qualityAssessmentForLatestSample()
                val rangeSoc = resolveRangeSoc(latest, rangeSamples)
                val validatedOemRange = latest?.stockRange?.takeIf {
                    qualityAssessment?.fieldStatuses?.get("stock_range") == DataQualityStatus.VALID
                }
                val rangeEstimate = rangeSoc?.let { estimateRange(it, rangeSamples, validatedOemRange) }
                val count = snapshotDb.count()
                val capturedAtMs = snapshotDb.latestCapturedAtMs()
                val batteryHistorySamples = snapshotDb.batteryHistory()
                val telemetryCaptureTimes = snapshotDb.captureTimesSince(nowMs - TelemetryGapAnalyzer.WINDOW_MS)
                val socSamples = snapshotDb.recentSocSamples(0L)
                val tripBatterySamples = snapshotDb.tripBatterySamples()
                val dashboard = DashboardSnapshot(
                    snapshot = latest,
                    charging = charging,
                    count = count,
                    rangeEstimate = rangeEstimate,
                    homeConsumption = dashboardConsumption(tripHistory.trips, currentDriving),
                    batteryTempC = snapshotDb.latestBatteryTemperature().takeIf {
                        qualityAssessment?.fieldStatuses?.get("battery_temperature") == DataQualityStatus.VALID
                    },
                    outsideTempC = snapshotDb.latestOutsideTemperature().takeIf {
                        qualityAssessment?.fieldStatuses?.get("outside_temperature") == DataQualityStatus.VALID
                    },
                    dailyMileageKm = homeMileage.dailyMileageKm,
                    distanceSinceLastChargeKm = homeMileage.distanceSinceLastChargeKm,
                    capturedAtMs = capturedAtMs,
                    telemetryGaps = TelemetryGapAnalyzer.analyze(telemetryCaptureTimes, nowMs)
                )
                val metricPresentations = buildMetricPresentations(
                    latest, capturedAtMs, nowMs, dashboard.batteryTempC, dashboard.outsideTempC, qualityAssessment
                )
                val result = AnalyticsSnapshot(
                    revision = analyticsRevision + 1L,
                    generatedAtMs = nowMs,
                    sampleCount = count,
                    latestCapturedAtMs = capturedAtMs,
                    dashboard = dashboard,
                    tripHistory = tripHistory,
                    chargingHistory = com.evolute.telemetrypro.data.ChargingSessionAnalyzer.analyze(
                        tripSamples, persistedCharging, nowMs
                    ),
                    drivingEfficiency = com.evolute.telemetrypro.data.DrivingEfficiencyAnalyzer.analyze(tripSamples),
                    batteryConsumption = com.evolute.telemetrypro.data.BatteryConsumptionAnalyzer.analyze(tripSamples, nowMs),
                    tripBatteryComparison = com.evolute.telemetrypro.data.TripBatteryComparisonAnalyzer.analyze(
                        tripHistory.trips, tripBatterySamples
                    ),
                    batteryHistory = com.evolute.telemetrypro.data.BatteryHistoryAnalyzer.analyze(batteryHistorySamples),
                    batteryHistorySamples = batteryHistorySamples.toList(),
                    telemetryCaptureTimes = telemetryCaptureTimes.toList(),
                    socSamples = socSamples.toList(),
                    currentDriving = currentDriving,
                    metricPresentations = metricPresentations
                )
                db.setTransactionSuccessful()
                analyticsRevision = result.revision
                cachedAnalyticsSnapshot = result
                result
            } finally {
                db.endTransaction()
            }
        }


    /**
     * Canonical presentation projection for dashboard and metric screens.
     * Source field quality is joined from the durable assessment by observation ID;
     * metrics without an explicit source assessment remain UNKNOWN rather than VALID.
     */
    private fun buildMetricPresentations(
        snapshot: TelemetrySnapshot?,
        capturedAtMs: Long?,
        nowMs: Long,
        batteryTempC: Double?,
        outsideTempC: Double?,
        qualityAssessment: DataQualityAssessment?
    ): List<MetricPresentation> {
        val capturedAt = capturedAtMs?.let(java.time.Instant::ofEpochMilli)
            ?: java.time.Instant.ofEpochMilli(nowMs)
        val measuredAt = snapshot?.updatedAt?.let {
            runCatching { java.time.Instant.parse(it) }.getOrNull()
        }
        val freshnessStatus = freshness.evaluate(measuredAt, java.time.Instant.ofEpochMilli(nowMs))
        val ageSeconds = measuredAt?.let {
            java.time.Duration.between(it, java.time.Instant.ofEpochMilli(nowMs)).seconds
                .takeIf { age -> age >= 0L }
        }
        fun metric(id: String, value: Double?, unit: String, fieldName: String? = null): MetricPresentation {
            val present = value?.takeIf { it.isFinite() }
            val missing = present == null
            val assessedFieldQuality = fieldName?.let { qualityAssessment?.fieldStatuses?.get(it) }
            val fieldQuality = when {
                assessedFieldQuality == DataQualityStatus.INVALID -> DataQualityStatus.INVALID
                missing -> assessedFieldQuality ?: DataQualityStatus.MISSING
                else -> assessedFieldQuality ?: DataQualityStatus.UNKNOWN
            }
            val presentationStatus = when {
                missing || fieldQuality == DataQualityStatus.INVALID ||
                    fieldQuality == DataQualityStatus.MISSING -> PresentationStatus.UNAVAILABLE
                freshnessStatus == FreshnessStatus.STALE ||
                    freshnessStatus == FreshnessStatus.TOO_OLD -> PresentationStatus.STALE
                else -> PresentationStatus.AVAILABLE
            }
            return MetricPresentation(
                metricId = id,
                value = present,
                unit = unit,
                measuredAtUtc = measuredAt,
                capturedAtUtc = capturedAt,
                ageSeconds = ageSeconds,
                quality = fieldQuality,
                freshness = if (missing) FreshnessStatus.UNKNOWN else freshnessStatus,
                status = presentationStatus,
                unavailableReason = when {
                    fieldQuality == DataQualityStatus.INVALID -> "METRIC_VALUE_INVALID"
                    missing -> "METRIC_VALUE_UNAVAILABLE"
                    else -> null
                },
                definitionVersion = "evolute.metric.v1"
            )
        }
        return listOf(
            metric("vehicle.soc", snapshot?.soc, "%", "soc"),
            metric("vehicle.odometer", snapshot?.odometer, "km", "odometer"),
            metric("vehicle.oem_range", snapshot?.stockRange, "km", "stock_range"),
            metric("battery.temperature", batteryTempC, "°C", "battery_temperature"),
            metric("vehicle.outside_temperature", outsideTempC, "°C", "outside_temperature")
        )
    }

    /** Return the last coherent read model; load one if the app has not refreshed yet. */
    fun analyticsSnapshot(): AnalyticsSnapshot =
        cachedAnalyticsSnapshot ?: refreshAnalyticsSnapshot()

    /** Home and all report tabs are now projections of the same Core analytics snapshot. */
    fun dashboardSnapshot(nowMs: Long = System.currentTimeMillis()): DashboardSnapshot {
        val cached = cachedAnalyticsSnapshot
        if (cached != null && nowMs >= cached.generatedAtMs &&
            nowMs - cached.generatedAtMs < ANALYTICS_SNAPSHOT_TTL_MS
        ) {
            val stillCharging = cached.dashboard.charging &&
                cached.latestCapturedAtMs?.let {
                    (nowMs - it) in 0L..com.evolute.telemetrypro.data.ChargingSessionAnalyzer.MAX_SAMPLE_GAP_MS
                } == true
            return cached.dashboard.copy(
                charging = stillCharging,
                telemetryGaps = TelemetryGapAnalyzer.analyze(cached.telemetryCaptureTimes, nowMs)
            )
        }
        return refreshAnalyticsSnapshot(nowMs).dashboard
    }

    fun tripHistoryReport(nowMs: Long = System.currentTimeMillis()) =
        analyticsSnapshot().tripHistory

    fun tripHistoryReport(
        samples: List<com.evolute.telemetrypro.data.TripHistorySample>,
        nowMs: Long = System.currentTimeMillis()
    ) = com.evolute.telemetrypro.data.TripHistoryAnalyzer.analyze(
        samples, nowMs, java.time.ZoneId.of("Europe/Moscow"),
        snapshotDb.loadTrips(), snapshotDb.loadChargingSessions()
    )

    fun currentDrivingState(): Boolean? = analyticsSnapshot().currentDriving

    fun currentDrivingState(
        samples: List<com.evolute.telemetrypro.data.TripHistorySample>,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean? {
        if (trips.current() != null) return true
        val latestLifecycleRecord = snapshotDb.loadTrips().maxByOrNull { it.startedAtUtc }
        if (latestLifecycleRecord?.endedAtUtc != null) return false
        return com.evolute.telemetrypro.data.TripHistoryAnalyzer.currentDrivingState(samples, nowMs)
    }

    fun homeMileageReport(nowMs: Long = System.currentTimeMillis()) =
        analyticsSnapshot().dashboard.let { dashboard ->
            com.evolute.telemetrypro.data.HomeMileageAnalyzer.Result(
                dailyMileageKm = dashboard.dailyMileageKm,
                distanceSinceLastChargeKm = dashboard.distanceSinceLastChargeKm
            )
        }

    fun homeMileageReport(
        samples: List<com.evolute.telemetrypro.data.TripHistorySample>,
        nowMs: Long = System.currentTimeMillis()
    ) = com.evolute.telemetrypro.data.HomeMileageAnalyzer.analyze(samples, nowMs)

    fun dashboardConsumption(
        trips: List<com.evolute.telemetrypro.data.TripHistoryAnalyzer.Trip>,
        currentDriving: Boolean?
    ) = com.evolute.telemetrypro.data.HomeConsumptionAnalyzer.analyze(trips, currentDriving)

    fun chargingHistoryReport() = analyticsSnapshot().chargingHistory

    fun chargingHistoryReport(
        samples: List<com.evolute.telemetrypro.data.TripHistorySample>,
        persistedSessions: List<ChargingSessionRecord>,
        nowMs: Long = System.currentTimeMillis()
    ) = com.evolute.telemetrypro.data.ChargingSessionAnalyzer.analyze(samples, persistedSessions, nowMs)

    fun drivingEfficiencyReport() = analyticsSnapshot().drivingEfficiency

    fun drivingEfficiencyReport(
        samples: List<com.evolute.telemetrypro.data.TripHistorySample>
    ) = com.evolute.telemetrypro.data.DrivingEfficiencyAnalyzer.analyze(samples)

    fun batteryConsumptionReport(nowMs: Long = System.currentTimeMillis()) =
        analyticsSnapshot().batteryConsumption

    fun batteryConsumptionReport(
        samples: List<com.evolute.telemetrypro.data.TripHistorySample>,
        nowMs: Long = System.currentTimeMillis()
    ) = com.evolute.telemetrypro.data.BatteryConsumptionAnalyzer.analyze(samples, nowMs)



    fun resolveRangeSoc(
        latest: TelemetrySnapshot?,
        samples: List<com.evolute.telemetrypro.data.RangeEstimator.Sample>
    ) = com.evolute.telemetrypro.data.RangeSocResolver.resolve(latest, samples)

    fun chargingTimeline(samples: List<com.evolute.telemetrypro.data.SocSample>) =
        com.evolute.telemetrypro.data.ChargingTimelineAnalyzer.analyze(samples)

    fun tripConsumptionReport(
        tripReport: com.evolute.telemetrypro.data.TripHistoryAnalyzer.Report,
        batteryGraphPoints: List<com.evolute.telemetrypro.data.BatteryConsumptionAnalyzer.Point>,
        zoneId: java.time.ZoneId = java.time.ZoneId.of("Europe/Moscow"),
        currentTripGraphPoints: List<com.evolute.telemetrypro.data.BatteryConsumptionAnalyzer.Point> = emptyList()
    ) = com.evolute.telemetrypro.data.TripConsumptionAnalyzer.analyze(
        tripReport, batteryGraphPoints, zoneId, currentTripGraphPoints
    )

    fun telemetryGapReport(
        nowMs: Long = System.currentTimeMillis(),
        windowMs: Long = TelemetryGapAnalyzer.WINDOW_MS
    ) = if (windowMs == TelemetryGapAnalyzer.WINDOW_MS &&
        cachedAnalyticsSnapshot != null
    ) cachedAnalyticsSnapshot!!.dashboard.telemetryGaps else TelemetryGapAnalyzer.analyze(
        snapshotDb.captureTimesSince(nowMs - windowMs), nowMs
    )

    fun batteryHistoryReport(periodMs: Long?): com.evolute.telemetrypro.data.BatteryHistoryAnalyzer.Report {
        val model = analyticsSnapshot()
        if (periodMs == null) return model.batteryHistory
        val cutoff = System.currentTimeMillis() - periodMs
        val filtered = model.batteryHistorySamples.filter { sample ->
            runCatching { java.time.Instant.parse(sample.capturedAt).toEpochMilli() >= cutoff }
                .getOrDefault(false)
        }
        return com.evolute.telemetrypro.data.BatteryHistoryAnalyzer.analyze(filtered)
    }

    fun recentSocSamples(sinceMs: Long) =
        analyticsSnapshot().socSamples.filter { it.capturedAtMs >= sinceMs }

    fun tripBatteryComparisonReport() = analyticsSnapshot().tripBatteryComparison

    fun estimateRange(
        currentSoc: Double,
        samples: List<com.evolute.telemetrypro.data.RangeEstimator.Sample>,
        oemRangeKm: Double?
    ): com.evolute.telemetrypro.data.RangeEstimator.Estimate? {
        val adapter = com.evolute.telemetrypro.data.RangeEstimator()
        samples.forEach(adapter::add)
        return adapter.estimate(currentSoc, oemRangeKm)
    }

    fun diagnosticSummary(): String {
        val report = diagnosticReport()
        val findings = report.findings.joinToString(" • ") { "${it.severity}: ${it.reasonCode}" }
            .ifBlank { "Замечаний нет" }
        return "Core: ${report.coreLifecycleState} • ${report.findings.size} замечаний\n$findings"
    }

    /**
     * Export a structured, privacy-minimized diagnostic report. No access tokens,
     * phone numbers, raw sensor payloads or vehicle identifiers are included.
     */
    fun diagnosticExportJson(): String {
        val report = diagnosticReport()
        val collection = CollectionDiagnostics.snapshot(appContext)
        return JSONObject().apply {
            put("format_version", 1)
            put("generated_at_utc", report.generatedAtUtc.toString())
            put("app_version", report.appVersion)
            put("database_schema_version", report.databaseSchemaVersion)
            put("core_lifecycle_state", report.coreLifecycleState)
            put("lifecycle_version", report.lifecycleVersion)
            put("active_restrictions", org.json.JSONArray().apply {
                report.activeRestrictions.sorted().forEach(::put)
            })
            put("findings", org.json.JSONArray().apply {
                report.findings.forEach { finding ->
                    put(JSONObject().apply {
                        put("component_id", finding.componentId)
                        put("severity", finding.severity.name)
                        put("reason_code", finding.reasonCode)
                        put("detected_at_utc", finding.detectedAtUtc.toString())
                        put("affected_capabilities", org.json.JSONArray().apply {
                            finding.affectedCapabilities.sorted().forEach(::put)
                        })
                        put("corrective_action_required", finding.correctiveActionRequired)
                    })
                }
            })
            put("collection", JSONObject().apply {
                put("last_outcome", collection.lastOutcome)
                put("last_event_at_utc", collection.lastEventAtMs?.let {
                    java.time.Instant.ofEpochMilli(it).toString()
                })
                put("last_success_at_utc", collection.lastSuccessAtMs?.let {
                    java.time.Instant.ofEpochMilli(it).toString()
                })
                put("success_count", collection.successCount)
                put("failure_count", collection.failureCount)
                put("last_failure_code", collection.lastFailureCode)
            })
        }.toString(2)
    }

    /** Read-only runtime health snapshot; unknown telemetry freshness is reported as unknown. */
    fun diagnosticReport(): DiagnosticReport {
        val state = lifecycle.snapshot()
        val nowMs = System.currentTimeMillis()
        val collection = CollectionDiagnostics.snapshot(appContext)
        val telemetryHealth = when {
            collection.lastOutcome == "FAILURE" -> TelemetryHealth.FAILED
            collection.lastSuccessAtMs == null && collection.failureCount > 0L -> TelemetryHealth.FAILED
            collection.lastSuccessAtMs == null -> TelemetryHealth.UNKNOWN
            TelemetryFreshness.isStale(collection.lastSuccessAtMs, nowMs) -> TelemetryHealth.STALE
            else -> TelemetryHealth.HEALTHY
        }
        val collectionComponent = when (telemetryHealth) {
            TelemetryHealth.HEALTHY -> DiagnosticComponentStatus("core-collection", ComponentHealth.READY)
            TelemetryHealth.STALE -> DiagnosticComponentStatus("core-collection", ComponentHealth.DEGRADED, "TELEMETRY_STALE")
            TelemetryHealth.FAILED -> DiagnosticComponentStatus("core-collection", ComponentHealth.UNAVAILABLE, "COLLECTION_FAILED")
            TelemetryHealth.UNKNOWN -> DiagnosticComponentStatus("core-collection", ComponentHealth.UNKNOWN, "TELEMETRY_HEALTH_UNKNOWN")
        }
        val auditIntegrity = runCatching { snapshotDb.verifyAuditIntegrity() }.getOrDefault(false)
        return diagnosticAggregator.aggregate(
            DiagnosticInput(
                appVersion = "0.4.2-core",
                databaseSchemaVersion = SnapshotDb.SCHEMA_VERSION,
                coreLifecycleState = state.state.name,
                lifecycleVersion = state.lifecycleVersion,
                activeRestrictions = state.activeRestrictions,
                components = listOf(
                    DiagnosticComponentStatus(
                        "core-security",
                        if (safetyTokenVerifier.signerKeyAvailable) ComponentHealth.READY else ComponentHealth.DEGRADED,
                        if (safetyTokenVerifier.signerKeyAvailable) null else "SAFETY_TOKEN_SIGNER_KEY_NOT_PROVISIONED"
                    ),
                    DiagnosticComponentStatus(
                        "core-operations",
                        when {
                            operationRecoveryVerified -> ComponentHealth.READY
                            operationRecoveryFailureCode != null -> ComponentHealth.UNAVAILABLE
                            else -> ComponentHealth.UNKNOWN
                        },
                        operationRecoveryFailureCode
                    ),
                    DiagnosticComponentStatus(
                        "core-update",
                        if (updateSignatureVerifier.signerKeyAvailable) ComponentHealth.READY else ComponentHealth.DEGRADED,
                        if (updateSignatureVerifier.signerKeyAvailable) null else "UPDATE_SIGNER_KEY_NOT_PROVISIONED"
                    ),
                    DiagnosticComponentStatus(
                        "core-persistence",
                        if (auditIntegrity) ComponentHealth.READY else ComponentHealth.UNAVAILABLE,
                        if (auditIntegrity) null else "AUDIT_CHAIN_INVALID"
                    ),
                    collectionComponent
                ),
                telemetryHealth = telemetryHealth,
                lastSuccessfulCollectionAtUtc = collection.lastSuccessAtMs?.let {
                    java.time.Instant.ofEpochMilli(it)
                },
                lastCollectionFailureCode = if (telemetryHealth == TelemetryHealth.FAILED) {
                    collection.lastFailureCode ?: "COLLECTION_FAILED"
                } else null,
                generatedAtUtc = java.time.Instant.ofEpochMilli(nowMs)
            )
        )
    }

    @Synchronized
    fun start(): LifecycleSnapshot {
        val initializing = lifecycle.transition(
            LifecycleTransitionRequest(0, CoreLifecycleState.INITIALIZING, "APP_PROCESS_STARTED")
        )
        if (initializing !is CoreResult.Success) return lifecycle.snapshot()

        val nodes = setOf(
            "core-contracts", "core-runtime", "core-operations", "core-configuration",
            "core-compatibility", "core-update", "core-data", "core-security",
            "core-collection", "core-analytics", "core-trips-charging", "core-diagnostics",
            "core-presentation", "core-observability", "core-architecture",
            "android-adapters", "app"
        )
        val edges = listOf(
            ArchitectureDependency("core-runtime", "core-contracts"),
            ArchitectureDependency("core-operations", "core-contracts"),
            ArchitectureDependency("core-security", "core-contracts"),
            ArchitectureDependency("core-configuration", "core-contracts"),
            ArchitectureDependency("core-compatibility", "core-contracts"),
            ArchitectureDependency("core-update", "core-compatibility"),
            ArchitectureDependency("core-data", "core-contracts"),
            ArchitectureDependency("core-collection", "core-data"),
            ArchitectureDependency("core-analytics", "core-data"),
            ArchitectureDependency("core-trips-charging", "core-analytics"),
            ArchitectureDependency("core-diagnostics", "core-runtime"),
            ArchitectureDependency("core-presentation", "core-analytics"),
            ArchitectureDependency("core-observability", "core-contracts"),
            ArchitectureDependency("android-adapters", "core-runtime"),
            ArchitectureDependency("app", "android-adapters")
        )
        val operationRecoverySucceeded = runCatching {
            operations.recoverInterruptedOperations()
            operationRecoveryVerified = true
            true
        }.getOrElse {
            operationRecoveryFailureCode = "OPERATION_RECOVERY_FAILED"
            false
        }
        val architecture = graphValidator.validate(nodes, edges)
        val restrictions = if (architecture.acyclic) buildSet {
            if (!operationRecoverySucceeded) add("OPERATION_RECOVERY_FAILED")
            if (!safetyTokenVerifier.signerKeyAvailable) add("SAFETY_TOKEN_SIGNER_KEY_NOT_PROVISIONED")
            if (!updateSignatureVerifier.signerKeyAvailable) add("UPDATE_SIGNER_KEY_NOT_PROVISIONED")
            if (!runCatching { snapshotDb.verifyAuditIntegrity() }.getOrDefault(false)) add("AUDIT_CHAIN_INVALID")
        } else setOf("ARCHITECTURE_GRAPH_INVALID")
        val readiness = when {
            !architecture.acyclic -> CoreLifecycleState.BLOCKED
            restrictions.isEmpty() -> CoreLifecycleState.READY
            else -> CoreLifecycleState.DEGRADED
        }
        lifecycle.transition(
            LifecycleTransitionRequest(
                1, readiness,
                if (!architecture.acyclic) "ARCHITECTURE_VALIDATION_FAILED"
                else if (restrictions.isEmpty()) "CORE_READY"
                else "CORE_READY_WITH_RESTRICTIONS",
                activeRestrictions = restrictions
            )
        )
        return lifecycle.snapshot()
    }
}