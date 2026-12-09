package com.evolute.core.trips.charging
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
class TripLifecycleTrackerTest {
 private val at=Instant.parse("2026-12-09T00:00:00Z")
 @Test fun startRequiresConfirmedReadyAndAtLeast500Meters() {
  val t=TripLifecycleTracker()
  assertNull(t.observeStart(TripStartEvidence(true,true,true,0.49,100.0,80.0),at))
  assertNull(t.observeStart(TripStartEvidence(false,true,true,0.6,100.0,80.0),at))
  assertNotNull(t.observeStart(TripStartEvidence(true,true,true,0.5,100.0,80.0),at))
 }
 @Test fun telemetryLossDoesNotEndTrip() {
  val t=TripLifecycleTracker()
  t.observeStart(TripStartEvidence(true,true,true,0.5,100.0,80.0),at)
  assertNull(t.observeStop(TripStopEvidence(false,101.0,79.0),at.plusSeconds(60)))
  assertNotNull(t.current())
 }
 @Test fun tripChargeTripUses15And10MinuteWindows() {
  val stopped=at;val charge=at.plusSeconds(15*60);val ended=charge.plusSeconds(3600)
  assertTrue(TripChargeLinker.shouldLink(stopped,charge,ended,ended.plusSeconds(600),true))
  assertFalse(TripChargeLinker.shouldLink(stopped,charge.plusSeconds(1),ended,ended.plusSeconds(600),true))
  assertFalse(TripChargeLinker.shouldLink(stopped,charge,ended,ended.plusSeconds(601),true))
 }
}
