package com.evolute.core.trips.charging

import com.evolute.core.contracts.ChargingSessionRecord
import java.time.Instant
import java.util.UUID

class ChargingSessionTracker(
    private val repository: TripChargingRepository? = null
) {
    private var active: ChargingSessionRecord? = repository?.loadActiveChargingSession()
    private var previousCableInserted: Boolean? = null
    private var previousSocPercent: Double? = null
    private var previousBatteryTemperatureC: Double? = null

    /**
     * Consume consecutive online vehicle observations. Cable insertion owns session
     * boundaries; a measurable SOC rise while connected is the only evidence used
     * to mark energy transfer. Unknown/offline observations break adjacency but do
     * not end a persisted cable session.
     */
    @Synchronized
    fun observeTelemetry(
        cableInserted: Boolean?,
        socPercent: Double?,
        at: Instant,
        batteryTemperatureC: Double? = null
    ): ChargingSessionRecord? {
        if (cableInserted == null) {
            previousCableInserted = null
            previousSocPercent = null
            previousBatteryTemperatureC = null
            return active
        }

        val validSoc = socPercent?.takeIf { it.isFinite() && it in 0.0..100.0 }
        val validTemperature = batteryTemperatureC?.takeIf { it.isFinite() }
        if (cableInserted) {
            if (active == null) cableConnected(at)
            val previousSoc = previousSocPercent
            if (previousCableInserted == true && previousSoc != null && validSoc != null &&
                validSoc - previousSoc >= MIN_SOC_INCREASE_PERCENT
            ) {
                energyStarted(at, previousBatteryTemperatureC, validTemperature)
            }
        } else {
            cableDisconnected(at)
        }

        previousCableInserted = cableInserted
        previousSocPercent = if (cableInserted) validSoc else null
        previousBatteryTemperatureC = if (cableInserted) validTemperature else null
        return active
    }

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
    fun energyStarted(
        at: Instant,
        batteryTemperatureBeforeC: Double? = null,
        batteryTemperatureAtC: Double? = null
    ): ChargingSessionRecord? {
        val current = active ?: return null
        val updated = current.copy(
            firstEnergyAtUtc = current.firstEnergyAtUtc ?: at,
            lastEnergyAtUtc = at,
            status = "ENERGY_ACTIVE",
            batteryTemperatureBeforeC = if (current.firstEnergyAtUtc == null) {
                batteryTemperatureBeforeC?.takeIf { it.isFinite() }
            } else current.batteryTemperatureBeforeC,
            batteryTemperatureAfterC = batteryTemperatureAtC?.takeIf { it.isFinite() }
                ?: current.batteryTemperatureAfterC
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

    private companion object {
        const val MIN_SOC_INCREASE_PERCENT = 0.05
    }
}
