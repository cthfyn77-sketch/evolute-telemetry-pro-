package com.evolute.core.trips.charging

import com.evolute.core.contracts.TripRecord
import java.time.Instant
import java.util.UUID

data class TripStartEvidence(
    val ignitionOn: Boolean?,
    val parked: Boolean?,
    val odometerKm: Double,
    val socPercent: Double?
)

data class TripStopEvidence(
    val ignitionOn: Boolean?,
    val parked: Boolean?,
    val odometerKm: Double,
    val socPercent: Double?
)

/** Trip boundaries are driven only by ignition and parking state; GPS and READY are not used. */
class TripLifecycleTracker {
    private var active: TripRecord? = null

    @Synchronized
    fun observeStart(evidence: TripStartEvidence, at: Instant): TripRecord? {
        if (active != null || evidence.ignitionOn != true || evidence.parked != false ||
            !evidence.odometerKm.isFinite() || evidence.odometerKm < 0.0
        ) return null
        return TripRecord(
            UUID.randomUUID().toString(), at, null, evidence.odometerKm,
            null, evidence.socPercent, null, "ACTIVE"
        ).also { active = it }
    }

    @Synchronized
    fun observeStop(evidence: TripStopEvidence, at: Instant): TripRecord? {
        val current = active ?: return null
        if (!(evidence.ignitionOn == false || evidence.parked == true) ||
            !evidence.odometerKm.isFinite() || evidence.odometerKm < current.startOdometerKm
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