package com.evolute.core.collection
import com.evolute.core.contracts.*
import com.evolute.core.data.ObservationRepository
import java.util.concurrent.atomic.AtomicBoolean

fun interface TelemetrySource { fun read():RawObservation }
fun interface ObservationQualityEvaluator { fun assess(observation:RawObservation):DataQualityAssessment }
data class CollectionReceipt(val observation:RawObservation,val quality:DataQualityAssessment,val duplicate:Boolean)
class CollectionSourceException(val category:PollingFailureCategory,val reasonCode:String):RuntimeException(reasonCode)

class CollectionManager(
 private val source:TelemetrySource,
 private val repository:ObservationRepository,
 private val qualityEvaluator:ObservationQualityEvaluator,
 private val pollingPolicy:AdaptivePollingPolicy=AdaptivePollingPolicy()
) {
 private val polling=AtomicBoolean(false)
 fun collectOnce():CoreResult<CollectionReceipt> {
  if(!polling.compareAndSet(false,true)) return CoreResult.Rejected(CoreError(CoreErrorCode.CONFLICT,"COLLECTION_ALREADY_RUNNING"))
  try {
   val raw=source.read()
   val duplicate=repository.find(raw.observationId)!=null
   val persisted=repository.append(raw)
   if(persisted !is CoreResult.Success) return when(persisted) {
    is CoreResult.Rejected->persisted
    is CoreResult.Failure->persisted
    is CoreResult.Pending->persisted
    is CoreResult.Unknown->persisted
    is CoreResult.Success->error("unreachable")
   }
   return CoreResult.Success(CollectionReceipt(persisted.value,qualityEvaluator.assess(persisted.value),duplicate))
  } catch (e:CollectionSourceException) {
   return CoreResult.Failure(CoreError(
    CoreErrorCode.UNAVAILABLE,
    "SOURCE_${e.category.name}",
    diagnosticCode = e.reasonCode.takeIf { it.matches(Regex("[A-Z0-9_]{1,80}")) }
   ))
  } catch (_:Exception) {
   return CoreResult.Failure(CoreError(
    CoreErrorCode.UNAVAILABLE,
    "SOURCE_CONNECTION",
    diagnosticCode = "SOURCE_UNEXPECTED_EXCEPTION"
   ))
  } finally { polling.set(false) }
 }
 fun delayAfter(result:CoreResult<CollectionReceipt>):Long?=when(result) {
  is CoreResult.Success->pollingPolicy.onSuccess()
  is CoreResult.Failure->{
   val category=result.error.messageCode.removePrefix("SOURCE_").let{runCatching{PollingFailureCategory.valueOf(it)}.getOrDefault(PollingFailureCategory.CONNECTION)}
   pollingPolicy.onFailure(category)
  }
  is CoreResult.Rejected->pollingPolicy.onFailure(PollingFailureCategory.INVALID_DATA)
  is CoreResult.Pending->pollingPolicy.normalIntervalMs
  is CoreResult.Unknown->pollingPolicy.onFailure(PollingFailureCategory.CONNECTION)
 }
}
