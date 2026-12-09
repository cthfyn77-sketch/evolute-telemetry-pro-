package com.evolute.core.contracts

import java.time.Instant

enum class CoreLifecycleState {
    NEW, INITIALIZING, READY, DEGRADED, STOPPING, STOPPED,
    RECOVERING, BLOCKED, FAILED
}

data class LifecycleSnapshot(
    val coreInstanceId: String,
    val lifecycleVersion: Long,
    val state: CoreLifecycleState,
    val previousState: CoreLifecycleState?,
    val reasonCode: String?,
    val changedAtUtc: Instant,
    val processSessionId: String,
    val recoveryRequired: Boolean,
    val activeRestrictions: Set<String> = emptySet()
)

data class LifecycleTransitionRequest(
    val expectedVersion: Long,
    val target: CoreLifecycleState,
    val reasonCode: String? = null,
    val recoveryRequired: Boolean = false,
    val activeRestrictions: Set<String> = emptySet()
)

enum class ComponentStatus {
    NOT_INITIALIZED, INITIALIZING, READY, DEGRADED, BLOCKED,
    UNAVAILABLE, FAILED, STOPPED
}

data class ComponentReadiness(
    val componentId: String,
    val componentVersion: String,
    val readinessVersion: Long,
    val status: ComponentStatus,
    val checkedAtUtc: Instant,
    val requiredDependencies: Map<String, ComponentStatus> = emptyMap(),
    val optionalDependencies: Map<String, ComponentStatus> = emptyMap(),
    val availableCapabilities: Set<String> = emptySet(),
    val unavailableCapabilities: Map<String, String> = emptyMap(),
    val restrictions: Set<String> = emptySet(),
    val reasonCode: String? = null
)
