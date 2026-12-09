package com.evolute.core.trips.charging
import com.evolute.core.contracts.ChargingSessionRecord
import java.time.Instant
import java.util.UUID
class ChargingSessionTracker {
 private var active:ChargingSessionRecord?=null
 @Synchronized fun cableConnected(at:Instant):ChargingSessionRecord { active?.let{return it}; return ChargingSessionRecord(UUID.randomUUID().toString(),at,null,null,null,"CONNECTED").also{active=it} }
 @Synchronized fun energyStarted(at:Instant):ChargingSessionRecord? { val c=active?:return null; return c.copy(firstEnergyAtUtc=c.firstEnergyAtUtc?:at,lastEnergyAtUtc=at,status="ENERGY_ACTIVE").also{active=it} }
 @Synchronized fun energyStopped(at:Instant):ChargingSessionRecord? { val c=active?:return null; return c.copy(lastEnergyAtUtc=at,status="CONNECTED").also{active=it} }
 @Synchronized fun cableDisconnected(at:Instant):ChargingSessionRecord? { val c=active?:return null; return c.copy(cableDisconnectedAtUtc=at,status="COMPLETED").also{active=null} }
 @Synchronized fun current():ChargingSessionRecord?=active
}
