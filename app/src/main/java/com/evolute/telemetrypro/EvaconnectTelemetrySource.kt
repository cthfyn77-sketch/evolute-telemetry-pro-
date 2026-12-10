package com.evolute.telemetrypro
import android.content.Context
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import com.evolute.core.collection.CollectionSourceException
import com.evolute.core.collection.PollingFailureCategory
import com.evolute.core.collection.TelemetrySource
import com.evolute.core.contracts.RawObservation
import com.evolute.telemetrypro.data.KeystoreTokenStore
import org.json.JSONObject
import java.security.MessageDigest
import java.time.Instant
import java.time.OffsetDateTime

class EvaconnectTelemetrySource(context:Context,private val tokenStore:KeystoreTokenStore):TelemetrySource {
 private val appContext=context.applicationContext
 override fun read():RawObservation {
  val saved=tokenStore.get() ?: throw CollectionSourceException(PollingFailureCategory.AUTHENTICATION,"AUTH_REQUIRED")
  if(!Python.isStarted()) Python.start(AndroidPlatform(appContext))
  val raw=Python.getInstance().getModule("evaconnect_android").callAttr("fetch_telemetry",saved.access,saved.refresh).toString()
  val result=JSONObject(raw)
  val access=result.optString("access_token",saved.access).ifBlank{saved.access}
  val refresh=result.optString("refresh_token",saved.refresh).ifBlank{saved.refresh}
  if(access!=saved.access || refresh!=saved.refresh) tokenStore.save(saved.copy(access=access,refresh=refresh))
  if(!result.optBoolean("ok",false)) {
   val category=runCatching{PollingFailureCategory.valueOf(result.optString("error_category","CONNECTION"))}.getOrDefault(PollingFailureCategory.CONNECTION)
   throw CollectionSourceException(category,result.optString("error","EVACONNECT_TELEMETRY_FAILED"))
  }
  val soc=result.optDouble("soc",Double.NaN)
  val odometer=result.optDouble("odometer",Double.NaN)
  val stockRange=if(result.isNull("stock_range")) null else result.optDouble("stock_range",Double.NaN).takeIf{it.isFinite()}
  val online=result.optBoolean("online",false)
  val readyValue=result.opt("ready")
  val ready=if(readyValue is Boolean) readyValue.toString() else ""
  val updatedAt=result.optString("updated_at").takeIf{it.isNotBlank()}
  val payloadJson=result.optString("sensors_json","{}")
  val captured=Instant.now()
  val measured=updatedAt?.let(::parseInstant)
  val values=mapOf("soc" to soc.toString(),"odometer" to odometer.toString(),"stock_range" to (stockRange?.toString() ?: ""),"online" to online.toString(),"ready" to ready,"updated_at" to (updatedAt ?: ""))
  val digest=sha256(values.toSortedMap().toString()+"|"+payloadJson)
  val sourceId="evaconnect-primary-vehicle"
  val observationId=sha256(sourceId+"|"+(measured?.toString() ?: captured.toString())+"|"+digest)
  return RawObservation(observationId,sourceId,"evaconnect-telemetry-v1",measured,captured,captured,values,digest,payloadJson)
 }
 private fun parseInstant(value:String):Instant?=runCatching{Instant.parse(value)}.getOrNull() ?: runCatching{OffsetDateTime.parse(value).toInstant()}.getOrNull()
 private fun sha256(value:String):String=MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8)).joinToString(""){"%02x".format(it)}
}
