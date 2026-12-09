package com.evolute.core.trips.charging

import com.evolute.core.contracts.TripRecord
import java.time.Instant
import java.util.UUID

/**
 * Starts a trip only after READY and independently confirmed vehicle movement of at least 500 m.
 * The adapter must derive movement from vehicle odometer/vehicle signals; phone GPS is not accepted.
 */
data class TripStartEvidence(
    val ready: Boolean?,
    val movementConfirmed: Boolean,
    val distanceFromAnchorKm: Double,
    val odometerKm: Double,
    val socPercent: Double?
)

/** A stop is accepted only from an explicit, confirmed vehicle-side termination event. */
data class TripStopEvidence(
    val terminationConfirmed: Boolean,
    val odometerKm: Double,
    val socPercent: Double?
)

class TripLifecycleTracker {
    private var active: TripRecord? = null

    @Synchronized
    fun observeStart(evidence: TripStartEvidence, at: Instant): TripRecord? {
        if (active != null ||
            evidence.ready != true ||
            !evidence.movementConfirmed ||
            !evidence.distanceFromAnchorKm.isFinite() ||
            evidence.distanceFromAnchorKm < 0.5 ||
            !evidence.odometerKm.isFinite() ||
            evidence.odometerKm < 0.0
        ) return null

        return TripRecord(
            UUID.randomUUID().toString(), at, null, evidence.odometerKm,
            null, evidence.socPercent, null, "ACTIVE"
        ).also { active = it }
    }

    @Synchronized
    fun observeStop(evidence: TripStopEvidence, at: Instant): TripRecord? {
        val current = active ?: return null
        if (!evidence.terminationConfirmed ||
            !evidence.odometerKm.isFinite() ||
            evidence.odometerKm < current.startOdometerKm
        ) return null

        return current.copy(
            endedAtUtc = at,
            endOdometerKm = evidence.odometerKm,
            endSocPercent = evidence.socPercent,
            status = "COMPLETED"
        ).also { active = null }
    }

    @Synchronized
    fun recover(record: TripRecord) {
        require(record.endedAtUtc == null && record.status == "ACTIVE")
        active = record.copy()
    }

    @Synchronized
    fun current(): TripRecord? = active
}
