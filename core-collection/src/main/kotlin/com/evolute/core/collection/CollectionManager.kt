package com.evolute.core.collection
import com.evolute.core.contracts.*
import com.evolute.core.data.ObservationRepository
import java.util.concurrent.atomic.AtomicBoolean

fun interface TelemetrySource { fun read():RawObservation }
fun interface ObservationQualityEvaluator { fun assess(observation:RawObservation):DataQualityAssessment }

class CollectionManager(
 private val source:TelemetrySource,
 private val repository:ObservationRepository,
 private val qualityEvaluator:ObservationQualityEvaluator,
 private val pollingPolicy:AdaptivePollingPolicy=AdaptivePollingPolicy()
) {
 private val polling=AtomicBoolean(false)
 fun collectOnce():CoreResult<Pair<RawObservation,DataQualityAssessment>> {
  if(!polling.compareAndSet(false,true)) return CoreResult.Rejected(CoreError(CoreErrorCode.CONFLICT,"COLLECTION_ALREADY_RUNNING"))
  try {
   val raw=source.read()
   val persisted=repository.append(raw)
   if(persisted !is CoreResult.Success) return when(persisted) {
    is CoreResult.Rejected->persisted
    is CoreResult.Failure->persisted
    is CoreResult.Pending->persisted
    is CoreResult.Unknown->persisted
    is CoreResult.Success->error("unreachable")
   }
   return CoreResult.Success(persisted.value to qualityEvaluator.assess(persisted.value))
  } catch (_:Exception) {
   return CoreResult.Failure(CoreError(CoreErrorCode.UNAVAILABLE,"TELEMETRY_SOURCE_READ_FAILED"))
  } finally { polling.set(false) }
 }
 fun delayAfterSuccess():Long=pollingPolicy.onSuccess()
 fun delayAfterFailure(category:PollingFailureCategory,retryAfterMs:Long?=null):Long?=pollingPolicy.onFailure(category,retryAfterMs)
}
