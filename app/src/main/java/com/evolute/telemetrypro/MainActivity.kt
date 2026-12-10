package com.evolute.telemetrypro

import android.Manifest
import android.content.Intent
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.widget.Toast
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.Image
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.core.content.ContextCompat
import com.evolute.telemetrypro.data.TelemetrySnapshot
import com.evolute.core.contracts.MetricPresentation
import com.evolute.core.contracts.PresentationStatus
import com.evolute.telemetrypro.data.RangeSocResolver
import com.evolute.telemetrypro.data.BatteryHistoryAnalyzer
import com.evolute.telemetrypro.data.BatteryHistorySample
import com.evolute.telemetrypro.data.BatteryConsumptionAnalyzer
import com.evolute.telemetrypro.data.ChargingSessionAnalyzer
import com.evolute.telemetrypro.data.ChargingTimelineAnalyzer
import com.evolute.telemetrypro.data.DrivingEfficiencyAnalyzer
import com.evolute.telemetrypro.data.KeystoreTokenStore
import com.evolute.telemetrypro.data.ApiClient
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import org.json.JSONObject
import org.json.JSONArray
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import kotlin.math.roundToInt
import com.evolute.telemetrypro.data.TripConsumptionAnalyzer
import com.evolute.telemetrypro.data.TripHistoryAnalyzer
import com.evolute.telemetrypro.data.TripHistorySample
import com.evolute.telemetrypro.data.TripHistoryPeriod
import com.evolute.telemetrypro.data.TripBatteryComparisonAnalyzer
import com.evolute.telemetrypro.data.RangeEstimator
import com.evolute.telemetrypro.data.SocSample
import com.evolute.telemetrypro.data.VehicleStatusResolver
import com.evolute.telemetrypro.data.HomeConsumptionAnalyzer
import com.evolute.telemetrypro.data.HomeMileageAnalyzer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.lifecycle.lifecycleScope
import java.io.File
import java.io.FileOutputStream

private val Graphite = Color(0xFF101820)
private val Panel = Color(0xFF1B2933)
private val Cyan = Color(0xFF28D7D0)
private val Muted = Color(0xFF9FB0BA)

private data class RefreshState(
    val snapshot: TelemetrySnapshot?,
    val charging: Boolean,
    val vehicleStatus: VehicleStatusResolver.State,
    val count: Long,
    val estimate: RangeEstimator.Estimate?,
    val homeConsumption: HomeConsumptionAnalyzer.Result,
    val batteryTempC: Double?,
    val outsideTempC: Double?,
    val dailyMileageKm: Double?,
    val distanceSinceLastChargeKm: Double?,
    val capturedAtMs: Long?,
    val telemetryGaps: TelemetryGapAnalyzer.Report,
    val metricPresentations: List<MetricPresentation>,
    val diagnostics: String
)

class MainActivity : ComponentActivity() {
    private lateinit var tokenStore: KeystoreTokenStore
    private var backupStatus by mutableStateOf("Резервная копия ещё не создавалась")

    private val backupExportLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")
    ) { uri ->
        if (uri != null) lifecycleScope.launch {
            backupStatus = "Создаём резервную копию…"
            backupStatus = runCatching {
                withContext(Dispatchers.IO) {
                    val file = File(cacheDir, "evolute_telemetry_backup_export.zip")
                    file.delete()
                    val result = (application as EvoluteTelemetryApplication).coreRuntime.backupManager.createBackup(file)
                    if (!result.success) throw IOException(result.reasonCode)
                    try {
                        val output = contentResolver.openOutputStream(uri, "w")
                            ?: throw IOException("Не удалось открыть файл назначения")
                        file.inputStream().use { input -> output.use { input.copyTo(it) } }
                        "Резервная копия создана • SHA-256 ${result.sha256}"
                    } finally {
                        file.delete()
                    }
                }
            }.getOrElse { error ->
                val detail = error.message ?: "неизвестная ошибка"
                "Ошибка резервного копирования: $detail"
            }
        }
    }

    private val backupImportLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) lifecycleScope.launch {
            backupStatus = "Проверяем резервную копию…"
            stopService(Intent(this@MainActivity, CollectorService::class.java))
            val message = runCatching {
                withContext(Dispatchers.IO) {
                    val file = File(cacheDir, "evolute_telemetry_backup_import.zip")
                    file.delete()
                    try {
                        val input = contentResolver.openInputStream(uri)
                            ?: throw IOException("Не удалось открыть выбранную копию")
                        input.use { source ->
                            FileOutputStream(file).use { output ->
                                val buffer = ByteArray(64 * 1024)
                                var total = 0L
                                while (true) {
                                    val count = source.read(buffer)
                                    if (count < 0) break
                                    total += count
                                    if (total > 512L * 1024L * 1024L) throw IOException("Файл резервной копии слишком большой")
                                    output.write(buffer, 0, count)
                                }
                            }
                        }
                        val result = (application as EvoluteTelemetryApplication).coreRuntime.backupManager.restoreBackup(file)
                        if (result.success) {
                            "Восстановление завершено • перезапустите приложение для обновления всех компонентов"
                        } else {
                            "Восстановление отклонено: ${result.reasonCode}"
                        }
                    } finally {
                        file.delete()
                    }
                }
            }.getOrElse { error ->
                val detail = error.message ?: "неизвестная ошибка"
                "Ошибка восстановления: $detail"
            }
            backupStatus = message
            val restoredSuccessfully = message.startsWith("Восстановление завершено")
            if (!restoredSuccessfully && runCatching { tokenStore.get() != null }.getOrDefault(false)) {
                runCatching { ContextCompat.startForegroundService(this@MainActivity, Intent(this@MainActivity, CollectorService::class.java)) }
            }
        }
    }

    private fun ensurePython() {
        if (!Python.isStarted()) Python.start(AndroidPlatform(applicationContext))
    }

    private fun requestSms(phone: String) {
        val normalizedPhone = PhoneNumberNormalizer.normalizeRussianPhone(phone)
        require(normalizedPhone.length in 8..15) { "Введите телефон с кодом страны" }
        ensurePython()
        val raw = Python.getInstance().getModule("evaconnect_android")
            .callAttr("request_otp", normalizedPhone, "RU").toString()
        val result = JSONObject(raw)
        if (!result.optBoolean("ok", false)) {
            throw IOException(result.optString("error", "Не удалось отправить SMS"))
        }
    }

    private fun signIn(phone: String, code: String) {
        val normalizedPhone = PhoneNumberNormalizer.normalizeRussianPhone(phone)
        require(normalizedPhone.length in 8..15) { "Введите телефон с кодом страны" }
        ensurePython()
        val raw = Python.getInstance().getModule("evaconnect_android")
            .callAttr("sign_in", normalizedPhone, code.trim()).toString()
        val result = JSONObject(raw)
        if (!result.optBoolean("ok", false)) {
            val httpStatus = result.optInt("http_status", 0)
            val errorType = result.optString("error_type").takeIf { it.isNotBlank() }
            val detail = result.optString("error", "Сервер не подтвердил SMS-авторизацию")
            val diagnostic = buildString {
                append("EVACONNECT sign-in")
                if (httpStatus > 0) append(" • HTTP ").append(httpStatus)
                if (errorType != null) append(" • ").append(errorType)
                append(": ").append(detail)
            }
            throw IOException(diagnostic)
        }
        val access = result.optString("access_token")
        val refresh = result.optString("refresh_token")
        if (access.isBlank() || refresh.isBlank()) {
            throw IOException("EVACONNECT не вернул пару токенов")
        }
        tokenStore.save(ApiClient.Tokens(
            access, refresh,
            result.optString("user_id").takeIf { it.isNotBlank() },
            result.optString("user_token").takeIf { it.isNotBlank() },
            result.optString("widget_id").takeIf { it.isNotBlank() }
        ))
        // Persist the SMS session before starting collection; service failure must not undo login.
        runCatching {
            ContextCompat.startForegroundService(this, Intent(this, CollectorService::class.java))
        }.onFailure { error ->
            CollectionDiagnostics.record(
                this,
                "Сессия EvaAssist сохранена; запуск сбора не удался: ${error.javaClass.simpleName}",
                false,
                "COLLECTOR_START_FAILED"
            )
        }
    }

    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        tokenStore = KeystoreTokenStore(this)
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        val existingSession = runCatching { tokenStore.get() != null }.getOrDefault(false)
        val coreRuntime = (application as EvoluteTelemetryApplication).coreRuntime
        setContent {
            TelemetryProApp(
                hasSession = existingSession,
                onSessionAvailable = { runCatching { tokenStore.get() != null }.getOrDefault(false) },
                onRequestOtp = { phone -> withContext(Dispatchers.IO) { requestSms(phone) } },
                onLogin = { phone, code -> withContext(Dispatchers.IO) { signIn(phone, code) } },
                onRefresh = {
                    val dashboard = coreRuntime.dashboardSnapshot()
                    RefreshState(
                        dashboard.snapshot,
                        dashboard.charging,
                        dashboard.vehicleStatus,
                        dashboard.count,
                        dashboard.rangeEstimate,
                        dashboard.homeConsumption,
                        dashboard.batteryTempC,
                        dashboard.outsideTempC,
                        dashboard.dailyMileageKm,
                        dashboard.distanceSinceLastChargeKm,
                        dashboard.capturedAtMs,
                        dashboard.telemetryGaps,
                        coreRuntime.analyticsSnapshot().metricPresentations,
                        CollectionDiagnostics.summary(this) + "\n" + coreRuntime.diagnosticSummary()
                    )
                },
                onTripHistory = {
                    coreRuntime.tripHistoryReport()
                },
                onTripBatteryComparison = {
                    coreRuntime.tripBatteryComparisonReport()
                },
                onChargingHistory = {
                    coreRuntime.chargingHistoryReport()
                },
                onDrivingEfficiency = {
                    coreRuntime.drivingEfficiencyReport()
                },
                onBatteryHistory = { periodMs -> coreRuntime.batteryHistoryReport(periodMs) },
                onSocSamples = { sinceMs -> coreRuntime.recentSocSamples(sinceMs) },
                onBatteryConsumption = { coreRuntime.batteryConsumptionReport() },
                onChargingTimeline = { samples -> coreRuntime.chargingTimeline(samples) },
                onTripConsumptionReport = { report, points, zone, currentPoints ->
                    coreRuntime.tripConsumptionReport(report, points, zone, currentPoints)
                },
                backupStatus = backupStatus,
                onCreateBackup = { backupExportLauncher.launch("evolute-telemetry-backup.zip") },
                onRestoreBackup = { backupImportLauncher.launch(arrayOf("application/zip", "application/octet-stream")) },
                onExportDiagnostics = { coreRuntime.diagnosticExportJson() }
            )
        }
    }

    override fun onStart() {
        super.onStart()
        // Returning to the foreground resets Android's dataSync FGS quota.
        // Restart collection if Android stopped it after the background limit.
        val hasSession = runCatching { tokenStore.get() != null }.getOrDefault(false)
        if (hasSession) {
            runCatching { ContextCompat.startForegroundService(this, Intent(this, CollectorService::class.java)) }
        }
    }
}

