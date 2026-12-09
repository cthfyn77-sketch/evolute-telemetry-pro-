package com.evolute.core.presentation
import com.evolute.core.contracts.FreshnessStatus
import java.time.Duration
import java.time.Instant
class FreshnessEvaluator(private val freshSeconds:Long=45,private val staleSeconds:Long=180) {
 fun evaluate(measuredAtUtc:Instant?,now:Instant):FreshnessStatus {
  if(measuredAtUtc==null) return FreshnessStatus.UNKNOWN
  val age=Duration.between(measuredAtUtc,now).seconds
  if(age<0) return FreshnessStatus.UNKNOWN
  return when { age<=freshSeconds->FreshnessStatus.FRESH; age<=staleSeconds->FreshnessStatus.STALE; else->FreshnessStatus.TOO_OLD }
 }
}
