package com.evolute.core.data
import com.evolute.core.contracts.*
interface ObservationRepository { fun append(observation:RawObservation):CoreResult<RawObservation>; fun find(observationId:String):RawObservation?; fun latest(sourceId:String):RawObservation? }
class InMemoryObservationRepository:ObservationRepository {
 private val lock=Any(); private val observations=linkedMapOf<String,RawObservation>()
 override fun append(observation:RawObservation):CoreResult<RawObservation> = synchronized(lock) {
  if(observation.observationId.isBlank() || observation.sourceId.isBlank() || observation.payloadDigest.isBlank()) return@synchronized CoreResult.Rejected(CoreError(CoreErrorCode.VALIDATION_ERROR,"RAW_OBSERVATION_INVALID"))
  val existing=observations[observation.observationId]
  if(existing!=null) {
   if(existing.payloadDigest==observation.payloadDigest) return@synchronized CoreResult.Success(existing)
   return@synchronized CoreResult.Rejected(CoreError(CoreErrorCode.INTEGRITY_ERROR,"RAW_ID_DIGEST_CONFLICT"))
  }
  observations[observation.observationId]=observation.copy(values=observation.values.toMap())
  CoreResult.Success(observations.getValue(observation.observationId))
 }
 override fun find(observationId:String):RawObservation?=synchronized(lock){observations[observationId]}
 override fun latest(sourceId:String):RawObservation?=synchronized(lock){observations.values.lastOrNull{it.sourceId==sourceId}}
}