@Composable
private fun TelemetryProApp(
    hasSession: Boolean,
    onSessionAvailable: () -> Boolean,
    onRequestOtp: suspend (String) -> Unit,
    onLogin: suspend (String, String) -> Unit,
    onRefresh: suspend () -> RefreshState,
    onTripHistory: suspend () -> TripHistoryAnalyzer.Report,
    onTripBatteryComparison: suspend () -> TripBatteryComparisonAnalyzer.Report,
    onChargingHistory: suspend () -> ChargingSessionAnalyzer.Report,
    onDrivingEfficiency: suspend () -> DrivingEfficiencyAnalyzer.Report,
    onBatteryHistory: suspend (Long?) -> BatteryHistoryAnalyzer.Report,
    onSocSamples: suspend (Long) -> List<SocSample>,
    onBatteryConsumption: suspend () -> BatteryConsumptionAnalyzer.Report,
    onChargingTimeline: (List<SocSample>) -> ChargingTimelineAnalyzer.Timeline,
    onTripConsumptionReport: (
        TripHistoryAnalyzer.Report,
        List<BatteryConsumptionAnalyzer.Point>,
        java.time.ZoneId,
        List<BatteryConsumptionAnalyzer.Point>
    ) -> TripConsumptionAnalyzer.Report,
    backupStatus: String,
    onCreateBackup: () -> Unit,
    onRestoreBackup: () -> Unit,
    onExportDiagnostics: () -> String
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var phone by rememberSaveable { mutableStateOf("") }
    var smsCode by rememberSaveable { mutableStateOf("") }
    var session by remember { mutableStateOf(hasSession) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf(if (hasSession) "Авторизация EvaAssist сохранена" else "Войдите по SMS для подключения автомобиля") }
    var tab by remember { mutableStateOf("Главная") }
    var snapshot by remember { mutableStateOf<TelemetrySnapshot?>(null) }
    var charging by remember { mutableStateOf(false) }
    var vehicleStatus by remember { mutableStateOf(VehicleStatusResolver.State.UNKNOWN) }
    var count by remember { mutableLongStateOf(0L) }
    var capturedAtMs by remember { mutableStateOf<Long?>(null) }
    var telemetryGaps by remember { mutableStateOf(TelemetryGapAnalyzer.Report.empty()) }
    var metricPresentations by remember { mutableStateOf<List<MetricPresentation>>(emptyList()) }
    var diagnostics by remember { mutableStateOf("Диагностика ещё не загружена") }
    var clockNowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var estimate by remember { mutableStateOf<RangeEstimator.Estimate?>(null) }
    var homeConsumption by remember { mutableStateOf(HomeConsumptionAnalyzer.Result.empty()) }
    var batteryTempC by remember { mutableStateOf<Double?>(null) }
    var outsideTempC by remember { mutableStateOf<Double?>(null) }
    var dailyMileageKm by remember { mutableStateOf<Double?>(null) }
    var distanceSinceLastChargeKm by remember { mutableStateOf<Double?>(null) }
    var batteryPeriodMs by rememberSaveable { mutableStateOf<Long?>(null) }
    var batteryReport by remember { mutableStateOf<BatteryHistoryAnalyzer.Report?>(null) }
    var socSamples by remember { mutableStateOf<List<SocSample>>(emptyList()) }
    var socLoading by remember { mutableStateOf(false) }
    var batteryConsumptionReport by remember { mutableStateOf<BatteryConsumptionAnalyzer.Report?>(null) }
    var batteryConsumptionLoading by remember { mutableStateOf(false) }
    var selectedVoltageIndex by rememberSaveable { mutableIntStateOf(0) }
    var tripReport by remember { mutableStateOf<TripHistoryAnalyzer.Report?>(null) }
    var tripBatteryReport by remember { mutableStateOf<TripBatteryComparisonAnalyzer.Report?>(null) }
    var chargingReport by remember { mutableStateOf<ChargingSessionAnalyzer.Report?>(null) }
    var chargingLoading by remember { mutableStateOf(false) }
    var efficiencyReport by remember { mutableStateOf<DrivingEfficiencyAnalyzer.Report?>(null) }
    var efficiencyLoading by remember { mutableStateOf(false) }
    var tripLoading by remember { mutableStateOf(false) }
    var completedTripsPeriod by rememberSaveable { mutableStateOf(TripHistoryPeriod.Filter.TODAY) }
    var batteryLoading by remember { mutableStateOf(false) }
    var refreshInFlight by remember { mutableStateOf(false) }

    fun metricValue(metricId: String): Double? =
        metricPresentations.singleOrNull { it.metricId == metricId }
            ?.takeIf { it.status == PresentationStatus.AVAILABLE || it.status == PresentationStatus.STALE }
            ?.value

    fun refresh() {
        if (refreshInFlight) return
        refreshInFlight = true
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) { onRefresh() }
                snapshot = result.snapshot
                charging = result.charging
                vehicleStatus = result.vehicleStatus
                count = result.count
                estimate = result.estimate
                homeConsumption = result.homeConsumption
                batteryTempC = result.batteryTempC
                outsideTempC = result.outsideTempC
                dailyMileageKm = result.dailyMileageKm
                distanceSinceLastChargeKm = result.distanceSinceLastChargeKm
                capturedAtMs = result.capturedAtMs
                telemetryGaps = result.telemetryGaps
                metricPresentations = result.metricPresentations
                diagnostics = result.diagnostics
                clockNowMs = System.currentTimeMillis()
                status = if (snapshot == null) "Ожидание первого снимка телеметрии" else "Локальная история обновлена"
            } catch (e: Exception) {
                status = e.message ?: "Ошибка чтения данных"
            } finally {
                refreshInFlight = false
            }
        }
    }

    LaunchedEffect(session) {
        if (session) {
            refresh()
            while (true) {
                kotlinx.coroutines.delay(5_000)
                clockNowMs = System.currentTimeMillis()
                val available = withContext(Dispatchers.IO) { onSessionAvailable() }
                if (!available) {
                    session = false
                    status = "Сессия EvaAssist недоступна • выполните вход по SMS"
                    break
                }
                refresh()
            }
        }
    }

    LaunchedEffect(session, tab, count) {
        if (session && tab == "Поездки") {
            tripLoading = true
            try {
                tripReport = withContext(Dispatchers.IO) { onTripHistory() }
                tripBatteryReport = withContext(Dispatchers.IO) { onTripBatteryComparison() }
                batteryConsumptionLoading = true
                batteryConsumptionReport = withContext(Dispatchers.IO) { onBatteryConsumption() }
            } catch (e: Exception) {
                status = e.message ?: "Не удалось прочитать историю поездок"
            } finally {
                tripLoading = false
                batteryConsumptionLoading = false
            }
        }
    }

    LaunchedEffect(session, tab, count) {
        if (session && tab == "Зарядки") {
            chargingLoading = true
            try {
                chargingReport = withContext(Dispatchers.IO) { onChargingHistory() }
            } catch (e: Exception) {
                status = e.message ?: "Не удалось прочитать историю подключений"
            } finally {
                chargingLoading = false
            }
        }
    }

    LaunchedEffect(session, tab, count) {
        if (session && tab == "Аналитика") {
            efficiencyLoading = true
            try {
                efficiencyReport = withContext(Dispatchers.IO) { onDrivingEfficiency() }
            } catch (e: Exception) {
                status = e.message ?: "Не удалось рассчитать расход SOC"
            } finally {
                efficiencyLoading = false
            }
        }
    }

    LaunchedEffect(session, tab, batteryPeriodMs, count) {
        if (session && tab == "Батарея") {
            batteryLoading = true
            try {
                batteryReport = withContext(Dispatchers.IO) { onBatteryHistory(batteryPeriodMs) }
            } catch (e: Exception) {
                status = e.message ?: "Не удалось прочитать историю аккумулятора"
            } finally {
                batteryLoading = false
            }
        }
    }

    LaunchedEffect(session, tab, batteryPeriodMs, count) {
        if (session && tab == "Батарея") {
            val cutoff = batteryPeriodMs?.let { System.currentTimeMillis() - it } ?: 0L
            socLoading = true
            try {
                socSamples = withContext(Dispatchers.IO) { onSocSamples(cutoff) }
            } catch (e: Exception) {
                status = e.message ?: "Не удалось загрузить график SOC"
            } finally {
                socLoading = false
            }
        } else {
            socLoading = false
        }
    }

    LaunchedEffect(session, tab, count) {
        if (session && tab == "Батарея") {
            batteryConsumptionLoading = true
            try {
                batteryConsumptionReport = withContext(Dispatchers.IO) { onBatteryConsumption() }
            } catch (e: Exception) {
                status = e.message ?: "Не удалось рассчитать расход батареи"
            } finally {
                batteryConsumptionLoading = false
            }
        }
    }

    MaterialTheme(colorScheme = darkColorScheme(
        background = Graphite, surface = Panel, primary = Cyan,
        onBackground = Color.White, onSurface = Color.White
    )) {
        Column(Modifier.fillMaxSize().background(Graphite).then(if (!session) Modifier.verticalScroll(rememberScrollState()) else Modifier).padding(18.dp)) {
            Text("EVOLUTE", color = Cyan, fontSize = 13.sp)
            Text("Telemetry Pro", color = Color.White, fontSize = 28.sp)
            Text("i-JOY • локальная телеметрия", color = Muted)
            Spacer(Modifier.height(18.dp))
            if (!session) {
                Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(18.dp)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Авторизация EvaAssist по SMS", color = Cyan, fontSize = 18.sp)
                        Text(
                            "Введите номер телефона с кодом страны. Регион авторизации зафиксирован: RU. После входа приложение само подключится к автомобилю и начнёт обновлять телеметрию.",
                            color = Muted, fontSize = 12.sp
                        )
                        OutlinedTextField(
                            phone, { phone = it.filter(Char::isDigit).take(15) },
                            label = { Text("Телефон с кодом страны, без + (только RU)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Button(enabled = !busy && phone.filter(Char::isDigit).length in 8..15, onClick = {
                            busy = true
                            status = "Запрашиваем SMS-код EvaAssist…"
                            scope.launch {
                                try {
                                    withContext(Dispatchers.IO) { onRequestOtp(phone) }
                                    status = "SMS-код отправлен. Введите его ниже."
                                } catch (e: Exception) { status = e.message ?: "Не удалось запросить SMS-код" }
                                finally { busy = false }
                            }
                        }, modifier = Modifier.fillMaxWidth()) {
                            Text(if (busy) "Подождите…" else "Запросить SMS-код")
                        }
                        OutlinedTextField(
                            smsCode, { smsCode = it.filter(Char::isDigit).take(8) },
                            label = { Text("Код из SMS") },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            modifier = Modifier.fillMaxWidth()
                        )
                        Button(enabled = !busy && phone.filter(Char::isDigit).length in 8..15 && smsCode.length >= 4, onClick = {
                            busy = true
                            status = "Проверяем SMS-код…"
                            scope.launch {
                                try {
                                    withContext(Dispatchers.IO) { onLogin(phone, smsCode) }
                                    session = true
                                    smsCode = ""
                                    status = "Вход выполнен • подключение к автомобилю запущено"
                                } catch (e: Exception) { status = e.message ?: "Не удалось войти в EvaAssist" }
                                finally { busy = false }
                            }
                        }, modifier = Modifier.fillMaxWidth()) {
                            Text(if (busy) "Подождите…" else "Войти и подключить автомобиль")
                        }
                        Text(
                            status,
                            color = if (
                                status.contains("HTTP ") ||
                                status.contains("ошиб", ignoreCase = true) ||
                                status.contains("не удалось", ignoreCase = true) ||
                                status.contains("отклонена", ignoreCase = true) ||
                                status.contains("failed", ignoreCase = true)
                            ) Color(0xFFFF8A80) else Muted,
                            fontSize = 12.sp,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    listOf("Главная", "Батарея", "Поездки", "Зарядки", "Аналитика", "Техника").forEach {
                        FilterChip(selected = tab == it, onClick = { tab = it }, label = { Text(it, fontSize = 10.sp) })
                    }
                }
                Spacer(Modifier.height(12.dp))
                Box(
                    Modifier.fillMaxWidth().weight(1f).pointerInput(tab) {
                        var totalDrag = 0f
                        detectHorizontalDragGestures(
                            onHorizontalDrag = { change, dragAmount ->
                                change.consume()
                                totalDrag += dragAmount
                            },
                            onDragEnd = {
                                // Keep every existing tab reachable, including the Charging tab.
                                val swipeTabs = listOf("Главная", "Батарея", "Поездки", "Зарядки", "Аналитика", "Техника")
                                val currentIndex = swipeTabs.indexOf(tab)
                                when {
                                    totalDrag <= -60f && currentIndex in 0 until swipeTabs.lastIndex ->
                                        tab = swipeTabs[currentIndex + 1]
                                    totalDrag >= 60f && currentIndex > 0 ->
                                        tab = swipeTabs[currentIndex - 1]
                                }
                                totalDrag = 0f
                            },
                            onDragCancel = { totalDrag = 0f }
                        )
                    }
                ) {
                    AnimatedContent(
                        targetState = tab,
                        transitionSpec = {
                            (slideInHorizontally(tween(180)) { it / 8 } + fadeIn(tween(180))) togetherWith
                                (slideOutHorizontally(tween(180)) { -it / 8 } + fadeOut(tween(120)))
                        },
                        label = "tab-content"
                    ) { activeTab ->
                        when (activeTab) {
                    "Главная" -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                        val stale = TelemetryFreshness.isStale(capturedAtMs, clockNowMs)
                        val noConnection = stale || snapshot?.online != true
                        val vehicleLabel = when {
                            noConnection -> "Нет связи"
                            else -> when (vehicleStatus) {
                                VehicleStatusResolver.State.CHARGING -> "Зарядка"
                                VehicleStatusResolver.State.OPEN -> "Открыт"
                                VehicleStatusResolver.State.CLOSED -> "Закрыт"
                                VehicleStatusResolver.State.READY_TO_DRIVE -> "Готов к поездке"
                                VehicleStatusResolver.State.IN_TRANSIT -> "В пути"
                                VehicleStatusResolver.State.UNKNOWN -> "На связи"
                            }
                        }
                        val rangeDescription = when (estimate?.source) {
                            RangeEstimator.Source.CORE_RANGE_ESTIMATOR_3_SOC_CHANGES -> "Расчёт по трём последним изменениям SOC"
                            RangeEstimator.Source.OEM_REMAINS_MILEAGE -> "Штатный запас хода до накопления трёх валидных изменений SOC"
                            null -> "Ожидание данных запаса хода"
                        }
                        HomeDashboard(
                            soc = metricValue("vehicle.soc"),
                            batteryTempC = metricValue("battery.temperature") ?: batteryTempC,
                            consumptionKwhPer100Km = homeConsumption.valueKwhPer100Km,
                            consumptionLabel = homeConsumption.label,
                            outsideTempC = metricValue("vehicle.outside_temperature") ?: outsideTempC,
                            dailyMileageKm = dailyMileageKm,
                            distanceSinceLastChargeKm = distanceSinceLastChargeKm,
                            rangeKm = estimate?.rangeKm,
                            stockRangeKm = metricValue("vehicle.oem_range"),
                            rangeDescription = rangeDescription,
                            odometer = metricValue("vehicle.odometer"),
                            vehicleStatus = vehicleLabel,
                            headlightsOn = !noConnection && (resolvedVehicleStatus == VehicleStatusResolver.State.READY_TO_DRIVE || resolvedVehicleStatus == VehicleStatusResolver.State.IN_TRANSIT),
                            moving = !noConnection && resolvedVehicleStatus == VehicleStatusResolver.State.IN_TRANSIT,
                            charging = !noConnection && resolvedVehicleStatus == VehicleStatusResolver.State.CHARGING,
                        )
                    }
                    "Батарея" -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                        BatteryConsumptionTiles(batteryConsumptionReport)
                        if (batteryConsumptionLoading || batteryLoading) {
                            Text("Обновляем историю батареи…", color = Muted, fontSize = 11.sp)
                        }
                        Spacer(Modifier.height(8.dp))
                        BatteryTabPeriodSelector(
                            periodMs = batteryPeriodMs,
                            onPeriodChange = { batteryPeriodMs = it }
                        )
                        Spacer(Modifier.height(10.dp))
                        Text("Заряд и температура", color = Cyan, fontSize = 16.sp)
                        SocHistoryChart(
                            samples = socSamples,
                            chargingTimeline = onChargingTimeline(socSamples),
                            selectedIndex = 0,
                            loading = socLoading,
                            onSelect = { }
                        )
                        val batteryMetrics = batteryReport?.metrics.orEmpty()
                        val batteryTemperature = batteryMetrics.firstOrNull { metric ->
                            val path = metric.path.lowercase().replace(Regex("[^a-z0-9]"), "")
                            BatteryHistoryAnalyzer.groupForPath(metric.path) == BatteryHistoryAnalyzer.MetricGroup.TRACTION_BATTERY &&
                                (path.contains("batterytemp") || path.contains("tractionbatterytemp") || path.contains("packtemp"))
                        }
                        BatteryTemperatureHistoryChart(batteryTemperature?.points.orEmpty())
                        Text("Расход энергии", color = Cyan, fontSize = 16.sp)
                        val consumptionCutoff = batteryPeriodMs?.let { System.currentTimeMillis() - it } ?: 0L
                        val consumption = batteryConsumptionReport
                        BatteryConsumptionHistoryChart(
                            title = "Расход за поездку",
                            points = consumption?.currentTripPoints.orEmpty()
                        )
                        BatteryConsumptionHistoryChart(
                            title = "Расход с последней зарядки",
                            points = consumption?.sinceChargePoints.orEmpty().filter { it.capturedAtMs >= consumptionCutoff }
                        )
                        val auxiliaryVoltage = batteryMetrics.firstOrNull { metric ->
                            val path = metric.path.lowercase().replace(Regex("[^a-z0-9]"), "")
                            BatteryHistoryAnalyzer.groupForPath(metric.path) == BatteryHistoryAnalyzer.MetricGroup.AUXILIARY_BATTERY &&
                                (path.contains("voltage") || path.contains("volt"))
                        }
                        Spacer(Modifier.height(4.dp))
                        Text("Низковольтная батарея", color = Cyan, fontSize = 16.sp)
                        BatteryVoltageHistoryChart(
                            points = auxiliaryVoltage?.points.orEmpty(),
                            selectedIndex = selectedVoltageIndex,
                            onSelect = { selectedVoltageIndex = it }
                        )
                    }
                    "Поездки" -> {
                        val zone = remember { java.time.ZoneId.of("Europe/Moscow") }
                        val today = java.time.LocalDate.now(zone)
                        val report = remember(tripReport, batteryConsumptionReport) {
                            tripReport?.let {
                                onTripConsumptionReport(
                                    it,
                                    batteryConsumptionReport?.historyPoints.orEmpty(),
                                    zone,
                                    batteryConsumptionReport?.currentTripPoints.orEmpty()
                                )
                            }
                        }
                        val todayTrips = remember(report, today) {
                            report?.completedTrips.orEmpty().filter {
                                java.time.Instant.ofEpochMilli(it.trip.startedAtMs).atZone(zone).toLocalDate() == today
                            }
                        }
                        val completedTripsInPeriod = remember(report, completedTripsPeriod, clockNowMs) {
                            report?.completedTripsForList.orEmpty().filter {
                                TripHistoryPeriod.includes(
                                    it.trip.startedAtMs,
                                    completedTripsPeriod,
                                    clockNowMs,
                                    zone
                                )
                            }
                        }
                        val measuredTodayTrips = todayTrips.filter { it.trip.distanceAvailable }
                        val todayDistance = measuredTodayTrips.takeIf { it.isNotEmpty() }?.sumOf { it.trip.distanceKm }
                        val todayAverageDistance = todayDistance?.div(measuredTodayTrips.size)
                        val todayAverageConsumption = todayTrips.mapNotNull {
                            it.averageConsumptionKwhPer100Km
                        }.takeIf { it.isNotEmpty() }?.average()
                        val todayAverageSpeed = todayTrips.mapNotNull {
                            it.trip.averageSpeedKmh
                        }.takeIf { it.isNotEmpty() }?.average()

                        // LazyColumn keeps historical trip cards and their Canvas charts off-screen
                        // from being composed/drawn all at once on devices with long histories.
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            item(key = "trip-summary") {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text("Поездки за день", color = Cyan, fontSize = 16.sp)
                                    if (tripLoading || batteryConsumptionLoading) {
                                        Text("Обновляем историю поездок и график батареи…", color = Muted, fontSize = 11.sp)
                                    }
                                    TripStatTile(
                                        title = "Количество поездок",
                                        value = todayTrips.size.toString(),
                                        modifier = Modifier.fillMaxWidth(),
                                        inlineValue = true
                                    )
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        TripStatTile("Общий пробег", todayDistance?.let { "${"%.1f".format(it)} км" } ?: "—", Modifier.weight(1f))
                                        TripStatTile("Средний расход", todayAverageConsumption?.let {
                                            "${"%.1f".format(it)} кВт·ч/100 км"
                                        } ?: "—", Modifier.weight(1f), valueColor = todayAverageConsumption?.let { consumptionColor(it.toFloat()) } ?: Color.White)
                                    }
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        TripStatTile("Средний пробег", todayAverageDistance?.let {
                                            "${"%.1f".format(it)} км"
                                        } ?: "—", Modifier.weight(1f))
                                        TripStatTile("Средняя скорость", todayAverageSpeed?.let {
                                            "${"%.1f".format(it)} км/ч"
                                        } ?: "—", Modifier.weight(1f))
                                    }

                                    report?.displayedTrip?.let { displayed ->
                                        val isCurrentTrip = !displayed.trip.completed
                                        val tripHeading = if (isCurrentTrip) "Текущая поездка" else "Последняя поездка"
                                        val tripState = if (isCurrentTrip) "в процессе" else "завершена"
                                        Spacer(Modifier.height(4.dp))
                                        Text(tripHeading, color = Cyan, fontSize = 16.sp)
                                        Card(
                                            modifier = Modifier.fillMaxWidth(),
                                            shape = RoundedCornerShape(16.dp),
                                            border = BorderStroke(1.dp, Color(0xFF344650)),
                                            colors = CardDefaults.cardColors(containerColor = Panel)
                                        ) {
                                            Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                                                val distanceLabel = if (displayed.trip.distanceAvailable) "${"%.1f".format(displayed.trip.distanceKm)} км" else "— км"
                                                Text("$distanceLabel • $tripState", color = Color.White, fontSize = 15.sp)
                                                if (displayed.trip.distanceAvailable) {
                                                    TripDualAxisChart(
                                                        points = displayed.chartPoints,
                                                        distanceKm = displayed.trip.distanceKm
                                                    )
                                                }
                                                val startSocLabel = displayed.trip.startSocPercent?.toInt()?.toString() ?: "—"
                                                val endSocLabel = displayed.trip.endSocPercent?.toInt()?.toString() ?: "—"
                                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                    TripStatTile(
                                                        "Энергия",
                                                        displayed.trip.energyConsumedKwh?.let { "${"%.1f".format(it)} кВт·ч" } ?: "—",
                                                        Modifier.weight(1f)
                                                    )
                                                    TripStatTile("SOC", "$startSocLabel→$endSocLabel%", Modifier.weight(1f))
                                                }
                                                TripStatTile(
                                                    "Расход",
                                                    displayed.averageConsumptionKwhPer100Km?.let { "${"%.1f".format(it)} кВт·ч/100 км" } ?: "—",
                                                    Modifier.fillMaxWidth()
                                                )
                                            }
                                        }
                                    }

                                    Spacer(Modifier.height(4.dp))
                                    Text("Завершённые поездки", color = Cyan, fontSize = 16.sp)
                                    Row(
                                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        TripHistoryPeriod.Filter.values().forEach { period ->
                                            FilterChip(
                                                selected = completedTripsPeriod == period,
                                                onClick = { completedTripsPeriod = period },
                                                label = { Text(period.label, fontSize = 11.sp) }
                                            )
                                        }
                                    }
                                    if (completedTripsInPeriod.isEmpty()) {
                                        Text(
                                            if (tripLoading) "Загружаем завершённые поездки…" else "Нет завершённых поездок за выбранный период",
                                            color = Muted,
                                            fontSize = 11.sp
                                        )
                                    }
                                }
                            }
                            itemsIndexed(
                                items = completedTripsInPeriod,
                                key = { _, tripSummary -> tripSummary.trip.tripId ?: tripSummary.trip.startedAtMs }
                            ) { index, tripSummary ->
                                val trip = tripSummary.trip
                                val startTime = java.text.SimpleDateFormat("dd.MM HH:mm", java.util.Locale.getDefault())
                                    .format(java.util.Date(trip.startedAtMs))
                                val endTime = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault())
                                    .format(java.util.Date(trip.endedAtMs))
                                Card(
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(16.dp),
                                    border = BorderStroke(1.dp, Color(0xFF344650)),
                                    colors = CardDefaults.cardColors(containerColor = Panel)
                                ) {
                                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Text("Поездка ${completedTripsInPeriod.size - index} • $startTime–$endTime",
                                            color = Color.White, fontSize = 13.sp)
                                        Text(
                                            if (trip.distanceAvailable) "${"%.1f".format(trip.distanceKm)} км" else "Пробег недоступен",
                                            color = Color.White, fontSize = 19.sp
                                        )
                                        if (trip.distanceAvailable) {
                                            TripDualAxisChart(
                                                points = tripSummary.chartPoints,
                                                distanceKm = trip.distanceKm
                                            )
                                        }
                                        val startSocLabel = trip.startSocPercent?.toInt()?.toString() ?: "—"
                                        val endSocLabel = trip.endSocPercent?.toInt()?.toString() ?: "—"
                                        val batteryComparison = tripBatteryReport?.comparisons
                                            ?.firstOrNull { it.tripStartedAtMs == trip.startedAtMs }
                                        val batteryTemperatureText = when {
                                            batteryComparison?.batteryTempStart != null &&
                                                batteryComparison.batteryTempEnd != null ->
                                                "${"%.1f".format(batteryComparison.batteryTempStart)}→${"%.1f".format(batteryComparison.batteryTempEnd)} °C"
                                            batteryComparison?.batteryTempStart != null ->
                                                "до ${"%.1f".format(batteryComparison.batteryTempStart)} °C"
                                            batteryComparison?.batteryTempEnd != null ->
                                                "после ${"%.1f".format(batteryComparison.batteryTempEnd)} °C"
                                            else -> "—"
                                        }
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            TripStatTile(
                                                "Энергия",
                                                trip.energyConsumedKwh?.let { "${"%.1f".format(it)} кВт·ч" } ?: "—",
                                                Modifier.weight(1f)
                                            )
                                            TripStatTile("SOC", "$startSocLabel→$endSocLabel%", Modifier.weight(1f))
                                        }
                                        TripStatTile("Температура АКБ", batteryTemperatureText, Modifier.fillMaxWidth())
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            TripStatTile(
                                                "Средний расход",
                                                tripSummary.averageConsumptionKwhPer100Km?.let {
                                                    "${"%.1f".format(it)} кВт·ч/100 км"
                                                } ?: "—",
                                                Modifier.weight(1f),
                                                valueColor = tripSummary.averageConsumptionKwhPer100Km?.let { consumptionColor(it.toFloat()) } ?: Color.White
                                            )
                                            TripStatTile(
                                                "Средняя скорость",
                                                trip.averageSpeedKmh?.let {
                                                    "${"%.1f".format(it)} км/ч"
                                                } ?: "—",
                                                Modifier.weight(1f)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                    "Зарядки" -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                        val report = chargingReport
                        MetricCard("История подключений кабеля", when {
                            chargingLoading -> "Загрузка…"
                            report == null -> "Нет данных"
                            else -> "${report.sessions.size} сессий"
                        }, "Определяется по isChargingGunInserted • это признак подключения кабеля, а не подтверждение мощности зарядки")
                        if (report != null) {
                            MetricCard("Завершённые подключения", "${report.completedCount}", "Сессии, в которых телеметрия зафиксировала отключение кабеля")
                            MetricCard("Прирост SOC", "+${"%.1f".format(report.totalSocIncreasePercent)} п.п.", "Сумма положительного изменения SOC в завершённых сессиях; энергия в кВт·ч не рассчитывается без достоверного счётчика")
                            if (report.sessions.isEmpty()) MetricCard("Подключений пока нет", "—", "Нужны онлайн-снимки с подтверждённым флагом isChargingGunInserted")
                            report.sessions.forEachIndexed { index, item ->
                                val start = java.text.SimpleDateFormat("dd.MM.yyyy HH:mm", java.util.Locale.getDefault()).format(java.util.Date(item.startedAtMs))
                                val end = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date(item.endedAtMs))
                                val stateText = when (item.status) {
                                    ChargingSessionAnalyzer.Status.CONNECTED -> "Кабель подключён по последнему снимку"
                                    ChargingSessionAnalyzer.Status.COMPLETED -> "Кабель отключён"
                                    ChargingSessionAnalyzer.Status.INTERRUPTED -> "Разрыв телеметрии"
                                }
                                val socText = if (item.startSocPercent != null && item.endSocPercent != null) {
                                    "${"%.1f".format(item.startSocPercent)}% → ${"%.1f".format(item.endSocPercent)}%"
                                } else "SOC —"
                                val socChangeText = item.socChangePercent?.let {
                                    "изменение SOC ${if (it >= 0) "+" else ""}${"%.1f".format(it)} п.п."
                                } ?: "изменение SOC —"
                                val energyStart = item.firstEnergyAtMs?.let {
                                    java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date(it))
                                }
                                val energyEnd = item.lastEnergyAtMs?.let {
                                    java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date(it))
                                }
                                val energyText = if (energyStart != null && energyEnd != null) {
                                    "передача энергии $energyStart–$energyEnd"
                                } else "передача энергии не подтверждена"
                                val beforeTemp = item.batteryTemperatureBeforeC?.let { "${"%.1f".format(it)}°C" } ?: "—"
                                val afterTemp = item.batteryTemperatureAfterC?.let { "${"%.1f".format(it)}°C" } ?: "—"
                                MetricCard(
                                    "Подключение ${report.sessions.size - index}",
                                    socText,
                                    "$start–$end • $socChangeText • $energyText • АКБ до первой передачи $beforeTemp, при последней $afterTemp • $stateText"
                                )
                            }
                        }
                    }
                    "Аналитика" -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                        val report = efficiencyReport
                        MetricCard("Расход заряда", when {
                            efficiencyLoading -> "Расчёт…"
                            report?.socPer100Km != null -> "${"%.1f".format(report.socPer100Km)} п.п. / 100 км"
                            else -> "Недостаточно данных"
                        }, "Расход по последним доступным достоверным изменениям SOC (не более трёх); без подстановки условного коэффициента")
                        if (report != null) {
                            MetricCard("Пробег в расчёте", "${"%.1f".format(report.distanceKm)} км", "${report.intervalCount} валидных интервалов • исключено: ${report.excludedIntervalCount}")
                            MetricCard("Пробег на 1% SOC", report.kmPerSocPercent?.let { "${"%.2f".format(it)} км" } ?: "Недостаточно данных", "Среднее последних доступных измерений SOC (не более трёх)")
                        }
                        Text("Фиксируются изменения SOC не менее чем на 1 процентный пункт и сопоставляются с пробегом между такими событиями. Рост SOC без изменения пробега только переносит точку отсчёта; рост SOC вместе с пробегом исключает этот интервал. Сглаживание — по последним трём достоверным измерениям; пока данных мало, отображается среднее только по фактически накопленным измерениям. Зарядка, стоянка без пробега, откат одометра и разрывы телеметрии не формируют расход. SOC не является прямым счётчиком энергии в кВт·ч.", color = Muted, fontSize = 11.sp)
                    }
                    else -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                        MetricCard("Технические датчики",
                            snapshot?.sensors?.entries?.joinToString("\\n") { "${it.key}: ${it.value}" } ?: "Нет данных",
                            "Показываются только значения, реально полученные от API")
                        Spacer(Modifier.height(10.dp))
                        val diagnosticLines = diagnostics.lines()
                        val coreDiagnostic = diagnosticLines.firstOrNull { it.startsWith("Core:") }
                            ?: "Core: диагностика недоступна"
                        val diagnosticDetails = diagnosticLines.filterNot { it.startsWith("Core:") }
                            .joinToString(" • ")
                        MetricCard(
                            "Диагностика Core",
                            coreDiagnostic,
                            diagnosticDetails.ifBlank { "Состояние ядра, ограничений и актуальности телеметрии" }
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = onCreateBackup, modifier = Modifier.weight(1f)) {
                                Text("Создать копию")
                            }
                            OutlinedButton(onClick = onRestoreBackup, modifier = Modifier.weight(1f)) {
                                Text("Восстановить")
                            }
                        }
                        OutlinedButton(
                            onClick = {
                                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                clipboard.setPrimaryClip(
                                    ClipData.newPlainText("Evolute Telemetry Pro diagnostics", onExportDiagnostics())
                                )
                                Toast.makeText(context, "Диагностика скопирована", Toast.LENGTH_SHORT).show()
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Скопировать диагностику")
                        }
                        Text(backupStatus, color = Muted, fontSize = 11.sp)
                        Text(
                            "Копия содержит локальную историю телеметрии. Токены авторизации и ключи Keystore не экспортируются. ZIP не зашифрован — храните файл безопасно.",
                            color = Muted,
                            fontSize = 10.sp
                        )
                    }
                }
                }
            }
            }
        }
    }
}


