package com.evolute.core.trips.charging
import java.time.Duration
import java.time.Instant

/** Trip-Charge-Trip is a relationship, not a merge of entity IDs or time boundaries. */
object TripChargeLinker {
 fun shouldLink(
  tripStoppedAt:Instant,
  chargingStartedAt:Instant,
  chargingEndedAt:Instant,
  movementReadyAt:Instant?,
  readyConfirmed:Boolean
 ):Boolean {
  val chargeDelay=Duration.between(tripStoppedAt,chargingStartedAt)
  val resumeDelay=movementReadyAt?.let{Duration.between(chargingEndedAt,it)}
  return !chargeDelay.isNegative && chargeDelay<=Duration.ofMinutes(15) &&
   readyConfirmed && resumeDelay!=null && !resumeDelay.isNegative &&
   resumeDelay<=Duration.ofMinutes(10)
 }
}
