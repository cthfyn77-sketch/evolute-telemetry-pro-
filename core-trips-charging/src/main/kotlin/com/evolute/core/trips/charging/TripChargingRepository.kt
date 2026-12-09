package com.evolute.core.trips.charging

import com.evolute.core.contracts.ChargingSessionRecord
import com.evolute.core.contracts.TripRecord

/**
 * Durable boundary for lifecycle state. Implementations must commit each record atomically
 * and return the most recent active record during process recreation.
 */
interface TripChargingRepository {
    fun loadActiveTrip(): TripRecord?
    fun saveTrip(record: TripRecord)
    fun loadTrips(): List<TripRecord>

    fun loadActiveChargingSession(): ChargingSessionRecord?
    fun saveChargingSession(record: ChargingSessionRecord)
    fun loadChargingSessions(): List<ChargingSessionRecord>
}