@Composable
private fun TripStatTile(
    title: String,
    value: String,
    modifier: Modifier = Modifier,
    valueColor: Color = Color.White,
    inlineValue: Boolean = false
) {
    Card(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, Color(0xFF344650)),
        colors = CardDefaults.cardColors(containerColor = Panel)
    ) {
        if (inlineValue) {
            Row(
                Modifier.fillMaxWidth().height(62.dp).padding(horizontal = 14.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(title, color = Color(0xFF22C55E), fontSize = 14.sp, maxLines = 1)
                Text(value, color = valueColor, fontSize = 20.sp, maxLines = 1)
            }
        } else {
            Column(
                Modifier.fillMaxWidth().height(82.dp).padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.Center
            ) {
                Text(title, color = Color(0xFF22C55E), fontSize = 12.sp)
                Spacer(Modifier.height(6.dp))
                Text(value, color = valueColor, fontSize = 17.sp, maxLines = 1)
            }
        }
    }
}

@Composable
private fun TripDualAxisChart(
    points: List<TripHistoryAnalyzer.TripChartPoint>,
    distanceKm: Double
) {
    val consumptionValues = points.mapNotNull { it.consumptionKwhPer100Km }
    val speedValues = points.mapNotNull { it.speedKmh }
    val chartPoints = points.filter { it.distanceKm?.isFinite() == true }
    if (chartPoints.isEmpty() || (consumptionValues.isEmpty() && speedValues.isEmpty())) {
        Text("Недостаточно достоверных данных для графика",
            color = Muted, fontSize = 11.sp)
        return
    }
    val consumptionMax = (consumptionValues.maxOrNull() ?: 1.0).coerceAtLeast(1.0) * 1.12
    val speedMax = (speedValues.maxOrNull() ?: 1.0).coerceAtLeast(1.0) * 1.12
    val maxDistance = maxOf(
        distanceKm,
        chartPoints.mapNotNull { it.distanceKm }.maxOrNull() ?: 0.0
    ).coerceAtLeast(1.0)

    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(
            Modifier.width(43.dp).height(150.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Text(consumptionMax.toInt().toString(), color = consumptionColor(consumptionMax.toFloat()), fontSize = 9.sp)
            Text("0", color = Muted, fontSize = 9.sp)
        }
        Canvas(Modifier.weight(1f).height(150.dp).background(Color(0xFF14212A), RoundedCornerShape(9.dp))) {
            val left = 2.dp.toPx()
            val right = size.width - 2.dp.toPx()
            val top = 7.dp.toPx()
            val bottom = size.height - 7.dp.toPx()
            val width = (right - left).coerceAtLeast(1f)
            val height = (bottom - top).coerceAtLeast(1f)
            repeat(4) { i ->
                val y = top + height * i / 3f
                drawLine(Color.White.copy(alpha = 0.12f), Offset(left, y), Offset(right, y), 1.dp.toPx())
            }
            // Kilometer grid: one subtle vertical guide for every completed kilometre.
            for (kilometer in 1..maxDistance.toInt()) {
                val x = left + (kilometer / maxDistance).toFloat() * width
                drawLine(Color.White.copy(alpha = 0.09f), Offset(x, top), Offset(x, bottom), 0.75.dp.toPx())
            }
            drawLine(Color.White.copy(alpha = 0.35f), Offset(left, top), Offset(left, bottom), 1.dp.toPx())
            drawLine(Color.White.copy(alpha = 0.35f), Offset(right, top), Offset(right, bottom), 1.dp.toPx())

            fun drawSeries(
                value: (TripHistoryAnalyzer.TripChartPoint) -> Double?,
                breakBefore: (TripHistoryAnalyzer.TripChartPoint) -> Boolean,
                max: Double,
                colorForValue: (Double) -> Color
            ) {
                var segment = mutableListOf<Pair<Offset, Double>>()

                fun flushSegment() {
                    if (segment.isEmpty()) return
                    if (segment.size == 1) {
                        val point = segment.single()
                        drawCircle(colorForValue(point.second), radius = 1.4.dp.toPx(), center = point.first)
                    } else {
                        val path = Path().apply {
                            moveTo(segment.first().first.x, segment.first().first.y)
                            for (i in 0 until segment.lastIndex) {
                                val p0 = segment[(i - 1).coerceAtLeast(0)].first
                                val p1 = segment[i].first
                                val p2 = segment[i + 1].first
                                val p3 = segment[(i + 2).coerceAtMost(segment.lastIndex)].first
                                val c1 = Offset(
                                    (p1.x + (p2.x - p0.x) / 6f).coerceIn(p1.x, p2.x),
                                    (p1.y + (p2.y - p0.y) / 6f).coerceIn(top, bottom)
                                )
                                val c2 = Offset(
                                    (p2.x - (p3.x - p1.x) / 6f).coerceIn(p1.x, p2.x),
                                    (p2.y - (p3.y - p1.y) / 6f).coerceIn(top, bottom)
                                )
                                cubicTo(c1.x, c1.y, c2.x, c2.y, p2.x, p2.y)
                            }
                        }
                        val lineBrush = Brush.linearGradient(
                            colors = listOf(colorForValue(segment.first().second), colorForValue(segment.last().second)),
                            start = segment.first().first,
                            end = segment.last().first
                        )
                        drawPath(path, lineBrush,
                            style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round))
                        // Fine dotted overlay marks each measured interval without hiding the main curve.
                        drawPath(path, lineBrush,
                            style = Stroke(
                                width = 1.dp.toPx(),
                                cap = StrokeCap.Round,
                                pathEffect = PathEffect.dashPathEffect(floatArrayOf(2.dp.toPx(), 3.dp.toPx()))
                            ))
                    }
                    segment = mutableListOf()
                }

                chartPoints.forEach { point ->
                    if (breakBefore(point)) flushSegment()
                    val v = value(point)
                    val km = point.distanceKm
                    if (v != null && v.isFinite() && km != null) {
                        val x = left + (km / maxDistance).toFloat().coerceIn(0f, 1f) * width
                        val y = bottom - (v / max).toFloat().coerceIn(0f, 1f) * height
                        segment += Offset(x, y) to v
                    }
                }
                flushSegment()
            }

            drawSeries(
                value = { it.consumptionKwhPer100Km },
                breakBefore = { it.breakBeforeConsumption },
                max = consumptionMax,
                colorForValue = { consumptionColor(it.toFloat()) }
            )
            drawSeries(
                value = { it.speedKmh },
                breakBefore = { it.breakBeforeSpeed },
                max = speedMax,
                colorForValue = { Color(0xFF3B82F6) }
            )
        }
        Column(
            Modifier.width(43.dp).height(150.dp),
            verticalArrangement = Arrangement.SpaceBetween,
            horizontalAlignment = Alignment.End
        ) {
            Text(speedMax.toInt().toString(), color = Color(0xFF3B82F6), fontSize = 9.sp)
            Text("0", color = Muted, fontSize = 9.sp)
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text("0 км", color = Muted, fontSize = 9.sp)
        Text("${"%.1f".format(maxDistance)} км", color = Muted, fontSize = 9.sp)
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text("● Расход, кВт·ч/100 км", color = consumptionColor((consumptionValues.average().takeIf { it.isFinite() } ?: 14.0).toFloat()), fontSize = 10.sp)
        Text("● Скорость, км/ч", color = Color(0xFF3B82F6), fontSize = 10.sp)
    }
    Text("Пройдено, км", color = Muted, fontSize = 9.sp)
}

