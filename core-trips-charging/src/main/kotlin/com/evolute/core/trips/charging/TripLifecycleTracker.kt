package com.evolute.core.trips.charging

import com.evolute.core.contracts.TripRecord
import java.time.Instant
import java.util.UUID

/**
 * Vehicle-side trip lifecycle. READY, movement distance thresholds and phone GPS are
 * deliberately not lifecycle gates: ignition ON + parking OFF starts a trip; parking ON ends it.
 */
data class TripStartEvidence(
    val ignitionOn: Boolean?,
    val parked: Boolean?,
    val odometerKm: Double,
    val socPercent: Double?
)

/** Parking ON is the explicit vehicle-side trip-end signal. */
data class TripStopEvidence(
    val parked: Boolean?,
    val odometerKm: Double,
    val socPercent: Double?
)

class TripLifecycleTracker {
    private var active: TripRecord? = null

    @Synchronized
    fun observeStart(evidence: TripStartEvidence, at: Instant): TripRecord? {
        if (active != null ||
            evidence.ignitionOn != true ||
            evidence.parked != false ||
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
        if (evidence.parked != true ||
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
