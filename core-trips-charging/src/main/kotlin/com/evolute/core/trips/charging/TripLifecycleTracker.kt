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

class TripLifecycleTracker(
    private val repository: TripChargingRepository? = null
) {
    private var active: TripRecord? = repository?.loadActiveTrip()

    @Synchronized
    fun observeStart(evidence: TripStartEvidence, at: Instant): TripRecord? {
        if (active != null ||
            evidence.ignitionOn != true ||
            evidence.parked != false ||
            !evidence.odometerKm.isFinite() ||
            evidence.odometerKm < 0.0
        ) return null

        val started = TripRecord(
            UUID.randomUUID().toString(), at, null, evidence.odometerKm,
            null, evidence.socPercent, null, "ACTIVE"
        )
        repository?.saveTrip(started)
        active = started
        return started
    }

    @Synchronized
    fun observeStop(evidence: TripStopEvidence, at: Instant): TripRecord? {
        val current = active ?: return null
        if (evidence.parked != true ||
            !evidence.odometerKm.isFinite() ||
            evidence.odometerKm < current.startOdometerKm
        ) return null

        val completed = current.copy(
            endedAtUtc = at,
            endOdometerKm = evidence.odometerKm,
            endSocPercent = evidence.socPercent,
            status = "COMPLETED"
        )
        repository?.saveTrip(completed)
        active = null
        return completed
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