@Composable
private fun HomeDashboard(
    soc: Double?,
    batteryTempC: Double?,
    consumptionKwhPer100Km: Double?,
    consumptionLabel: String,
    outsideTempC: Double?,
    dailyMileageKm: Double?,
    distanceSinceLastChargeKm: Double?,
    rangeKm: Double?,
    stockRangeKm: Double?,
    rangeDescription: String,
    odometer: Double?,
    vehicleStatus: String,
    headlightsOn: Boolean,
    moving: Boolean,
    charging: Boolean,
) {
    val socValue = soc?.takeIf { it.isFinite() }?.coerceIn(0.0, 100.0)
    val rangeValue = rangeKm?.takeIf { it.isFinite() && it >= 0.0 }
    val socProgress = socValue?.div(100.0)?.toFloat() ?: 0f
    val rangeProgress = rangeValue?.div(350.0)?.coerceIn(0.0, 1.0)?.toFloat() ?: 0f
    val rangeBarColor = animateColorAsState(
        targetValue = rangeValue?.let(::rangeIndicatorColor) ?: Color(0xFF35434B),
        animationSpec = tween(durationMillis = 650),
        label = "dashboard-range-color"
    ).value
    val animatedSocProgress = animateFloatAsState(
        targetValue = socProgress,
        animationSpec = tween(durationMillis = 650),
        label = "dashboard-soc-progress"
    ).value
    val animatedRangeProgress = animateFloatAsState(
        targetValue = rangeProgress,
        animationSpec = tween(durationMillis = 650),
        label = "dashboard-range-progress"
    ).value
    val consumptionValue = consumptionKwhPer100Km?.takeIf { it.isFinite() && it >= 0.0 }
    val consumptionProgress = consumptionValue?.let { (1.0 - it / 30.0).coerceIn(0.0, 1.0).toFloat() } ?: 0f
    val animatedConsumptionProgress = animateFloatAsState(
        targetValue = consumptionProgress,
        animationSpec = tween(durationMillis = 650),
        label = "dashboard-consumption-progress"
    ).value
    val statusColor = if (vehicleStatus == "В пути") Cyan
        else if (vehicleStatus == "Нет связи") Color(0xFFFF6B6B)
        else Color(0xFF62D69B)
    val statusPulse = if (vehicleStatus == "В пути") {
        rememberInfiniteTransition(label = "vehicle-moving-status").animateFloat(
            initialValue = 0.35f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(durationMillis = 850), repeatMode = RepeatMode.Reverse),
            label = "vehicle-moving-pulse"
        ).value
    } else 1f

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = androidx.compose.ui.Alignment.Top
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("EVOLUTE i-JOY", color = Color.White, fontSize = 14.sp, letterSpacing = 1.1.sp)
                    val temperatureValue = batteryTempC?.takeIf { it.isFinite() }
                    Text(
                        "Температура батареи · " + (temperatureValue?.let {
                            "${if (it >= 0.0) "+" else ""}${"%.1f".format(it)}°C"
                        } ?: "— °C"),
                        color = Muted,
                        fontSize = 9.sp,
                        maxLines = 1
                    )
                }
                Column(
                    horizontalAlignment = androidx.compose.ui.Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        vehicleStatus,
                        color = statusColor.copy(alpha = statusPulse),
                        fontSize = 14.sp,
                        maxLines = 1
                    )
                }
            }
            Text(
                "За бортом · " + (outsideTempC?.takeIf { it.isFinite() }?.let {
                    "${if (it > 0.0) "+" else ""}${it.roundToInt()} °C"
                } ?: "— °C"),
                color = Color.White,
                fontSize = 14.sp,
                lineHeight = 18.sp
            )
        }
        Box(Modifier.fillMaxWidth().height(174.dp)) {
            VehicleIllustration(
                Modifier.fillMaxSize(),
                moving = moving,
                headlightsOn = headlightsOn,
                alpha = if (charging) 0.30f else 1f
            )
            if (charging) ChargingOverlay(socValue)
        }

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            DashboardRangeTile(
                title = "ЗАРЯД БАТАРЕИ",
                value = socValue?.let { if (it % 1.0 == 0.0) "${it.toInt()}%" else "${"%.1f".format(it)}%" } ?: "—",
                detail = if (socValue == null) "Ожидание данных" else if (vehicleStatus == "Нет связи") "Последнее значение" else "Текущий заряд",
                progress = animatedSocProgress,
                modifier = Modifier.weight(1f).height(118.dp),
                aboveMaximum = false
            )
            DashboardRangeTile(
                title = if (consumptionLabel == "Текущий") "ТЕКУЩИЙ РАСХОД" else "СРЕДНИЙ РАСХОД",
                value = consumptionValue?.let { "${"%.1f".format(it)} кВт·ч" } ?: "— кВт·ч",
                detail = if (consumptionValue == null) {
                    if (consumptionLabel == "Текущий") "Текущий · ожидание измерений" else "Средний · нет данных"
                } else "$consumptionLabel · на 100 км",
                progress = animatedConsumptionProgress,
                modifier = Modifier.weight(1f).height(118.dp),
                aboveMaximum = false,
                valueColor = consumptionValue?.let { consumptionColor(it.toFloat()) } ?: Color.White
            )
        }
        DashboardRangeTile(
            title = "НАШ ЗАПАС ХОДА",
            value = rangeValue?.let { "${it.toInt()} км" } ?: "— км",
            detail = if (rangeValue == null) "Ожидание собственного расчёта" else rangeDescription,
            progress = animatedRangeProgress,
            modifier = Modifier.fillMaxWidth(),
            aboveMaximum = false,
            solidBarColor = rangeBarColor,
            stockRangeKm = stockRangeKm
        )

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            DashboardMileageTile(
                title = "ДНЕВНОЙ ПРОБЕГ",
                value = dailyMileageKm?.takeIf { it.isFinite() && it >= 0.0 }?.let { "${"%.1f".format(it)} км" } ?: "— км",
                detail = if (dailyMileageKm == null) "Нет времени авто" else "По времени авто",
                modifier = Modifier.weight(1f)
            )
            DashboardMileageTile(
                title = "С ПОСЛЕДНЕЙ ЗАРЯДКИ",
                value = distanceSinceLastChargeKm?.takeIf { it.isFinite() && it >= 0.0 }?.let { "${"%.1f".format(it)} км" } ?: "— км",
                detail = if (distanceSinceLastChargeKm == null) "Нет данных о зарядке" else "После зарядки",
                modifier = Modifier.weight(1f)
            )
            DashboardMileageTile(
                title = "ОБЩИЙ ПРОБЕГ",
                value = odometer?.takeIf { it.isFinite() && it >= 0.0 }?.let { "${"%.1f".format(it)} км" } ?: "— км",
                detail = if (vehicleStatus == "Нет связи") "Последнее значение" else "Одометр авто",
                modifier = Modifier.weight(1f)
            )
        }
    }
}


