package com.evolute.telemetrypro
import com.evolute.core.analytics.RangeEstimator
import com.evolute.core.architecture.ArchitectureDependency
import com.evolute.core.architecture.DependencyGraphValidator
import com.evolute.core.contracts.*
import com.evolute.core.configuration.InMemoryConfigurationRepository
import com.evolute.core.observability.InMemoryAuditTrail
import com.evolute.core.operations.OperationRegistry
import com.evolute.core.presentation.FreshnessEvaluator
import com.evolute.core.runtime.LifecycleCoordinator
import com.evolute.core.compatibility.CompatibilityChecker
import com.evolute.core.trips.charging.ChargingSessionTracker
import java.util.UUID

/**
 * Application-level composition root. Android services remain adapters; domain state
 * is owned by Core. Until durable Core repositories are connected, readiness is DEGRADED.
 */
class CoreApplicationRuntime {
 private val coreInstanceId=UUID.randomUUID().toString()
 private val processSessionId=UUID.randomUUID().toString()
 val lifecycle=LifecycleCoordinator(coreInstanceId,processSessionId)
 val operations=OperationRegistry()
 val configuration=InMemoryConfigurationRepository()
 val compatibility=CompatibilityChecker()
 val auditTrail=InMemoryAuditTrail()
 val freshness=FreshnessEvaluator()
 val rangeEstimator=RangeEstimator()
 val chargingSessions=ChargingSessionTracker()
 private val graphValidator=DependencyGraphValidator()

 @Synchronized fun start():LifecycleSnapshot {
  val initializing=lifecycle.transition(LifecycleTransitionRequest(0,CoreLifecycleState.INITIALIZING,"APP_PROCESS_STARTED"))
  if(initializing !is CoreResult.Success) return lifecycle.snapshot()
  val nodes=setOf("core-contracts","core-runtime","core-operations","core-configuration","core-compatibility","core-update","core-data","core-security","core-collection","core-analytics","core-trips-charging","core-diagnostics","core-presentation","core-observability","core-architecture","android-adapters","app")
  val edges=listOf(
   ArchitectureDependency("core-runtime","core-contracts"),
   ArchitectureDependency("core-operations","core-contracts"),
   ArchitectureDependency("core-security","core-contracts"),
   ArchitectureDependency("core-configuration","core-contracts"),
   ArchitectureDependency("core-compatibility","core-contracts"),
   ArchitectureDependency("core-update","core-compatibility"),
   ArchitectureDependency("core-data","core-contracts"),
   ArchitectureDependency("core-collection","core-data"),
   ArchitectureDependency("core-analytics","core-data"),
   ArchitectureDependency("core-trips-charging","core-analytics"),
   ArchitectureDependency("core-diagnostics","core-runtime"),
   ArchitectureDependency("core-presentation","core-analytics"),
   ArchitectureDependency("core-observability","core-contracts"),
   ArchitectureDependency("android-adapters","core-runtime"),
   ArchitectureDependency("app","android-adapters")
  )
  val architecture=graphValidator.validate(nodes,edges)
  val target=if(architecture.acyclic) CoreLifecycleState.DEGRADED else CoreLifecycleState.BLOCKED
  val restrictions=if(architecture.acyclic) setOf("DURABLE_OPERATION_REGISTRY_PENDING","DURABLE_CONFIGURATION_STORE_PENDING","DURABLE_AUDIT_TRAIL_PENDING","SAFETY_TOKEN_CRYPTOGRAPHY_PENDING","UPDATE_SIGNATURE_ADAPTER_PENDING","TRIP_AND_PRESENTATION_PERSISTENCE_PENDING") else setOf("ARCHITECTURE_GRAPH_INVALID")
  lifecycle.transition(LifecycleTransitionRequest(1,target,if(architecture.acyclic) "CORE_FOUNDATION_LOADED" else "ARCHITECTURE_VALIDATION_FAILED",activeRestrictions=restrictions))
  return lifecycle.snapshot()
 }
}
