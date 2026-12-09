package com.evolute.core.contracts
import java.time.Instant
enum class DataQualityStatus { VALID, SUSPECT, INVALID, MISSING, STALE, UNKNOWN }
enum class FreshnessStatus { FRESH, STALE, TOO_OLD, UNKNOWN }
enum class PresentationStatus { AVAILABLE, UNAVAILABLE, LOADING, ERROR, STALE }
data class RawObservation(val observationId:String,val sourceId:String,val schemaVersion:String,val measuredAtUtc:Instant?,val capturedAtUtc:Instant,val storedAtUtc:Instant,val values:Map<String,String>,val payloadDigest:String,val payloadJson:String="")
data class DataQualityAssessment(val observationId:String,val status:DataQualityStatus,val assessedAtUtc:Instant,val reasons:Set<String> = emptySet(),val fieldStatuses:Map<String,DataQualityStatus> = emptyMap())
data class RangeInterval(val distanceKm:Double,val socDropPercent:Double,val quality:DataQualityStatus,val containsCharging:Boolean=false,val odometerRollback:Boolean=false,val telemetryGap:Boolean=false,val stationarySocDrop:Boolean=false)
data class RangeEstimate(val rangeKm:Double?,val source:String,val validIntervalCount:Int,val calculatedAtUtc:Instant,val quality:DataQualityStatus)
data class MetricPresentation(val metricId:String,val value:Double?,val unit:String,val measuredAtUtc:Instant?,val capturedAtUtc:Instant,val ageSeconds:Long?,val quality:DataQualityStatus,val freshness:FreshnessStatus,val status:PresentationStatus,val unavailableReason:String?=null,val definitionVersion:String)
data class TripRecord(val tripId:String,val startedAtUtc:Instant,val endedAtUtc:Instant?,val startOdometerKm:Double?,val endOdometerKm:Double?,val startSocPercent:Double?,val endSocPercent:Double?,val status:String)
data class ChargingSessionRecord(
    val sessionId: String,
    val cableConnectedAtUtc: Instant,
    val cableDisconnectedAtUtc: Instant?,
    val firstEnergyAtUtc: Instant?,
    val lastEnergyAtUtc: Instant?,
    val status: String,
    val batteryTemperatureBeforeC: Double? = null,
    val batteryTemperatureAfterC: Double? = null
)
data class CoreEvent(val eventId:String,val eventType:String,val occurredAtUtc:Instant,val componentId:String,val componentVersion:String,val correlationId:String?,val payload:Map<String,String>)
data class AuditRecord(val auditId:String,val operationId:String,val action:String,val actorId:String,val occurredAtUtc:Instant,val outcome:String,val details:Map<String,String> = emptyMap())