@Composable
private fun DashboardMileageTile(
    title: String,
    value: String,
    detail: String,
    modifier: Modifier = Modifier
) {
    Card(
        modifier.fillMaxWidth().height(112.dp),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = Panel)
    ) {
        Column(
            Modifier.fillMaxSize().padding(horizontal = 8.dp, vertical = 11.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                title,
                color = Muted,
                fontSize = 9.sp,
                lineHeight = 11.sp,
                letterSpacing = 0.25.sp,
                minLines = 2,
                maxLines = 2
            )
            Text(
                value,
                color = Color.White,
                fontSize = 14.sp,
                lineHeight = 17.sp,
                maxLines = 1
            )
            Text(
                detail,
                color = Muted,
                fontSize = 8.sp,
                lineHeight = 10.sp,
                maxLines = 2
            )
        }
    }
}

@Composable
private fun DashboardRangeTile(
    title: String,
    value: String,
    detail: String,
    progress: Float,
    modifier: Modifier = Modifier,
    aboveMaximum: Boolean,
    solidBarColor: Color? = null,
    stockRangeKm: Double? = null,
    valueColor: Color = Color.White
) {
    Card(
        modifier,
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = Panel)
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = androidx.compose.ui.Alignment.Top) {
                Text(title, color = Muted, fontSize = 10.sp, letterSpacing = 0.65.sp, maxLines = 1)
                if (stockRangeKm != null || title == "НАШ ЗАПАС ХОДА") {
                    Column(horizontalAlignment = androidx.compose.ui.Alignment.End, verticalArrangement = Arrangement.spacedBy(1.dp)) {
                        Text("Штатный", color = Muted, fontSize = 9.sp, lineHeight = 10.sp)
                        Text(stockRangeKm?.takeIf { it.isFinite() && it >= 0.0 }?.let { "${it.toInt()} км" } ?: "— км",
                            color = Color.White, fontSize = 13.sp, lineHeight = 15.sp, maxLines = 1)
                    }
                }
            }
            Text(value, color = valueColor, fontSize = 27.sp, lineHeight = 31.sp, maxLines = 1)
            Canvas(Modifier.fillMaxWidth().height(5.dp)) {
                val radius = androidx.compose.ui.geometry.CornerRadius(size.height / 2f)
                drawRoundRect(
                    color = Color(0xFF35434B),
                    cornerRadius = radius
                )
                val fraction = progress.coerceIn(0f, 1f)
                if (fraction > 0f) {
                    val fillWidth = size.width * fraction
                    val fillBrush = if (solidBarColor != null) {
                        Brush.horizontalGradient(
                            colors = listOf(solidBarColor, solidBarColor),
                            startX = 0f,
                            endX = size.width
                        )
                    } else if (aboveMaximum) {
                        Brush.horizontalGradient(
                            colors = listOf(Color(0xFF35C978), Color(0xFF35C978)),
                            startX = 0f,
                            endX = size.width
                        )
                    } else {
                        Brush.horizontalGradient(
                            colors = listOf(
                                Color(0xFFE84D4D),
                                Color(0xFFFFA33D),
                                Color(0xFFFFD34D),
                                Color(0xFF9BD64B),
                                Color(0xFF35C978)
                            ),
                            startX = 0f,
                            endX = size.width
                        )
                    }
                    drawRoundRect(
                        brush = fillBrush,
                        size = androidx.compose.ui.geometry.Size(fillWidth, size.height),
                        cornerRadius = radius
                    )
                }
            }
            Text(
                detail,
                color = Muted,
                fontSize = 10.sp,
                lineHeight = 13.sp,
                maxLines = 2
            )
        }
    }
}

