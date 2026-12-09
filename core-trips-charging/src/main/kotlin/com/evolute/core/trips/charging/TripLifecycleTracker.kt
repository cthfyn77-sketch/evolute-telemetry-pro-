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
    val odometerKm: Double?,
    val socPercent: Double?
)

/** Parking ON is the explicit vehicle-side trip-end signal. */
data class TripStopEvidence(
    val parked: Boolean?,
    val odometerKm: Double?,
    val socPercent: Double?
)

class TripLifecycleTracker(
    private val repository: TripChargingRepository? = null
) {
    private var active: TripRecord? = repository?.loadActiveTrip()

    @Synchronized
    fun observeStart(evidence: TripStartEvidence, at: Instant): TripRecord? {
        if (active != null ||
            evidence.ignitionOn != true ||
            evidence.parked != false
        ) return null

        val started = TripRecord(
            UUID.randomUUID().toString(), at, null, evidence.odometerKm?.takeIf { it.isFinite() && it >= 0.0 },
            null, evidence.socPercent?.takeIf { it.isFinite() && it in 0.0..100.0 }, null, "ACTIVE"
        )
        repository?.saveTrip(started)
        active = started
        return started
    }

    @Synchronized
    fun observeStop(evidence: TripStopEvidence, at: Instant): TripRecord? {
        val current = active ?: return null
        if (evidence.parked != true) return null

        val completed = current.copy(
            endedAtUtc = at,
            endOdometerKm = monotonicOdometer(current, evidence.odometerKm) ?: current.endOdometerKm,
            endSocPercent = evidence.socPercent?.takeIf { it.isFinite() && it in 0.0..100.0 } ?: current.endSocPercent,
            status = "COMPLETED"
        )
        repository?.saveTrip(completed)
        active = null
        return completed
    }


    /** Update active-trip metrics without changing its lifecycle state. */
    @Synchronized
    fun observeProgress(odometerKm: Double?, socPercent: Double?): TripRecord? {
        val current = active ?: return null
        val nextOdometer = monotonicOdometer(current, odometerKm) ?: current.endOdometerKm
        val nextSoc = socPercent?.takeIf { it.isFinite() && it in 0.0..100.0 } ?: current.endSocPercent
        val next = current.copy(endOdometerKm = nextOdometer, endSocPercent = nextSoc)
        if (next != current) {
            repository?.saveTrip(next)
            active = next
        }
        return active
    }

    private fun monotonicOdometer(current: TripRecord, candidate: Double?): Double? {
        val value = candidate?.takeIf { it.isFinite() && it >= 0.0 } ?: return null
        val previous = current.endOdometerKm ?: current.startOdometerKm
        return value.takeIf { previous == null || it >= previous }
    }

    @Synchronized
    fun recover(record: TripRecord) {
        require(record.endedAtUtc == null && record.status == "ACTIVE")
        val recovered = record.copy()
        repository?.saveTrip(recovered)
        active = recovered
    }

    @Synchronized
    fun current(): TripRecord? = active
}
