package com.evolute.telemetrypro
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.IBinder
import com.evolute.core.collection.CollectionManager
import com.evolute.core.contracts.*
import com.evolute.telemetrypro.data.*
import kotlinx.coroutines.*
import org.json.JSONObject

/** Android service executes collection; Core Collection Manager owns the poll/retry policy. */
class CollectorService : Service() {
 private val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
 private var pollJob:Job?=null
 override fun onBind(intent:Intent?):IBinder?=null
 override fun onCreate(){super.onCreate();createChannel();startForeground(NOTIFICATION_ID,notification("Ожидание подключения EVACONNECT"))}
 override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int {
  if(intent?.action=="STOP"){pollJob?.cancel();stopForeground(STOP_FOREGROUND_REMOVE);stopSelf();return START_NOT_STICKY}
  if(pollJob?.isActive==true)return START_STICKY
  pollJob=scope.launch {
   val tokenStore=KeystoreTokenStore(this@CollectorService)
   val database=SnapshotDb.get(this@CollectorService)
   val manager=CollectionManager(EvaconnectTelemetrySource(applicationContext,tokenStore),database,VehicleObservationQualityEvaluator())
   while(isActive) {
    val result=manager.collectOnce()
    when(result) {
     is CoreResult.Success -> {
      val receipt=result.value
      when {
       receipt.duplicate -> { CollectionDiagnostics.record(this@CollectorService,"Повторное наблюдение пропущено",null);updateNotification("Телеметрия не изменилась • повтор пропущен") }
       receipt.quality.status==DataQualityStatus.INVALID -> {
        val message="Наблюдение сохранено в RAW, но исключено из аналитики: ${receipt.quality.reasons.joinToString()}"
        CollectionDiagnostics.record(this@CollectorService,message,false);updateNotification(message)
       }
       else -> {
        val raw=receipt.observation
        val root=JSONObject(raw.payloadJson)
        val sensorObject=root.optJSONObject("sensors")?:root
        val sensors=buildMap {
         val keys=sensorObject.keys()
         while(keys.hasNext()) { val key=keys.next();val value=sensorObject.opt(key);put(key,if(value is JSONObject || value is org.json.JSONArray)value.toString() else value?.toString().orEmpty()) }
        }
        val snapshot=TelemetrySnapshot(
         soc=raw.values.getValue("soc").toDouble(),
         odometer=raw.values.getValue("odometer").toDouble(),
         stockRange=raw.values["stock_range"]?.toDoubleOrNull(),
         online=raw.values["online"]=="true",
         ready=raw.values["ready"]?.toBooleanStrictOrNull(),
         updatedAt=raw.values["updated_at"]?.takeIf{it.isNotBlank()},
         sensors=sensors,rawSensorsJson=raw.payloadJson
        )
        val charging=ChargingCableStateParser.parse(snapshot.sensors)
        database.insert(snapshot,charging)
        val message="Снимок EVACONNECT записан • SOC ${snapshot.soc.toInt()}% • ${"%.1f".format(snapshot.odometer)} км"
        CollectionDiagnostics.record(this@CollectorService,message,true);updateNotification(message)
       }
      }
     }
     is CoreResult.Failure -> {
      val message=when(result.error.messageCode) {
       "SOURCE_AUTHENTICATION" -> "Требуется повторная авторизация EVACONNECT"
       "SOURCE_SERVER" -> "Сервер EVACONNECT временно недоступен"
       "SOURCE_RATE_LIMITED" -> "EVACONNECT ограничил частоту запросов"
       "SOURCE_INVALID_DATA" -> "EVACONNECT вернул некорректные данные"
       else -> "Ошибка связи с EVACONNECT"
      }
      CollectionDiagnostics.record(this@CollectorService,message,false);updateNotification(message)
     }
     is CoreResult.Rejected -> { val message="Сбор отклонён: ${result.error.messageCode}";CollectionDiagnostics.record(this@CollectorService,message,false);updateNotification(message) }
     is CoreResult.Pending -> updateNotification("Сбор ожидает завершения")
     is CoreResult.Unknown -> updateNotification("Результат сбора неизвестен; требуется сверка")
    }
    val delayMs=manager.delayAfter(result)
    if(delayMs==null){updateNotification("Опрос приостановлен до повторной авторизации");break}
    delay(delayMs)
   }
  }
  return START_STICKY
 }
 override fun onTimeout(startId:Int,fgsType:Int){pollJob?.cancel();stopSelf(startId)}
 private fun createChannel(){if(Build.VERSION.SDK_INT>=26)getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(CHANNEL,"Сбор телеметрии",NotificationManager.IMPORTANCE_LOW))}
 @Suppress("DEPRECATION") private fun notification(text:String):Notification {
  val builder=if(Build.VERSION.SDK_INT>=26)Notification.Builder(this,CHANNEL) else Notification.Builder(this)
  return builder.setContentTitle("Evolute Telemetry Pro").setContentText(text).setSmallIcon(android.R.drawable.stat_notify_sync).setOngoing(true).build()
 }
 private fun updateNotification(text:String) {
  getSharedPreferences("collector_status",MODE_PRIVATE).edit().putString("last_status",text).putLong("updated_at",System.currentTimeMillis()).apply()
  getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID,notification(text))
 }
 override fun onDestroy(){pollJob?.cancel();scope.cancel();super.onDestroy()}
 companion object { private const val CHANNEL="evolute_telemetry_pro";private const val NOTIFICATION_ID=821 }
}