private fun rangeIndicatorColor(rangeKm: Double): Color {
    // One-kilometre resolution: red at 0 km, yellow at 175 km, green at 350 km.
    val kilometres = rangeKm.roundToInt().coerceIn(0, 350)
    return if (kilometres <= 175) {
        lerp(Color(0xFFE84D4D), Color(0xFFFFD34D), kilometres / 175f)
    } else {
        lerp(Color(0xFFFFD34D), Color(0xFF35C978), (kilometres - 175) / 175f)
    }
}

private fun batteryTemperatureColor(temperatureC: Float): Color {
    // Continue the blue-to-yellow hue progression beyond the reference interval.
    val hue = 220f - ((temperatureC + 10f) / 34f) * 165f
    val wrappedHue = ((hue % 360f) + 360f) % 360f
    return Color.hsv(wrappedHue, 0.92f, 1f)
}

@Composable
private fun DashboardMetric(title: String, value: String, detail: String, modifier: Modifier = Modifier) {
    Card(
        modifier,
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = Panel)
    ) {
        Column(Modifier.fillMaxWidth().heightIn(min = 122.dp).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Text(title, color = Muted, fontSize = 10.sp, letterSpacing = 0.8.sp)
            Text(value, color = Color.White, fontSize = 23.sp)
            Text(detail, color = Muted, fontSize = 11.sp, lineHeight = 15.sp)
        }
    }
}

