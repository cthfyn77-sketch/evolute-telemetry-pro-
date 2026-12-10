package com.evolute.telemetrypro

import android.content.Context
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
import com.evolute.core.update.JcaUpdateSignatureVerifier
import com.evolute.telemetrypro.data.PinnedSignerKeyLoader
import com.evolute.core.update.UpdateCoordinator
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
import com.evolute.telemetrypro.data.SnapshotBackupManager
import com.evolute.telemetrypro.data.SnapshotDb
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
        val vehicleStatus: VehicleStatusResolver.State,
        val count: Long,
        val rangeEstimate: com.evolute.telemetrypro.data.RangeEstimator.Estimate?,
        val homeConsumption: com.evolute.telemetrypro.data.HomeConsumptionAnalyzer.Result,
        val batteryTempC: Double?,
        val outsideTempC: Double?,
        val dailyMileageKm: Double?,
        val distanceSinceLastChargeKm: Double?,
        val capturedAtMs: Long?,
        val telemetryGaps: TelemetryGapAnalyzer.Report,
        val freshnessStatus: FreshnessStatus = FreshnessStatus.UNKNOWN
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
    // APK update signing is separate from the removed Safety Token publisher certificate.
    private val updateSignerKey by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        PinnedSignerKeyLoader.loadCertificatePublicKey(
            appContext,
            "update_signer_cert",
            PinnedSignerKeyLoader.PERMANENT_UPDATE_SIGNER_SHA256
        )
    }
    val updateSignatureVerifier by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        JcaUpdateSignatureVerifier(updateSignerKey)
    }
    val updateCoordinator = UpdateCoordinator(compatibility, updateSignatureVerifier)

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
            telemetrySourceOverride ?: EvaconnectTelemetrySource(appContext, KeystoreTokenStore(appContext)),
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
        val tripConsumption: com.evolute.telemetrypro.data.TripConsumptionAnalyzer.Report,
        val chargingTimeline: com.evolute.telemetrypro.data.ChargingTimelineAnalyzer.Timeline,
        val tripBatteryComparison: com.evolute.telemetrypro.data.TripBatteryComparisonAnalyzer.Report,
        val batteryHistory: com.evolute.telemetrypro.data.BatteryHistoryAnalyzer.Report,
        val batteryHistorySamples: List<com.evolute.telemetrypro.data.BatteryHistorySample>,
        val telemetryCaptureTimes: List<Long>,
        val socSamples: List<com.evolute.telemetrypro.data.SocSample>,
        val currentDriving: Boolean?,
        val metricPresentations: List<MetricPresentation>
    ) {
        /**
         * Stable, revision-tagged contracts consumed by each application screen.
         * All screen models are projections of this one immutable snapshot.
         */
        data class DashboardScreenModel(
            val revision: Long,
            val dashboard: DashboardSnapshot,
            val metrics: List<MetricPresentation>
        ) {
            fun metricValue(metricId: String): Double? =
                metrics.singleOrNull { it.metricId == metricId }
                    ?.takeIf {
                        it.status == PresentationStatus.AVAILABLE ||
                            it.status == PresentationStatus.STALE
                    }
                    ?.value
        }

        data class BatteryScreenModel(
            val revision: Long,
            val history: com.evolute.telemetrypro.data.BatteryHistoryAnalyzer.Report,
            val historySamples: List<com.evolute.telemetrypro.data.BatteryHistorySample>,
            val socSamples: List<com.evolute.telemetrypro.data.SocSample>,
            val chargingTimeline: com.evolute.telemetrypro.data.ChargingTimelineAnalyzer.Timeline,
            val consumption: com.evolute.telemetrypro.data.BatteryConsumptionAnalyzer.Report
        ) {
            fun historyForPeriod(
                periodMs: Long?,
                nowMs: Long = System.currentTimeMillis()
            ): com.evolute.telemetrypro.data.BatteryHistoryAnalyzer.Report {
                if (periodMs == null) return history
                val cutoff = nowMs - periodMs
                val filtered = historySamples.filter { sample ->
                    runCatching { java.time.Instant.parse(sample.capturedAt).toEpochMilli() >= cutoff }
                        .getOrDefault(false)
                }
                return com.evolute.telemetrypro.data.BatteryHistoryAnalyzer.analyze(filtered)
            }

            fun socSamplesSince(sinceMs: Long): List<com.evolute.telemetrypro.data.SocSample> =
                socSamples.filter { it.capturedAtMs >= sinceMs }
        }

        data class TripsScreenModel(
            val revision: Long,
            val history: com.evolute.telemetrypro.data.TripHistoryAnalyzer.Report,
            val consumption: com.evolute.telemetrypro.data.TripConsumptionAnalyzer.Report,
            val batteryComparison: com.evolute.telemetrypro.data.TripBatteryComparisonAnalyzer.Report
        )

        data class ChargingScreenModel(
            val revision: Long,
            val history: com.evolute.telemetrypro.data.ChargingSessionAnalyzer.Report,
            val timeline: com.evolute.telemetrypro.data.ChargingTimelineAnalyzer.Timeline
        )

        data class AnalyticsScreenModel(
            val revision: Long,
            val drivingEfficiency: com.evolute.telemetrypro.data.DrivingEfficiencyAnalyzer.Report,
            val batteryConsumption: com.evolute.telemetrypro.data.BatteryConsumptionAnalyzer.Report,
            val tripBatteryComparison: com.evolute.telemetrypro.data.TripBatteryComparisonAnalyzer.Report
        )

        data class TechnicalScreenModel(
            val revision: Long,
            val latestTelemetry: TelemetrySnapshot?,
            val metricPresentations: List<MetricPresentation>,
            val telemetryCaptureTimes: List<Long>
        )

        data class ScreenModels(
            val revision: Long,
            val dashboard: DashboardScreenModel,
            val battery: BatteryScreenModel,
            val trips: TripsScreenModel,
            val charging: ChargingScreenModel,
            val analytics: AnalyticsScreenModel,
            val technical: TechnicalScreenModel
        )

        private fun metricPresentationsAt(nowMs: Long): List<MetricPresentation> {
            val now = java.time.Instant.ofEpochMilli(nowMs)
            val evaluator = FreshnessEvaluator()
            val sourceOnline = dashboard.snapshot?.online == true
            return metricPresentations.map { metric ->
                val currentFreshness = evaluator.evaluate(metric.measuredAtUtc, now)
                val ageSeconds = metric.measuredAtUtc?.let {
                    java.time.Duration.between(it, now).seconds.takeIf { age -> age >= 0L }
                }
                val status = when {
                    metric.value == null || metric.quality != DataQualityStatus.VALID ->
                        PresentationStatus.UNAVAILABLE
                    !sourceOnline || currentFreshness == FreshnessStatus.STALE ||
                        currentFreshness == FreshnessStatus.TOO_OLD -> PresentationStatus.STALE
                    currentFreshness == FreshnessStatus.FRESH -> PresentationStatus.AVAILABLE
                    else -> PresentationStatus.UNAVAILABLE
                }
                metric.copy(
                    ageSeconds = ageSeconds,
                    freshness = currentFreshness,
                    status = status,
                    unavailableReason = when {
                        !sourceOnline -> "TELEMETRY_SOURCE_OFFLINE"
                        metric.value == null -> "METRIC_VALUE_UNAVAILABLE"
                        metric.quality != DataQualityStatus.VALID -> "METRIC_QUALITY_NOT_VALID"
                        currentFreshness == FreshnessStatus.UNKNOWN -> "METRIC_TIMESTAMP_UNKNOWN"
                        else -> null
                    }
                )
            }
        }

        fun screenModelsAt(nowMs: Long = System.currentTimeMillis()): ScreenModels {
            val currentMetrics = metricPresentationsAt(nowMs)
            return ScreenModels(
                revision = revision,
                dashboard = DashboardScreenModel(revision, dashboardAt(nowMs), currentMetrics),
                battery = BatteryScreenModel(
                    revision, batteryHistory, batteryHistorySamples, socSamples,
                    chargingTimeline, batteryConsumption
                ),
                trips = TripsScreenModel(revision, tripHistory, tripConsumption, tripBatteryComparison),
                charging = ChargingScreenModel(revision, chargingHistory, chargingTimeline),
                analytics = AnalyticsScreenModel(revision, drivingEfficiency, batteryConsumption, tripBatteryComparison),
                technical = TechnicalScreenModel(revision, dashboard.snapshot, currentMetrics, telemetryCaptureTimes)
            )
        }

        /** Compatibility accessors delegate to the canonical screen projections. */
        fun metricValue(metricId: String): Double? =
            screenModelsAt().dashboard.metricValue(metricId)

        fun batteryHistoryForPeriod(
            periodMs: Long?,
            nowMs: Long = System.currentTimeMillis()
        ): com.evolute.telemetrypro.data.BatteryHistoryAnalyzer.Report =
            screenModelsAt(nowMs).battery.historyForPeriod(periodMs, nowMs)

        fun socSamplesSince(sinceMs: Long): List<com.evolute.telemetrypro.data.SocSample> =
            screenModelsAt().battery.socSamplesSince(sinceMs)

        fun dashboardAt(nowMs: Long = System.currentTimeMillis()): DashboardSnapshot {
            val measuredAt = dashboard.snapshot?.updatedAt?.let {
                runCatching { java.time.Instant.parse(it) }.getOrNull()
            }
            val evaluatedFreshness = FreshnessEvaluator().evaluate(
                measuredAt,
                java.time.Instant.ofEpochMilli(nowMs)
            )
            // A newly received HTTP response is not enough: the vehicle-side measurement
            // itself must be fresh and the source must report the vehicle online.
            val liveDataAvailable = evaluatedFreshness == FreshnessStatus.FRESH &&
                dashboard.snapshot?.online == true
            val stillCharging = liveDataAvailable && dashboard.charging &&
                latestCapturedAtMs?.let { nowMs >= it && nowMs - it <=
                    com.evolute.telemetrypro.data.ChargingSessionAnalyzer.MAX_SAMPLE_GAP_MS
                } == true
            val currentFreshness = if (liveDataAvailable) FreshnessStatus.FRESH
                else if (evaluatedFreshness == FreshnessStatus.UNKNOWN) FreshnessStatus.UNKNOWN
                else FreshnessStatus.STALE
            return dashboard.copy(
                charging = stillCharging,
                vehicleStatus = if (liveDataAvailable) {
                    VehicleStatusResolver.resolve(
                        dashboard.snapshot?.sensors.orEmpty(),
                        energyActive = stillCharging,
                        cableConnected = ChargingCableStateParser.parse(dashboard.snapshot?.sensors.orEmpty()) == true
                    )
                } else VehicleStatusResolver.State.UNKNOWN,
                // Keep the last quality-approved readings visible during an outage.
                // Freshness/connection status is exposed separately so the UI never
                // presents cached values as live measurements.
                rangeEstimate = dashboard.rangeEstimate,
                homeConsumption = if (!liveDataAvailable && dashboard.homeConsumption.label == "Текущий") {
                    com.evolute.telemetrypro.data.HomeConsumptionAnalyzer.Result.empty()
                } else dashboard.homeConsumption,
                batteryTempC = dashboard.batteryTempC,
                outsideTempC = dashboard.outsideTempC,
                dailyMileageKm = dashboard.dailyMileageKm,
                distanceSinceLastChargeKm = dashboard.distanceSinceLastChargeKm,
                freshnessStatus = currentFreshness,
                telemetryGaps = TelemetryGapAnalyzer.analyze(telemetryCaptureTimes, nowMs)
            )
        }
    }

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
                val dailyMileageFromTrips = com.evolute.telemetrypro.data.HomeMileageAnalyzer.dailyMileageFromTrips(
                    tripHistory.trips, nowMs, java.time.ZoneId.of("Europe/Moscow")
                )
                val latestChargingSample = tripSamples.maxByOrNull { it.capturedAtMs }
                val activeChargingSession = persistedCharging.lastOrNull {
                    it.cableDisconnectedAtUtc == null && it.status != "COMPLETED"
                }
                // The sample's charging flag is cable insertion, not energy transfer.
                // The dashboard's active-charging flag is driven only by measured SOC rise.
                val charging = activeChargingSession?.let {
                    it.status == "ENERGY_ACTIVE" &&
                        latestChargingSample?.let { sample ->
                            sample.online && nowMs >= sample.capturedAtMs &&
                                nowMs - sample.capturedAtMs <=
                                com.evolute.telemetrypro.data.ChargingSessionAnalyzer.MAX_SAMPLE_GAP_MS
                        } == true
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
                val batteryConsumption = com.evolute.telemetrypro.data.BatteryConsumptionAnalyzer.analyze(tripSamples, nowMs)
                val tripConsumption = com.evolute.telemetrypro.data.TripConsumptionAnalyzer.analyze(
                    tripHistory,
                    batteryConsumption.historyPoints,
                    java.time.ZoneId.of("Europe/Moscow"),
                    batteryConsumption.currentTripPoints
                )
                val chargingTimeline = com.evolute.telemetrypro.data.ChargingTimelineAnalyzer.analyze(socSamples)
                val dashboard = DashboardSnapshot(
                    snapshot = latest,
                    charging = charging,
                    vehicleStatus = VehicleStatusResolver.resolve(
                        latest?.sensors.orEmpty(),
                        energyActive = charging,
                        cableConnected = activeChargingSession != null &&
                            activeChargingSession.cableDisconnectedAtUtc == null &&
                            activeChargingSession.status != "COMPLETED"
                    ),
                    count = count,
                    rangeEstimate = rangeEstimate,
                    homeConsumption = dashboardConsumption(tripHistory.trips, currentDriving),
                    batteryTempC = snapshotDb.latestBatteryTemperature().takeIf {
                        qualityAssessment?.fieldStatuses?.get("battery_temperature") == DataQualityStatus.VALID
                    },
                    outsideTempC = snapshotDb.latestOutsideTemperature().takeIf {
                        qualityAssessment?.fieldStatuses?.get("outside_temperature") == DataQualityStatus.VALID
                    },
                    dailyMileageKm = dailyMileageFromTrips ?: homeMileage.dailyMileageKm,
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
                    batteryConsumption = batteryConsumption,
                    tripConsumption = tripConsumption,
                    chargingTimeline = chargingTimeline,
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
                missing || fieldQuality != DataQualityStatus.VALID -> PresentationStatus.UNAVAILABLE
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

    /** Return the last coherent read model; explicit refresh paths may request TTL validation. */
    fun analyticsSnapshot(): AnalyticsSnapshot =
        cachedAnalyticsSnapshot ?: refreshAnalyticsSnapshot()

    fun analyticsSnapshot(nowMs: Long): AnalyticsSnapshot {
        val cached = cachedAnalyticsSnapshot
        if (cached != null && nowMs >= cached.generatedAtMs &&
            nowMs - cached.generatedAtMs < ANALYTICS_SNAPSHOT_TTL_MS
        ) return cached
        return refreshAnalyticsSnapshot(nowMs)
    }

    /** Dynamic freshness projection of the same immutable analytics revision. */
    fun dashboardSnapshot(nowMs: Long = System.currentTimeMillis()): DashboardSnapshot =
        analyticsSnapshot(nowMs).dashboardAt(nowMs)

    fun tripHistoryReport(nowMs: Long = System.currentTimeMillis()) =
        analyticsSnapshot(nowMs).tripHistory

    fun currentDrivingState(): Boolean? = analyticsSnapshot().currentDriving

    fun homeMileageReport(nowMs: Long = System.currentTimeMillis()) =
        analyticsSnapshot(nowMs).dashboardAt(nowMs).let { dashboard ->
            com.evolute.telemetrypro.data.HomeMileageAnalyzer.Result(
                dailyMileageKm = dashboard.dailyMileageKm,
                distanceSinceLastChargeKm = dashboard.distanceSinceLastChargeKm
            )
        }

    private fun dashboardConsumption(
        trips: List<com.evolute.telemetrypro.data.TripHistoryAnalyzer.Trip>,
        currentDriving: Boolean?
    ) = com.evolute.telemetrypro.data.HomeConsumptionAnalyzer.analyze(trips, currentDriving)

    fun chargingHistoryReport() = analyticsSnapshot().chargingHistory

    fun drivingEfficiencyReport() = analyticsSnapshot().drivingEfficiency

    fun batteryConsumptionReport(nowMs: Long = System.currentTimeMillis()) =
        analyticsSnapshot(nowMs).batteryConsumption

    private fun resolveRangeSoc(
        latest: TelemetrySnapshot?,
        samples: List<com.evolute.telemetrypro.data.RangeEstimator.Sample>
    ) = com.evolute.telemetrypro.data.RangeSocResolver.resolve(latest, samples)

    fun chargingTimeline() = analyticsSnapshot().chargingTimeline

    fun tripConsumptionReport() = analyticsSnapshot().tripConsumption

    /**
     * Compatibility accessor backed exclusively by the canonical analytics read model.
     * A custom window is intentionally not accepted here: all screens must share the
     * same captured telemetry window and revision.
     */
    fun telemetryGapReport(nowMs: Long = System.currentTimeMillis()) =
        analyticsSnapshot(nowMs).dashboardAt(nowMs).telemetryGaps

    fun tripBatteryComparisonReport() = analyticsSnapshot().tripBatteryComparison

    private fun estimateRange(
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