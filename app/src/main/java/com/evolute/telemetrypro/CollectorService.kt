package com.evolute.telemetrypro

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.content.pm.ServiceInfo
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import com.evolute.telemetrypro.data.ApiClient
import com.evolute.telemetrypro.data.KeystoreTokenStore
import com.evolute.telemetrypro.data.RangeEstimator
import com.evolute.telemetrypro.data.SnapshotDb
import com.evolute.telemetrypro.data.TripRecorder
import kotlinx.coroutines.*
import org.json.JSONObject
import java.io.IOException

/** Polling and token refresh use the exact verified EVACONNECT Python bridge from build 273. */
class CollectorService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var pollJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification("Ожидание подключения EVACONNECT"), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIFICATION_ID, notification("Ожидание подключения EVACONNECT"))
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "STOP") {
            pollJob?.cancel()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == "ENABLE_GPS") {
            getSharedPreferences(ROUTE_PREFS, MODE_PRIVATE).edit().putBoolean(ROUTE_ENABLED, true).apply()
        }
        if (intent?.action == "DISABLE_GPS") {
            getSharedPreferences(ROUTE_PREFS, MODE_PRIVATE).edit().putBoolean(ROUTE_ENABLED, false).apply()
        }
        if (pollJob?.isActive == true) return START_STICKY

        pollJob = scope.launch {
            val tokenStore = KeystoreTokenStore(this@CollectorService)
            val db = SnapshotDb.get(this@CollectorService)
            val estimator = RangeEstimator()
            val tripRecorder = TripRecorder()
            db.recentSamples().forEach(estimator::add)
            try {
                if (!Python.isStarted()) Python.start(AndroidPlatform(applicationContext))
                val bridge = Python.getInstance().getModule("evaconnect_android")
                while (isActive) {
                    try {
                        val saved = tokenStore.get() ?: throw IOException("Сначала выполните вход по SMS")
                        val routeOptIn = getSharedPreferences(ROUTE_PREFS, MODE_PRIVATE)
                            .getBoolean(ROUTE_ENABLED, false)
                        val raw = bridge.callAttr(
                            "fetch_telemetry", saved.access, saved.refresh, routeOptIn
                        ).toString()
                        val result = JSONObject(raw)

                        // EVACONNECT rotates refresh tokens; persist the returned pair as build 273 does.
                        val access = result.optString("access_token", saved.access).ifBlank { saved.access }
                        val refresh = result.optString("refresh_token", saved.refresh).ifBlank { saved.refresh }
                        if (access != saved.access || refresh != saved.refresh) {
                            tokenStore.save(saved.copy(access = access, refresh = refresh))
                        }
                        if (!result.optBoolean("ok", false)) {
                            throw IOException(result.optString("error", "EVACONNECT не вернул телеметрию"))
                        }

                        // Keep the complete API sensor object returned by the build 273 bridge.
                        val rawSensors = result.optString("sensors_json", "{}")
                        val fullResponse = JSONObject(rawSensors)
                        val sensorObject = fullResponse.optJSONObject("sensors") ?: fullResponse
                        val sensors = buildMap {
                            val keys = sensorObject.keys()
                            while (keys.hasNext()) {
                                val key = keys.next()
                                val value = sensorObject.opt(key)
                                if (value != null && value != JSONObject.NULL) put(key, value.toString())
                            }
                        }.toMutableMap()
                        // Coordinates are excluded from raw API JSON and reintroduced only
                        // through the shared EVACONNECT opt-in geo projection.
                        val geoObject = JSONObject(result.optString("geo_json", "{}"))
                        listOf("lat", "lon", "course").forEach { key ->
                            val value = geoObject.opt(key)
                            if (value != null && value != JSONObject.NULL) {
                                sensors[key] = value.toString()
                            }
                        }
                        val telemetry = ApiClient.Telemetry(
                            soc = result.getDouble("soc"),
                            odometer = result.getDouble("odometer"),
                            stockRange = if (result.isNull("stock_range")) null else result.getDouble("stock_range"),
                            online = result.optBoolean("online", false),
                            ready = result.optBoolean("ready", false),
                            updatedAt = result.optString("updated_at").takeIf { it.isNotBlank() && it != "null" },
                            sensors = sensors
                        )

                        val charging = telemetry.sensors["isChargingGunInserted"]?.let {
                            it.equals("true", true) || it == "1"
                        } == true
                        val now = System.currentTimeMillis()
                        tripRecorder.record(db, telemetry, charging, now)
                        db.insert(telemetry, charging)
                        recordVehicleRoutePoint(db, telemetry, charging, now)
                        estimator.add(RangeEstimator.Sample(telemetry.odometer, telemetry.soc, now, charging))
                        val range = estimator.estimate(telemetry.soc, telemetry.stockRange)
                        val rangeText = range?.let { " • запас ~${it.rangeKm.toInt()} км" }.orEmpty()
                        val success = "Снимок EVACONNECT записан • SOC ${telemetry.soc.toInt()}% • ${"%.1f".format(telemetry.odometer)} км"
                        updateNotification(success + rangeText)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        val reason = e.message?.replace(Regex("[\\r\\n\\t]+"), " ")?.take(160)
                            ?: e.javaClass.simpleName
                        updateNotification("EVACONNECT: $reason")
                    }
                    val routeActive = getSharedPreferences(ROUTE_PREFS, MODE_PRIVATE)
                        .getBoolean(ROUTE_ENABLED, false) &&
                        db.activeTrip()?.status == "active"
                    delay(if (routeActive) 10_000L else 30_000L)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                updateNotification("Не удалось запустить EVACONNECT: ${e.message?.take(110) ?: e.javaClass.simpleName}")
            }
        }
        return START_STICKY
    }


    private fun recordVehicleRoutePoint(
        db: SnapshotDb,
        telemetry: ApiClient.Telemetry,
        charging: Boolean,
        capturedAtMs: Long
    ) {
        val enabled = getSharedPreferences(ROUTE_PREFS, MODE_PRIVATE)
            .getBoolean(ROUTE_ENABLED, false)
        if (!enabled || !telemetry.online || !telemetry.ready || charging) return

        val trip = db.activeTrip()?.takeIf { it.status == "active" } ?: return
        val latitude = sensorNumber(telemetry.sensors["lat"])?.takeIf { it in -90.0..90.0 } ?: return
        val longitude = sensorNumber(telemetry.sensors["lon"])?.takeIf { it in -180.0..180.0 } ?: return
        val course = sensorNumber(telemetry.sensors["course"])?.takeIf { it in 0.0..360.0 }

        db.insertTripRoutePoint(
            tripId = trip.id,
            capturedMs = capturedAtMs,
            latitude = latitude,
            longitude = longitude,
            accuracyMeters = null,
            speedMetersPerSecond = null,
            courseDegrees = course,
            sourceUpdatedAt = telemetry.updatedAt
        )
    }

    private fun sensorNumber(raw: String?): Double? =
        raw?.toDoubleOrNull()?.takeIf { it.isFinite() }

    override fun onTimeout(startId: Int, fgsType: Int) {
        // Android 15+ dataSync foreground-service quota; MainActivity restarts collection on return.
        pollJob?.cancel()
        stopSelf(startId)
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= 26) getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Сбор телеметрии", NotificationManager.IMPORTANCE_LOW))
    }

    @Suppress("DEPRECATION")
    private fun notification(text: String): Notification {
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL) else Notification.Builder(this)
        return builder.setContentTitle("Evolute Telemetry Pro").setContentText(text)
            .setSmallIcon(android.R.drawable.stat_notify_sync).setOngoing(true).build()
    }

    private fun updateNotification(text: String) {
        getSharedPreferences("collector_status", MODE_PRIVATE).edit()
            .putString("last_status", text).putLong("updated_at", System.currentTimeMillis()).apply()
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(text))
    }

    override fun onDestroy() {
        pollJob?.cancel()
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "evolute_telemetry_pro"
        private const val NOTIFICATION_ID = 821
        private const val ROUTE_PREFS = "gps_route_settings"
        private const val ROUTE_ENABLED = "enabled"
    }
}