@Composable
private fun ChargingOverlay(soc: Double?) {
    val transition = rememberInfiniteTransition(label = "charging-energy-dots")
    val dotProgress = (0..2).map { index ->
        transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(
                    durationMillis = 1_850,
                    delayMillis = index * 260,
                    easing = LinearEasing
                ),
                repeatMode = RepeatMode.Restart
            ),
            label = "charging-dot-$index"
        ).value
    }
    val pulse = transition.animateFloat(
        initialValue = 0.78f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 850),
            repeatMode = RepeatMode.Reverse
        ),
        label = "charging-energy-glow"
    ).value
    val socText = soc?.takeIf { it.isFinite() }?.let {
        if (it % 1.0 == 0.0) {
            String.format(java.util.Locale("ru", "RU"), "%.0f%%", it)
        } else {
            String.format(java.util.Locale("ru", "RU"), "%.1f%%", it)
        }
    } ?: "—%"

    Box(Modifier.fillMaxSize()) {
        Canvas(Modifier.fillMaxSize()) {
            val centerX = size.width * 0.5f
            val edgeInset = size.width * 0.14f
            val travelDistance = (centerX - edgeInset).coerceAtLeast(0f)
            val y = size.height * 0.50f
            val dotColor = lerp(Color(0xFF35D6CC), Color(0xFF9BE8A7), pulse)
            val glowRadius = 12.dp.toPx()
            val dotRadius = 3.2.dp.toPx()

            // Three independently staggered dots travel from each side toward the SOC.
            dotProgress.forEach { progress ->
                val fade = if (progress < 0.88f) 1f
                    else ((1f - progress) / 0.12f).coerceIn(0f, 1f)
                val alpha = fade * (0.78f + pulse * 0.22f)
                val left = Offset(edgeInset + travelDistance * progress, y)
                val right = Offset(size.width - left.x, y)

                for (point in listOf(left, right)) {
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                dotColor.copy(alpha = alpha * 0.42f),
                                dotColor.copy(alpha = alpha * 0.14f),
                                Color.Transparent
                            ),
                            center = point,
                            radius = glowRadius
                        ),
                        radius = glowRadius,
                        center = point
                    )
                    drawCircle(
                        color = dotColor.copy(alpha = alpha),
                        radius = dotRadius,
                        center = point
                    )
                }
            }
        }

        Text(
            text = "Зарядка",
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 22.dp),
            color = Color(0xFF9BE8A7),
            fontSize = 12.sp,
            letterSpacing = 0.7.sp
        )
        Text(
            text = socText,
            modifier = Modifier.align(Alignment.Center),
            color = Color.White.copy(alpha = pulse),
            fontSize = 29.sp,
            lineHeight = 33.sp
        )
    }
}

