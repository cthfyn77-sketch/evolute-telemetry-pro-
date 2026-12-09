package com.evolute.telemetrypro

import android.content.Context
import com.evolute.core.analytics.RangeEstimator
import com.evolute.core.architecture.ArchitectureDependency
import com.evolute.core.architecture.DependencyGraphValidator
import com.evolute.core.collection.CollectionManager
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
import com.evolute.core.operations.OperationRegistry
import com.evolute.core.presentation.FreshnessEvaluator
import com.evolute.core.runtime.LifecycleCoordinator
import com.evolute.core.trips.charging.ChargingSessionTracker
import com.evolute.core.trips.charging.TripLifecycleTracker
import com.evolute.telemetrypro.data.KeystoreTokenStore
import com.evolute.telemetrypro.data.KeystoreSafetyTokenReplayStore
import com.evolute.telemetrypro.data.PinnedSignerKeyLoader
import com.evolute.telemetrypro.data.SnapshotBackupManager
import com.evolute.telemetrypro.data.SnapshotDb
import java.util.UUID

/**
 * Application-scoped composition root. Android components obtain the same Core services
 * from this object; they must not construct parallel collection or analytics pipelines.
 */
class CoreApplicationRuntime(context: Context) {
    private val appContext = context.applicationContext
    private val coreInstanceId = UUID.randomUUID().toString()
    private val processSessionId = UUID.randomUUID().toString()

    val lifecycle = LifecycleCoordinator(coreInstanceId, processSessionId)
    val operations: OperationRegistry by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        OperationRegistry(repository = snapshotDb)
    }
    val configuration: ConfigurationRepository by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { snapshotDb }
    val compatibility = CompatibilityChecker()
    /** Fail-closed until the release-controlled server signer public key is provisioned. */
    val safetyTokenVerifier: SafetyTokenVerifier by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        SafetyTokenVerifier(
            PinnedSignerKeyLoader.loadCertificatePublicKey(appContext, "safety_token_signer_cert"),
            KeystoreSafetyTokenReplayStore(appContext)
        )
    }
    /** Fail-closed until the release-controlled update signer public key is provisioned. */
    val updateCoordinator = UpdateCoordinator(
        compatibility,
        JcaUpdateSignatureVerifier(
            PinnedSignerKeyLoader.loadCertificatePublicKey(appContext, "update_signer_cert")
        )
    )
    val auditTrail: AuditTrail by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { snapshotDb }
    val backupManager: SnapshotBackupManager by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        SnapshotBackupManager(appContext)
    }
    val freshness = FreshnessEvaluator()
    val rangeEstimator = RangeEstimator()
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
            EvaAssistTelemetrySource(appContext, KeystoreTokenStore(appContext)),
            snapshotDb,
            VehicleObservationQualityEvaluator()
        )
    }

    private val graphValidator = DependencyGraphValidator()
    private val diagnosticAggregator = DiagnosticAggregator()

    fun diagnosticSummary(): String {
        val report = diagnosticReport()
        val findings = report.findings.joinToString(" • ") { "${it.severity}: ${it.reasonCode}" }
            .ifBlank { "Замечаний нет" }
        return "Core: ${report.coreLifecycleState} • ${report.findings.size} замечаний\n$findings"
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
                        ComponentHealth.DEGRADED,
                        "SAFETY_TOKEN_SIGNER_KEY_NOT_PROVISIONED"
                    ),
                    DiagnosticComponentStatus(
                        "core-update",
                        ComponentHealth.DEGRADED,
                        "UPDATE_SIGNER_KEY_NOT_PROVISIONED"
                    ),
                    DiagnosticComponentStatus("core-persistence", ComponentHealth.READY),
                    collectionComponent
                ),
                telemetryHealth = telemetryHealth,
                lastSuccessfulCollectionAtUtc = collection.lastSuccessAtMs?.let {
                    java.time.Instant.ofEpochMilli(it)
                },
                lastCollectionFailureCode = if (telemetryHealth == TelemetryHealth.FAILED) "COLLECTION_FAILED" else null,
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
        val architecture = graphValidator.validate(nodes, edges)
        val target = if (architecture.acyclic) CoreLifecycleState.DEGRADED else CoreLifecycleState.BLOCKED
        val restrictions = if (architecture.acyclic) {
            setOf(
                "SAFETY_TOKEN_SIGNER_KEY_NOT_PROVISIONED",
                "UPDATE_SIGNER_KEY_NOT_PROVISIONED",
                "BACKUP_RESTORE_DEVICE_VALIDATION_PENDING",
                "DIAGNOSTICS_EXPORT_PENDING",
                "UNIFIED_PRESENTATION_PIPELINE_PENDING"
            )
        } else setOf("ARCHITECTURE_GRAPH_INVALID")
        lifecycle.transition(
            LifecycleTransitionRequest(
                1, target,
                if (architecture.acyclic) "CORE_FOUNDATION_LOADED" else "ARCHITECTURE_VALIDATION_FAILED",
                activeRestrictions = restrictions
            )
        )
        return lifecycle.snapshot()
    }
}
