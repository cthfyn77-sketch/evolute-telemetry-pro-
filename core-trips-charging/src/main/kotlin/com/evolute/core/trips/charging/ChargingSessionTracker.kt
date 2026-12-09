package com.evolute.core.trips.charging

import com.evolute.core.contracts.ChargingSessionRecord
import java.time.Instant
import java.util.UUID

class ChargingSessionTracker(
    private val repository: TripChargingRepository? = null
) {
    private var active: ChargingSessionRecord? = repository?.loadActiveChargingSession()

    @Synchronized
    fun cableConnected(at: Instant): ChargingSessionRecord {
        active?.let { return it }
        val connected = ChargingSessionRecord(
            UUID.randomUUID().toString(), at, null, null, null, "CONNECTED"
        )
        repository?.saveChargingSession(connected)
        active = connected
        return connected
    }

    @Synchronized
    fun energyStarted(at: Instant): ChargingSessionRecord? {
        val current = active ?: return null
        val updated = current.copy(
            firstEnergyAtUtc = current.firstEnergyAtUtc ?: at,
            lastEnergyAtUtc = at,
            status = "ENERGY_ACTIVE"
        )
        repository?.saveChargingSession(updated)
        active = updated
        return updated
    }

    @Synchronized
    fun energyStopped(at: Instant): ChargingSessionRecord? {
        val current = active ?: return null
        val updated = current.copy(lastEnergyAtUtc = at, status = "CONNECTED")
        repository?.saveChargingSession(updated)
        active = updated
        return updated
    }

    @Synchronized
    fun cableDisconnected(at: Instant): ChargingSessionRecord? {
        val current = active ?: return null
        val completed = current.copy(cableDisconnectedAtUtc = at, status = "COMPLETED")
        repository?.saveChargingSession(completed)
        active = null
        return completed
    }

    @Synchronized
    fun recover(record: ChargingSessionRecord) {
        require(record.cableDisconnectedAtUtc == null && record.status != "COMPLETED")
        val recovered = record.copy()
        repository?.saveChargingSession(recovered)
        active = recovered
    }

    @Synchronized
    fun current(): ChargingSessionRecord? = active
}