@Composable
private fun VehicleIllustration(
    modifier: Modifier = Modifier,
    moving: Boolean = false,
    headlightsOn: Boolean = false,
    alpha: Float = 1f
) {
    val vehicleBitmap = ImageBitmap.imageResource(id = R.drawable.vehicle_ijoy)
    val transition = rememberInfiniteTransition(label = "vehicle-motion")

    val verticalMotion = if (moving) {
        transition.animateFloat(
            initialValue = 0f,
            targetValue = -1.2f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 700, easing = LinearEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "vehicle-body-bounce"
        ).value
    } else 0f

    val roadPhase = if (moving) {
        transition.animateFloat(
            initialValue = 0f,
            targetValue = 26f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 900, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "vehicle-road-phase"
        ).value
    } else 0f

    val headlightAlpha by animateFloatAsState(
        targetValue = if (headlightsOn) 1f else 0f,
        animationSpec = tween(durationMillis = 520),
        label = "vehicle-headlight-fade"
    )

    Box(modifier = modifier.clipToBounds()) {
        // Draw the road first so the vehicle body and tyres remain in front of it.
        Canvas(Modifier.fillMaxSize()) {
            val scale = minOf(
                size.width / vehicleBitmap.width.toFloat(),
                size.height / vehicleBitmap.height.toFloat()
            )
            val imageLeft = (size.width - vehicleBitmap.width * scale) / 2f
            val imageTop = (size.height - vehicleBitmap.height * scale) / 2f + verticalMotion.dp.toPx()

            // The original illustration is 1244×658; animation coordinates use a 1280×720 design grid.
            fun pngPoint(x: Float, y: Float): Offset = Offset(
                imageLeft + x * (vehicleBitmap.width / 1280f) * scale,
                imageTop + y * (vehicleBitmap.height / 720f) * scale
            )

            if (moving) {
                // Road follows the visible front-to-rear wheel span with small outer margins.
                // Its cross-section is widened and kept within the illustration's actual bounds.
                val roadNearStart = pngPoint(650f, 640f)
                val roadFarStart = pngPoint(1190f, 520f)
                val roadFarEnd = pngPoint(1190f, 600f)
                val roadNearEnd = pngPoint(650f, 720f)
                val roadSurface = Path().apply {
                    moveTo(roadNearStart.x, roadNearStart.y)
                    lineTo(roadFarStart.x, roadFarStart.y)
                    lineTo(roadFarEnd.x, roadFarEnd.y)
                    lineTo(roadNearEnd.x, roadNearEnd.y)
                    close()
                }
                drawPath(
                    path = roadSurface,
                    color = Color(0xFF15232C).copy(alpha = 0.68f)
                )
                drawPath(
                    path = roadSurface,
                    color = Color(0xFF8FA7B5).copy(alpha = 0.30f),
                    style = Stroke(width = 1.6.dp.toPx())
                )

                val centerStart = pngPoint(650f, 680f)
                val centerEnd = pngPoint(1190f, 560f)
                val dx = centerEnd.x - centerStart.x
                val dy = centerEnd.y - centerStart.y
                val vectorLength = kotlin.math.sqrt(dx * dx + dy * dy).coerceAtLeast(1f)
                val tangentX = dx / vectorLength
                val tangentY = dy / vectorLength
                val normalX = -tangentY
                val normalY = tangentX
                val phase = (roadPhase / 26f).coerceIn(0f, 1f)

                for (index in 0..3) {
                    val position = (index * 0.31f + phase) % 1f
                    val scaleAtDepth = 1f - 0.48f * position
                    val center = Offset(
                        centerStart.x + dx * position,
                        centerStart.y + dy * position
                    )
                    val halfLength = 24f * scaleAtDepth
                    val halfWidth = 6.5f * scaleAtDepth
                    val alongX = tangentX * halfLength
                    val alongY = tangentY * halfLength
                    val acrossX = normalX * halfWidth
                    val acrossY = normalY * halfWidth
                    val marker = Path().apply {
                        moveTo(center.x - alongX - acrossX, center.y - alongY - acrossY)
                        lineTo(center.x + alongX - acrossX, center.y + alongY - acrossY)
                        lineTo(center.x + alongX + acrossX, center.y + alongY + acrossY)
                        lineTo(center.x - alongX + acrossX, center.y - alongY + acrossY)
                        close()
                    }
                    drawPath(
                        path = marker,
                        color = Color(0xFFE7F4FA).copy(alpha = 0.82f - 0.22f * position)
                    )
                }
            }
        }

        Image(
            painter = painterResource(id = R.drawable.vehicle_ijoy),
            contentDescription = "Загруженное изображение Evolute i-JOY",
            modifier = Modifier.fillMaxSize().offset(y = verticalMotion.dp),
            contentScale = ContentScale.Fit,
            alpha = alpha
        )

        // Headlights remain above the car image; road is intentionally behind it.
        Canvas(Modifier.fillMaxSize()) {
            val scale = minOf(
                size.width / vehicleBitmap.width.toFloat(),
                size.height / vehicleBitmap.height.toFloat()
            )
            val imageLeft = (size.width - vehicleBitmap.width * scale) / 2f
            val imageTop = (size.height - vehicleBitmap.height * scale) / 2f + verticalMotion.dp.toPx()

            fun pngPoint(x: Float, y: Float): Offset = Offset(
                imageLeft + x * (vehicleBitmap.width / 1280f) * scale,
                imageTop + y * (vehicleBitmap.height / 720f) * scale
            )

            if (headlightAlpha > 0.001f) {
                val glowAlpha = headlightAlpha * alpha
                val nearHeadlight = pngPoint(588f, 294f)
                val farHeadlight = pngPoint(47f, 301f)

                drawOval(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            Color.White.copy(alpha = 0.98f * glowAlpha),
                            Color(0xFFD9F3FF).copy(alpha = 0.72f * glowAlpha),
                            Color(0xFF9EDCFF).copy(alpha = 0.22f * glowAlpha),
                            Color.Transparent
                        ),
                        center = nearHeadlight,
                        radius = 52f * scale
                    ),
                    topLeft = nearHeadlight - Offset(52f * scale, 22f * scale),
                    size = Size(104f * scale, 44f * scale)
                )
                drawOval(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            Color.White.copy(alpha = 0.96f * glowAlpha),
                            Color(0xFFD9F3FF).copy(alpha = 0.68f * glowAlpha),
                            Color.Transparent
                        ),
                        center = farHeadlight,
                        radius = 31f * scale
                    ),
                    topLeft = farHeadlight - Offset(31f * scale, 15f * scale),
                    size = Size(62f * scale, 30f * scale)
                )

                // Bright cores make the headlamps visibly illuminate even on a small screen.
                drawOval(
                    color = Color.White.copy(alpha = 0.96f * glowAlpha),
                    topLeft = nearHeadlight - Offset(12f * scale, 5f * scale),
                    size = Size(24f * scale, 10f * scale)
                )
                drawOval(
                    color = Color.White.copy(alpha = 0.94f * glowAlpha),
                    topLeft = farHeadlight - Offset(8f * scale, 4f * scale),
                    size = Size(16f * scale, 8f * scale)
                )
                drawLine(
                    color = Color.White.copy(alpha = 0.98f * glowAlpha),
                    start = pngPoint(560f, 293f),
                    end = pngPoint(620f, 293f),
                    strokeWidth = 3.2f * scale,
                    cap = StrokeCap.Round
                )
                drawLine(
                    color = Color.White.copy(alpha = 0.96f * glowAlpha),
                    start = pngPoint(39f, 301f),
                    end = pngPoint(55f, 301f),
                    strokeWidth = 2.6f * scale,
                    cap = StrokeCap.Round
                )
            }
        }
    }
}

private fun formatObservedDuration(durationMs: Long): String {
    val totalSeconds = durationMs.coerceAtLeast(0L) / 1_000L
    if (totalSeconds < 60L) return "$totalSeconds сек"
    val totalMinutes = totalSeconds / 60L
    if (totalMinutes < 60L) return "$totalMinutes мин"
    val hours = totalMinutes / 60L
    val minutes = totalMinutes % 60L
    if (hours < 24L) return if (minutes == 0L) "$hours ч" else "$hours ч $minutes мин"
    val days = hours / 24L
    val remainingHours = hours % 24L
    return if (remainingHours == 0L) "$days д" else "$days д $remainingHours ч"
}

@Composable
private fun MetricCard(title: String, value: String, detail: String) {
    Card(Modifier.fillMaxWidth().padding(bottom = 12.dp), shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = Panel)) {
        Column(Modifier.padding(18.dp)) {
            Text(title, color = Muted)
            Text(value, color = Color.White, fontSize = 26.sp)
            Text(detail, color = Muted, fontSize = 12.sp)
        }
    }
}

@Composable
private fun BatteryTrendChart(title: String, values: List<Double?>, unit: String) {
    val measured = values.filterNotNull().filter { it.isFinite() }
    if (measured.isEmpty()) return
    val minimum = measured.minOrNull() ?: return
    val maximum = measured.maxOrNull() ?: return
    val span = (maximum - minimum).takeIf { it > 0.000001 } ?: 1.0
    val lower = minimum - span * 0.12
    val upper = maximum + span * 0.12
    Card(
        Modifier.fillMaxWidth().padding(bottom = 12.dp),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = Panel)
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(title, color = Color.White)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("${"%.1f".format(maximum)} $unit", color = Muted, fontSize = 11.sp)
                Text("${"%.1f".format(minimum)} $unit", color = Muted, fontSize = 11.sp)
            }
            Canvas(Modifier.fillMaxWidth().height(116.dp)) {
                val left = 8f
                val right = size.width - 8f
                val top = 8f
                val bottom = size.height - 8f
                for (i in 0..3) {
                    val y = top + (bottom - top) * i / 3f
                    drawLine(Muted.copy(alpha = 0.22f), androidx.compose.ui.geometry.Offset(left, y),
                        androidx.compose.ui.geometry.Offset(right, y), strokeWidth = 1f)
                }
                val path = Path()
                var hasSegment = false
                values.forEachIndexed { index, value ->
                    if (value == null || !value.isFinite()) {
                        hasSegment = false
                    } else {
                        val x = if (values.size <= 1) (left + right) / 2f
                            else left + (right - left) * index / (values.size - 1).toFloat()
                        val y = bottom - ((value - lower) / (upper - lower)).toFloat() * (bottom - top)
                        if (!hasSegment) {
                            path.moveTo(x, y)
                            hasSegment = true
                        } else {
                            path.lineTo(x, y)
                        }
                        drawCircle(Cyan, radius = 3.5f, center = androidx.compose.ui.geometry.Offset(x, y))
                    }
                }
                drawPath(path, Cyan, style = Stroke(width = 3f))
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Начало поездки", color = Muted, fontSize = 10.sp)
                Text("Конец поездки", color = Muted, fontSize = 10.sp)
            }
        }
    }
}
