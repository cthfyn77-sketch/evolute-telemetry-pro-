package com.evolute.telemetrypro

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.IBinder
import com.evolute.core.contracts.*
import com.evolute.telemetrypro.data.ExternalHistoryBackupStore
import kotlinx.coroutines.*

/** Android owns foreground-service lifecycle; Core runtime owns the complete collection pipeline. */
class CollectorService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var pollJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        startForeground(NOTIFICATION_ID, notification("Ожидание подключения EvaAssist"))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "STOP") {
            pollJob?.cancel()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        if (pollJob?.isActive == true) return START_STICKY

        pollJob = scope.launch {
            val runtime = (application as EvoluteTelemetryApplication).coreRuntime
            while (isActive) {
                val processed = runtime.collectAndProcessOnce()
                if (processed.snapshotInserted || processed.stateSignalsProcessed) {
                    val backup = ExternalHistoryBackupStore.maybeCreateAutomatic(
                        this@CollectorService, runtime.backupManager
                    )
                    if (backup != null && !backup.success) {
                        getSharedPreferences("collector_status", MODE_PRIVATE).edit()
                            .putString("last_backup_status", backup.reasonCode)
                            .putLong("last_backup_attempt_at", System.currentTimeMillis())
                            .apply()
                    }
                }
                val result = processed.result
                when (result) {
                    is CoreResult.Success -> {
                        val receipt = result.value
                        when {
                            receipt.duplicate && !processed.snapshotInserted -> {
                                val message = "Повторное наблюдение сверено; дублирующий снимок не создан"
                                CollectionDiagnostics.record(this@CollectorService, message, null)
                                updateNotification(message)
                            }
                            receipt.quality.status == DataQualityStatus.INVALID -> {
                                val message = "RAW-наблюдение сохранено, но исключено из аналитики: ${receipt.quality.reasons.joinToString()}"
                                CollectionDiagnostics.record(this@CollectorService, message, false)
                                updateNotification(message)
                            }
                            processed.snapshot == null -> {
                                val message = if (processed.stateSignalsProcessed) {
                                    "Сигналы поездки/зарядки обработаны; SOC или одометр недоступны для аналитики"
                                } else {
                                    "RAW-наблюдение сохранено; недостаточно достоверных данных для нормализации"
                                }
                                CollectionDiagnostics.record(this@CollectorService, message, processed.stateSignalsProcessed)
                                updateNotification(message)
                            }
                            else -> {
                                val snapshot = requireNotNull(processed.snapshot)
                                val message = if (receipt.duplicate) {
                                    "RAW-наблюдение восстановлено в нормализованной истории • SOC ${snapshot.soc.toInt()}%"
                                } else {
                                    "Снимок EvaAssist записан через Core • SOC ${snapshot.soc.toInt()}% • ${"%.1f".format(snapshot.odometer)} км"
                                }
                                CollectionDiagnostics.record(this@CollectorService, message, snapshot.online)
                                updateNotification(message)
                            }
                        }
                    }
                    is CoreResult.Failure -> {
                        val message = when (result.error.messageCode) {
                            "SOURCE_AUTHENTICATION" -> "Требуется повторная авторизация EvaAssist"
                            "SOURCE_SERVER" -> "Сервер EvaAssist временно недоступен"
                            "SOURCE_RATE_LIMITED" -> "EvaAssist ограничил частоту запросов"
                            "SOURCE_INVALID_DATA" -> "EvaAssist вернул некорректные данные"
                            else -> "Ошибка связи с EvaAssist"
                        }
                        CollectionDiagnostics.record(
                            this@CollectorService, message, false, result.error.diagnosticCode
                        )
                        updateNotification(message)
                    }
                    is CoreResult.Rejected -> {
                        val message = "Сбор отклонён: ${result.error.messageCode}"
                        CollectionDiagnostics.record(this@CollectorService, message, false)
                        updateNotification(message)
                    }
                    is CoreResult.Pending -> updateNotification("Сбор ожидает завершения")
                    is CoreResult.Unknown -> updateNotification("Результат сбора неизвестен; требуется сверка")
                }
                val delayMs = runtime.collectionManager.delayAfter(result)
                if (delayMs == null) {
                    updateNotification("Опрос приостановлен до повторной авторизации")
                    break
                }
                delay(delayMs)
            }
        }
        return START_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        pollJob?.cancel()
        stopSelf(startId)
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL, "Сбор телеметрии", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    @Suppress("DEPRECATION")
    private fun notification(text: String): Notification {
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL) else Notification.Builder(this)
        return builder.setContentTitle("Evolute Telemetry Pro")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(text: String) {
        getSharedPreferences("collector_status", MODE_PRIVATE).edit()
            .putString("last_status", text)
            .putLong("updated_at", System.currentTimeMillis())
            .apply()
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
    }
}
