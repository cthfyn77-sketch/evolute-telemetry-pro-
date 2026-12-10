package com.evolute.core.diagnostics

import java.time.Instant

enum class ComponentHealth { READY, DEGRADED, UNAVAILABLE, UNKNOWN }
enum class TelemetryHealth { HEALTHY, STALE, FAILED, UNKNOWN }

data class DiagnosticComponentStatus(
    val componentId: String,
    val health: ComponentHealth,
    val reasonCode: String? = null,
    val evidenceRef: String? = null
)

data class DiagnosticInput(
    val appVersion: String,
    val databaseSchemaVersion: Int,
    val coreLifecycleState: String,
    val lifecycleVersion: Long,
    val activeRestrictions: Set<String>,
    val components: List<DiagnosticComponentStatus>,
    val telemetryHealth: TelemetryHealth,
    val lastSuccessfulCollectionAtUtc: Instant?,
    val lastCollectionFailureCode: String?,
    val generatedAtUtc: Instant
)

class DiagnosticReport(
    val appVersion: String,
    val databaseSchemaVersion: Int,
    val coreLifecycleState: String,
    val lifecycleVersion: Long,
    val activeRestrictions: Set<String>,
    findings: List<DiagnosticFinding>,
    val generatedAtUtc: Instant
) {
    val findings: List<DiagnosticFinding> = findings.toList()
    val isHealthy: Boolean
        get() = findings.none { it.severity != DiagnosticSeverity.INFO }
}

class DiagnosticAggregator {
    fun aggregate(input: DiagnosticInput): DiagnosticReport {
        val findings = mutableListOf<DiagnosticFinding>()
        fun add(
            id: String,
            component: String,
            severity: DiagnosticSeverity,
            reason: String,
            capabilities: Set<String>,
            evidence: Set<String> = emptySet(),
            corrective: Boolean = false
        ) {
            findings += DiagnosticFinding(
                findingId = id,
                componentId = component,
                severity = severity,
                reasonCode = reason,
                detectedAtUtc = input.generatedAtUtc,
                affectedCapabilities = capabilities,
                evidenceRefs = evidence,
                correctiveActionRequired = corrective
            )
        }

        when (input.coreLifecycleState.uppercase()) {
            "BLOCKED", "FAILED" -> add(
                "core-lifecycle", "core-runtime", DiagnosticSeverity.CRITICAL,
                "CORE_${input.coreLifecycleState.uppercase()}",
                setOf("all"), corrective = true
            )
            "DEGRADED" -> add(
                "core-lifecycle", "core-runtime", DiagnosticSeverity.WARNING,
                "CORE_DEGRADED", setOf("restricted-capabilities")
            )
            "READY" -> Unit
            else -> add(
                "core-lifecycle", "core-runtime", DiagnosticSeverity.WARNING,
                "CORE_STATE_${input.coreLifecycleState.uppercase()}",
                setOf("all"), corrective = true
            )
        }

        // A lifecycle restriction and its owning component can report the same
        // root cause. Keep the component finding (which identifies the owner)
        // and suppress only the duplicate generic lifecycle entry.
        val componentReasons = input.components.mapNotNull { it.reasonCode }.toSet()
        input.activeRestrictions.sorted()
            .filterNot { it in componentReasons }
            .forEach { restriction ->
                add(
                    "restriction:$restriction",
                    "core-runtime",
                    DiagnosticSeverity.WARNING,
                    restriction,
                    setOf("restricted-capabilities")
                )
            }

        input.components.sortedBy { it.componentId }.forEach { component ->
            val severity = when (component.health) {
                ComponentHealth.READY -> null
                ComponentHealth.DEGRADED -> DiagnosticSeverity.WARNING
                ComponentHealth.UNAVAILABLE -> DiagnosticSeverity.ERROR
                ComponentHealth.UNKNOWN -> DiagnosticSeverity.WARNING
            }
            if (severity != null) {
                add(
                    "component:${component.componentId}",
                    component.componentId,
                    severity,
                    component.reasonCode ?: "COMPONENT_${component.health.name}",
                    setOf(component.componentId),
                    component.evidenceRef?.let(::setOf) ?: emptySet(),
                    corrective = component.health == ComponentHealth.UNAVAILABLE
                )
            }
        }

        when (input.telemetryHealth) {
            TelemetryHealth.HEALTHY -> Unit
            TelemetryHealth.STALE -> add(
                "telemetry-freshness", "core-collection", DiagnosticSeverity.WARNING,
                "TELEMETRY_STALE", setOf("live-telemetry", "range", "trip-analytics"),
                corrective = true
            )
            TelemetryHealth.FAILED -> add(
                "telemetry-source", "core-collection", DiagnosticSeverity.ERROR,
                input.lastCollectionFailureCode ?: "TELEMETRY_COLLECTION_FAILED",
                setOf("live-telemetry", "range", "trip-analytics"),
                corrective = true
            )
            TelemetryHealth.UNKNOWN -> add(
                "telemetry-source", "core-collection", DiagnosticSeverity.WARNING,
                "TELEMETRY_HEALTH_UNKNOWN", setOf("live-telemetry")
            )
        }

        return DiagnosticReport(
            appVersion = input.appVersion,
            databaseSchemaVersion = input.databaseSchemaVersion,
            coreLifecycleState = input.coreLifecycleState,
            lifecycleVersion = input.lifecycleVersion,
            activeRestrictions = input.activeRestrictions.toSet(),
            findings = findings,
            generatedAtUtc = input.generatedAtUtc
        )
    }
}
