package com.evolute.telemetrypro

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.evolute.telemetrypro.data.TelemetrySnapshot
import com.evolute.telemetrypro.data.BatteryHistoryAnalyzer
import com.evolute.telemetrypro.data.ChargingSessionAnalyzer
import com.evolute.telemetrypro.data.DrivingEfficiencyAnalyzer
import com.evolute.telemetrypro.data.KeystoreTokenStore
import com.evolute.telemetrypro.data.ApiClient
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import org.json.JSONObject
import java.io.IOException
import com.evolute.telemetrypro.data.SnapshotDb
import com.evolute.telemetrypro.data.TripHistoryAnalyzer
import com.evolute.telemetrypro.data.VehicleTimeZoneResolver
import com.evolute.telemetrypro.data.TripBatteryComparisonAnalyzer
import com.evolute.telemetrypro.data.RangeEstimator
import com.evolute.telemetrypro.data.VehicleMovementState
import com.evolute.telemetrypro.data.TripRecord
import com.evolute.telemetrypro.data.ChargingSession
import com.evolute.telemetrypro.data.SocSample
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val Graphite = Color(0xFF101820)
private val Panel = Color(0xFF1B2933)
private val Cyan = Color(0xFF28D7D0)
private val Muted = Color(0xFF9FB0BA)

private data class RefreshState(
    val snapshot: TelemetrySnapshot?,
    val count: Long,
    val estimate: RangeEstimator.Estimate?,
    val capturedAtMs: Long?,
    val telemetryGaps: TelemetryGapAnalyzer.Report,
    val vehicleState: VehicleMovementState.State,
    val diagnostics: String
)

class MainActivity : ComponentActivity() {
    private lateinit var tokenStore: KeystoreTokenStore

    private fun ensurePython() {
        if (!Python.isStarted()) Python.start(AndroidPlatform(applicationContext))
    }

    private fun requestSms(phone: String) {
        require(phone.length in 8..15) { "Введите телефон с кодом страны" }
        ensurePython()
        val raw = Python.getInstance().getModule("evaconnect_android")
            .callAttr("request_otp", phone.trim().removePrefix("+"), "RU").toString()
        val result = JSONObject(raw)
        if (!result.optBoolean("ok", false)) throw IOException(result.optString("error", "Не удалось отправить SMS"))
    }

    private fun signIn(phone: String, code: String) {
        ensurePython()
        val raw = Python.getInstance().getModule("evaconnect_android")
            .callAttr("sign_in", phone.trim().removePrefix("+"), code.trim()).toString()
        val result = JSONObject(raw)
        if (!result.optBoolean("ok", false)) throw IOException(result.optString("error", "Ошибка SMS-авторизации"))
        val access = result.optString("access_token")
        val refresh = result.optString("refresh_token")
        if (access.isBlank() || refresh.isBlank()) throw IOException("EVACONNECT не вернул пару токенов")
        tokenStore.save(ApiClient.Tokens(access, refresh,
            result.optString("user_id").takeIf { it.isNotBlank() },
            result.optString("user_token").takeIf { it.isNotBlank() },
            result.optString("widget_id").takeIf { it.isNotBlank() }))
        ContextCompat.startForegroundService(this, Intent(this, CollectorService::class.java))
    }
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        tokenStore = KeystoreTokenStore(this)
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        val existingSession = runCatching { tokenStore.get() != null }.getOrDefault(false)
        setContent {
            TelemetryProApp(
                hasSession = existingSession,
                onSessionAvailable = { runCatching { tokenStore.get() != null }.getOrDefault(false) },
                onRequestOtp = { phone -> withContext(Dispatchers.IO) { requestSms(phone) } },
                onLogin = { phone, code -> withContext(Dispatchers.IO) { signIn(phone, code) } },
                onRefresh = {
                    val db = SnapshotDb.get(this)
                    val latest = db.latest()
                    val estimator = RangeEstimator()
                    val rangeSamples = db.recentSamples()
                    rangeSamples.forEach(estimator::add)
                    val rangeSoc = if (latest?.online == true) latest.soc else rangeSamples.lastOrNull { it.online }?.socPercent
                    val rangeFallback = latest?.takeIf { it.online }?.stockRange
                    val rangeEstimate = rangeSoc?.let { estimator.estimate(it, rangeFallback) }
                    val nowMs = System.currentTimeMillis()
                    val gapReport = TelemetryGapAnalyzer.analyze(
                        db.captureTimesSince(nowMs - TelemetryGapAnalyzer.WINDOW_MS),
                        nowMs
                    )
                    RefreshState(latest, db.count(), rangeEstimate, db.latestCapturedAtMs(), gapReport,
                        VehicleMovementState.analyze(db.vehicleMovementSamples()),
                        CollectionDiagnostics.summary(this))
                },
                onTripHistory = {
                    TripHistoryAnalyzer.analyze(
                        SnapshotDb.get(this).tripHistorySamples(),
                        zoneForCoordinates = VehicleTimeZoneResolver::zoneForCoordinates
                    )
                },
                onTripBatteryComparison = {
                    val db = SnapshotDb.get(this)
                    val trips = TripHistoryAnalyzer.analyze(
                        db.tripHistorySamples(),
                        zoneForCoordinates = VehicleTimeZoneResolver::zoneForCoordinates
                    ).trips
                    TripBatteryComparisonAnalyzer.analyze(trips, db.tripBatterySamples())
                },
                onChargingHistory = {
                    ChargingSessionAnalyzer.analyze(SnapshotDb.get(this).tripHistorySamples())
                },
                onDrivingEfficiency = {
                    DrivingEfficiencyAnalyzer.analyze(SnapshotDb.get(this).tripHistorySamples())
                },
                onBatteryHistory = { periodMs ->
                    val db = SnapshotDb.get(this)
                    val cutoff = periodMs?.let { System.currentTimeMillis() - it }
                    BatteryHistoryAnalyzer.analyze(db.batteryHistory(cutoff))
                },
                onRecordedTrips = { SnapshotDb.get(this).recentTrips(30) },
                onRecordedChargingSessions = { SnapshotDb.get(this).recentChargingSessions(30) },
                onSocSamples = { sinceMs -> SnapshotDb.get(this).recentSocSamples(sinceMs) },
                onTimezoneDiagnostics = { SnapshotDb.get(this).timezoneDiagnostics() }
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
    onRecordedTrips: suspend () -> List<TripRecord>,
    onRecordedChargingSessions: suspend () -> List<ChargingSession>,
    onSocSamples: suspend (Long) -> List<SocSample>,
    onTimezoneDiagnostics: suspend () -> String
) {
    val scope = rememberCoroutineScope()
    var phone by rememberSaveable { mutableStateOf("") }
    var smsCode by rememberSaveable { mutableStateOf("") }
    var session by remember { mutableStateOf(hasSession) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf(if (hasSession) "Авторизация EVACONNECT сохранена" else "Войдите по SMS для подключения автомобиля") }
    var tab by remember { mutableStateOf("Главная") }
    var showAdditional by rememberSaveable { mutableStateOf(true) }
    var showTechnicalSensors by rememberSaveable { mutableStateOf(true) }
    var snapshot by remember { mutableStateOf<TelemetrySnapshot?>(null) }
    var count by remember { mutableLongStateOf(0L) }
    var capturedAtMs by remember { mutableStateOf<Long?>(null) }
    var telemetryGaps by remember { mutableStateOf(TelemetryGapAnalyzer.Report.empty()) }
    var vehicleState by remember { mutableStateOf(VehicleMovementState.State.UNKNOWN) }
    var diagnostics by remember { mutableStateOf("Диагностика ещё не загружена") }
    var clockNowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var estimate by remember { mutableStateOf<RangeEstimator.Estimate?>(null) }
    var batteryPeriodMs by rememberSaveable { mutableStateOf<Long?>(604_800_000L) }
    var batteryReport by remember { mutableStateOf<BatteryHistoryAnalyzer.Report?>(null) }
    var recordedTrips by remember { mutableStateOf<List<TripRecord>>(emptyList()) }
    var recordedChargingSessions by remember { mutableStateOf<List<ChargingSession>>(emptyList()) }
    var socSamples by remember { mutableStateOf<List<SocSample>>(emptyList()) }
    var socPeriodDays by rememberSaveable { mutableIntStateOf(1) }
    var selectedSocIndex by remember { mutableIntStateOf(0) }
    var tripReport by remember { mutableStateOf<TripHistoryAnalyzer.Report?>(null) }
    var tripBatteryReport by remember { mutableStateOf<TripBatteryComparisonAnalyzer.Report?>(null) }
    var chargingReport by remember { mutableStateOf<ChargingSessionAnalyzer.Report?>(null) }
    var chargingLoading by remember { mutableStateOf(false) }
    var efficiencyReport by remember { mutableStateOf<DrivingEfficiencyAnalyzer.Report?>(null) }
    var efficiencyLoading by remember { mutableStateOf(false) }
    var tripLoading by remember { mutableStateOf(false) }
    var batteryLoading by remember { mutableStateOf(false) }
    var refreshInFlight by remember { mutableStateOf(false) }

    fun refresh() {
        if (refreshInFlight) return
        refreshInFlight = true
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) { onRefresh() }
                snapshot = result.snapshot
                count = result.count
                estimate = result.estimate
                capturedAtMs = result.capturedAtMs
                telemetryGaps = result.telemetryGaps
                vehicleState = result.vehicleState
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
                    status = "Сессия EVACONNECT недоступна • выполните вход по SMS"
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
            } catch (e: Exception) {
                status = e.message ?: "Не удалось прочитать историю поездок"
            } finally {
                tripLoading = false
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

    LaunchedEffect(session, tab, count, socPeriodDays) {
        if (session && (tab == "Батарея" || tab == "Поездки" || tab == "Зарядки")) {
            try {
                val since = System.currentTimeMillis() - socPeriodDays.toLong() * 86_400_000L
                val loaded = withContext(Dispatchers.IO) { onSocSamples(since) }
                socSamples = loaded
                selectedSocIndex = (loaded.size - 1).coerceAtLeast(0)
                recordedChargingSessions = withContext(Dispatchers.IO) { onRecordedChargingSessions() }
                if (tab == "Поездки") recordedTrips = withContext(Dispatchers.IO) { onRecordedTrips() }
            } catch (e: Exception) {
                status = e.message ?: "Не удалось загрузить журнал"
            }
        }
    }

    MaterialTheme(colorScheme = darkColorScheme(
        background = Graphite, surface = Panel, primary = Cyan,
        onBackground = Color.White, onSurface = Color.White
    )) {
        Column(Modifier.fillMaxSize().background(Graphite).verticalScroll(rememberScrollState()).padding(18.dp)) {
            Text("EVOLUTE", color = Cyan, fontSize = 13.sp)
            Text("Telemetry Pro", color = Color.White, fontSize = 28.sp)
            Text("i-JOY • локальная телеметрия", color = Muted)
            Spacer(Modifier.height(18.dp))
            if (!session) {
                Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(18.dp)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Авторизация EVACONNECT по SMS", color = Cyan, fontSize = 18.sp)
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
                            status = "Запрашиваем SMS-код EVACONNECT…"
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
                                } catch (e: Exception) { status = e.message ?: "Не удалось войти в EVACONNECT" }
                                finally { busy = false }
                            }
                        }, modifier = Modifier.fillMaxWidth()) {
                            Text(if (busy) "Подождите…" else "Войти и подключить автомобиль")
                        }
                    }
                }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf("Главная", "Батарея", "Поездки", "Зарядки", "Аналитика", "Техника").forEach {
                        FilterChip(selected = tab == it, onClick = { tab = it }, label = { Text(it, fontSize = 10.sp) })
                    }
                }
                Spacer(Modifier.height(12.dp))
                MetricCard(
                    "Свежесть получения телеметрии",
                    if (TelemetryFreshness.isStale(capturedAtMs, clockNowMs)) "Нет новых снимков" else "Снимки сохраняются",
                    TelemetryFreshness.label(capturedAtMs, clockNowMs)
                )
                MetricCard(
                    "Обновление состояния автомобиля",
                    TelemetryFreshness.apiStateLabel(snapshot?.updatedAt, clockNowMs),
                    "Время carStateUpdatedAt из API; отдельно от времени сохранения снимка"
                )
                when (tab) {
                    "Главная" -> {
                        MetricCard("Заряд батареи", snapshot?.let { "${it.soc.toInt()}%" } ?: "—", "Последний локальный снимок")
                        MetricCard(
                            "Запас хода",
                            estimate?.let { "${it.rangeKm.toInt()} км" } ?: "— км",
                            when (estimate?.source) {
                                RangeEstimator.Source.MEASURED_1_KM -> "Расчёт по фактическому расходу SOC • среднее последних 8 км"
                                RangeEstimator.Source.OEM_FALLBACK -> "Штатный прогноз автомобиля • недостаточно истории"
                                else -> "Ожидание данных"
                            }
                        )
                        MetricCard("Одометр", snapshot?.let { "${"%.1f".format(it.odometer)} км" } ?: "—", "Штатный показатель автомобиля")
                        MetricCard(
                            "Интервалы получения снимков • 24 ч",
                            "${telemetryGaps.sampleCount} снимков за 24 ч",
                            TelemetryGapAnalyzer.dashboardDetail(telemetryGaps)
                        )
                        TextButton(onClick = { showAdditional = !showAdditional }) {
                            Text(if (showAdditional) "Скрыть дополнительные показания" else "Показать дополнительные показания")
                        }
                        if (showAdditional) {
                            MetricCard(
                                "Состояние автомобиля",
                                if (TelemetryFreshness.isStale(capturedAtMs, clockNowMs)) "Нет свежих данных" else when (vehicleState) {
                                    VehicleMovementState.State.IN_TRANSIT -> "В пути"
                                    VehicleMovementState.State.NOT_READY -> "Не готов к движению"
                                    VehicleMovementState.State.UNKNOWN -> "Нет данных"
                                },
                                "Состояние определяется только флагом ready из телеметрии"
                            )
                        }
                    }
                    "Батарея" -> {
                        Card(
                            Modifier.fillMaxWidth().padding(bottom = 12.dp),
                            shape = RoundedCornerShape(18.dp),
                            colors = CardDefaults.cardColors(containerColor = Panel)
                        ) {
                            Column(Modifier.padding(14.dp)) {
                                Text("График SOC • локальные снимки", color = Cyan, fontSize = 17.sp)
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    listOf(1 to "24 часа", 7 to "7 дней", 30 to "30 дней").forEach { (days, label) ->
                                        FilterChip(selected = socPeriodDays == days,
                                            onClick = { socPeriodDays = days },
                                            label = { Text(label, fontSize = 11.sp) })
                                    }
                                }
                                SocHistoryChart(socSamples, recordedChargingSessions, selectedSocIndex,
                                    onSelect = { selectedSocIndex = it })
                                val selected = socSamples.getOrNull(selectedSocIndex)
                                if (selected != null) {
                                    Text(
                                        "SOC ${"%.1f".format(selected.soc)}% • Одометр ${"%.1f".format(selected.odometer)} км • " +
                                            java.time.Instant.ofEpochMilli(selected.capturedAtMs).atZone(java.time.ZoneId.systemDefault())
                                                .toLocalDateTime().toString().replace('T', ' '),
                                        color = Muted, fontSize = 12.sp
                                    )
                                }
                            }
                        }
                        BatteryHistoryPanel(
                            report = batteryReport,
                            periodMs = batteryPeriodMs,
                            onPeriodChange = { batteryPeriodMs = it },
                            loading = batteryLoading
                        )
                    }
                    "Поездки" -> {
                        Text("Сохранённый журнал поездок", color = Cyan, fontSize = 16.sp)
                        if (recordedTrips.isEmpty()) {
                            MetricCard("Записанных поездок пока нет", "Ожидание движения",
                                "Запись начнётся после подтверждения READY и движения по одометру или GPS")
                        } else {
                            recordedTrips.forEach { trip ->
                                val tripZone = trip.startLat?.let { lat ->
                                    trip.startLon?.let { lon -> VehicleTimeZoneResolver.zoneForCoordinates(lat, lon) }
                                } ?: java.time.ZoneId.of("Europe/Moscow")
                                val start = java.time.format.DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm", java.util.Locale.getDefault())
                                    .withZone(tripZone).format(java.time.Instant.ofEpochMilli(trip.startedAtMs))
                                val stateLabel = when (trip.status) {
                                    "charging" -> "Зарядка"
                                    "waiting_after_charge" -> "Ожидание после зарядки"
                                    "waiting_ready_off" -> "Ожидание READY OFF"
                                    "interrupted" -> "Прервана разрывом данных"
                                    else -> if (trip.endedAtMs == null) "Продолжается" else "Завершена"
                                }
                                MetricCard(start, "${"%.1f".format(trip.distanceKm)} км",
                                    "SOC ${"%.1f".format(trip.startSoc)}% → ${"%.1f".format(trip.endSoc)}% • расход ${"%.1f".format(trip.socUsed)} п.п. • $stateLabel")
                            }
                        }
                        val report = tripReport
                        MetricCard(
                            "История поездок",
                            when {
                                tripLoading -> "Загрузка…"
                                report == null -> "Нет данных"
                                else -> "${report.trips.size} поездок"
                            },
                            report?.let {
                                "Локальная реконструкция по одометру • ${it.sampleCount} снимков • исключено разрывов: ${it.excludedGaps}, скачков одометра: ${it.ignoredOdometerJumps}"
                            } ?: "Поездки определяются только по наблюдаемому изменению одометра"
                        )
                        if (report != null) {
                            MetricCard("Поездка за день", "${"%.1f".format(report.distanceTodayKm)} км",
                                "Сумма подтверждённых поездок с начала сегодняшнего дня")
                            MetricCard("С последней зарядки",
                                report.distanceSinceLastChargeKm?.let { "${"%.1f".format(it)} км" } ?: "Нет данных",
                                if (report.distanceSinceLastChargeKm == null) "В локальной истории ещё не зафиксирован достоверный признак зарядки"
                                else "Пробег по подтверждённым участкам после последнего снимка с зарядкой")
                        }
                        if (report != null && report.trips.isEmpty()) {
                            MetricCard("Пока нет подтверждённых поездок", "—", "Нужны последовательные онлайн-снимки с увеличением одометра")
                        }
                        if (report != null && report.trips.isNotEmpty()) {
                            MetricCard(
                                "Сводка по подтверждённым поездкам",
                                "${"%.1f".format(report.totalDistanceKm)} км",
                                "${report.trips.size} поездок • в среднем ${"%.1f".format(report.averageDistanceKm)} км • максимум ${"%.1f".format(report.longestTripKm)} км • наблюдаемый интервал суммарно ${formatObservedDuration(report.totalObservedDurationMs)}, в среднем ${formatObservedDuration(report.averageObservedDurationMs)} • снижение SOC суммарно ${"%.1f".format(report.totalSocUsedPercent)} п.п. (скорость рассчитана по одометру и времени, не является показанием датчика)"
                            )
                        }
                        if (report != null && report.dailySummaries.isNotEmpty()) {
                            Text("Сводка по дням", color = Cyan, fontSize = 16.sp)
                            report.dailySummaries.take(7).forEach { day ->
                                val dayLabel = day.date.format(java.time.format.DateTimeFormatter.ofPattern("dd.MM.yyyy", java.util.Locale.getDefault()))
                                MetricCard(
                                    "Поездки • $dayLabel",
                                    "${day.tripCount} поездок • ${"%.1f".format(day.totalDistanceKm)} км",
                                    "Часовой пояс автомобиля: ${day.timeZoneId} • группировка по дате начала поездки • наблюдаемый интервал: ${formatObservedDuration(day.totalObservedDurationMs)} • снижение SOC: ${"%.1f".format(day.totalSocUsedPercent)} п.п."
                                )
                            }
                        }
                        report?.trips?.forEachIndexed { index, trip ->
                            val tripZone = java.time.ZoneId.of(trip.timeZoneId)
                            val start = java.time.format.DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm", java.util.Locale.getDefault())
                                .withZone(tripZone).format(java.time.Instant.ofEpochMilli(trip.startedAtMs))
                            val end = java.time.format.DateTimeFormatter.ofPattern("HH:mm", java.util.Locale.getDefault())
                                .withZone(tripZone).format(java.time.Instant.ofEpochMilli(trip.endedAtMs))
                            MetricCard(
                                "Поездка ${report.trips.size - index}",
                                "${"%.1f".format(trip.distanceKm)} км",
                                "$start–$end • $\{trip.timeZoneId} • интервал наблюдения: ${formatObservedDuration(trip.observedDurationMs)} • расчётная средняя скорость: ${trip.estimatedAverageSpeedKmh?.let { "${"%.1f".format(it)} км/ч" } ?: "нет данных"} • SOC ${"%.1f".format(trip.startSocPercent)}% → ${"%.1f".format(trip.endSocPercent)}% • снижение ${"%.1f".format(trip.socUsedPercent)} п.п."
                            )
                            val batteryComparison = tripBatteryReport?.comparisons?.firstOrNull {
                                it.tripStartedAtMs == trip.startedAtMs && it.tripEndedAtMs == trip.endedAtMs
                            }
                            if (batteryComparison != null) {
                                MetricCard(
                                    "Показатели батареи • поездка ${report.trips.size - index}",
                                    "SOC ${"%.1f".format(batteryComparison.startSocPercent)}% → ${"%.1f".format(batteryComparison.endSocPercent)}%",
                                    "${batteryComparison.points.size} последовательных снимков • изменение SOC ${if (batteryComparison.socChangePercent >= 0) "+" else ""}${"%.1f".format(batteryComparison.socChangePercent)} п.п."
                                )
                                BatteryTrendChart(
                                    title = "Заряд SOC",
                                    values = batteryComparison.points.map { it.socPercent },
                                    unit = "%"
                                )
                                val measuredTemperatures = batteryComparison.points.map { it.batteryTempC }
                                if (measuredTemperatures.any { it != null }) {
                                    BatteryTrendChart(
                                        title = "Температура тяговой батареи",
                                        values = measuredTemperatures,
                                        unit = "°C"
                                    )
                                } else {
                                    MetricCard("Температура тяговой батареи", "Нет измерений",
                                        "Датчик не передал значения в этой поездке")
                                }
                                val voltageStart = batteryComparison.auxiliaryVoltageStart
                                val voltageEnd = batteryComparison.auxiliaryVoltageEnd
                                if (voltageStart != null && voltageEnd != null) {
                                    MetricCard("Батарея 12 В",
                                        "${"%.2f".format(voltageStart)} → ${"%.2f".format(voltageEnd)} В",
                                        "Отдельный вспомогательный аккумулятор; промежуточные значения сохраняются в снимках")
                                }
                                val measuredVoltages = batteryComparison.points.map { it.auxiliaryVoltageV }
                                if (measuredVoltages.any { it != null }) {
                                    BatteryTrendChart(
                                        title = "Напряжение вспомогательной батареи 12 В",
                                        values = measuredVoltages,
                                        unit = "В"
                                    )
                                } else {
                                    MetricCard("Напряжение батареи 12 В", "Нет измерений",
                                        "Датчик не передал значения в этой поездке")
                                }
                                val firstTime = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault())
                                    .format(java.util.Date(batteryComparison.points.first().capturedAtMs))
                                val lastTime = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault())
                                    .format(java.util.Date(batteryComparison.points.last().capturedAtMs))
                                Text("Время измерений: $firstTime — $lastTime • ${batteryComparison.points.size} снимков",
                                    color = Muted, fontSize = 11.sp)
                            } else {
                                MetricCard("История батареи • поездка ${report.trips.size - index}",
                                    "Недостаточно данных",
                                    "Нужны минимум два последовательных онлайн-снимка без зарядки и разрывов более 90 секунд")
                            }
                        }
                        if (report != null) {
                            Text("Показываются только измеренные SOC, температура тяговой батареи и отдельное напряжение вспомогательной батареи 12 В. Пропуски датчика остаются разрывами графика; значения не интерполируются. Это не оценка ёмкости или энергии в кВт·ч.", color = Muted, fontSize = 11.sp)
                            Text("Расстояние через разрывы телеметрии и скачки одометра не засчитывается. Маршрут и адреса не отображаются: подтверждённого API маршрутов пока нет.", color = Muted, fontSize = 11.sp)
                        }
                    }
                    "Зарядки" -> {
                        Text("Сессии подключения и передачи энергии", color = Cyan, fontSize = 16.sp)
                        if (recordedChargingSessions.isEmpty()) {
                            MetricCard("Новых сессий в журнале пока нет", "Ожидание подключения",
                                "Кабель и передача энергии фиксируются раздельно, если телеметрия содержит соответствующие датчики")
                        } else {
                            recordedChargingSessions.forEach { charge ->
                                val start = java.text.SimpleDateFormat("dd.MM.yyyy HH:mm", java.util.Locale.getDefault())
                                    .format(java.util.Date(charge.cableInsertedAtMs))
                                val cableState = if (charge.cableRemovedAtMs == null) "Кабель подключён" else
                                    "Отключён " + java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault())
                                        .format(java.util.Date(charge.cableRemovedAtMs))
                                val transfer = when {
                                    charge.energyStartedAtMs == null -> "Передача энергии не подтверждена"
                                    charge.energyStoppedAtMs == null -> "Передача энергии началась"
                                    else -> "Передача энергии остановлена"
                                }
                                val socStart = charge.socBeforeEnergy ?: charge.cableInsertedSoc
                                val socEnd = charge.socAfterEnergy
                                val socText = if (socStart != null && socEnd != null)
                                    "SOC ${"%.1f".format(socStart)}% → ${"%.1f".format(socEnd)}%"
                                    else "SOC: недостаточно данных"
                                MetricCard(start, cableState, "$transfer • $socText • " +
                                    if (charge.hasEnergyStateSensor) "есть датчик состояния передачи" else "датчик передачи не распознан")
                            }
                        }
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
                                MetricCard("Подключение ${report.sessions.size - index}", "${"%.1f".format(item.startSocPercent)}% → ${"%.1f".format(item.endSocPercent)}%", "$start–$end • изменение SOC ${if (item.socChangePercent >= 0) "+" else ""}${"%.1f".format(item.socChangePercent)} п.п. • $stateText")
                            }
                        }
                    }
                    "Аналитика" -> {
                        val report = efficiencyReport
                        MetricCard("Расход заряда", when {
                            efficiencyLoading -> "Расчёт…"
                            report?.socPer100Km != null -> "${"%.1f".format(report.socPer100Km)} п.п. / 100 км"
                            else -> "Недостаточно данных"
                        }, "Средний чистый расход SOC по подтверждённым участкам движения; прирост SOC при рекуперации учитывается")
                        if (report != null) {
                            MetricCard("Пробег в расчёте", "${"%.1f".format(report.distanceKm)} км", "${report.intervalCount} валидных интервалов • исключено: ${report.excludedIntervalCount}")
                            MetricCard("Пробег на 1% SOC", report.kmPerSocPercent?.let { "${"%.2f".format(it)} км" } ?: "Недостаточно данных", "Оценка по накопленным наблюдениям, не прогноз запаса хода")
                        }
                        Text("Из расчёта исключаются зарядка, офлайн-снимки, разрывы телеметрии, скачки одометра и резкие изменения SOC. Показатель SOC не равен энергии в кВт·ч.", color = Muted, fontSize = 11.sp)
                    }
                    else -> {
                        var timezoneReport by remember { mutableStateOf("Нажмите «Проверить», чтобы прочитать временные поля последней телеметрии.") }
                        var timezoneBusy by remember { mutableStateOf(false) }
                        Card(
                            Modifier.fillMaxWidth().padding(bottom = 12.dp),
                            shape = RoundedCornerShape(18.dp),
                            colors = CardDefaults.cardColors(containerColor = Panel)
                        ) {
                            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text("Часовой пояс автомобиля", color = Cyan, fontSize = 17.sp)
                                Text(
                                    "Проверка использует GPS-координаты автомобиля из EVACONNECT, определяет часовой пояс офлайн и проверяет carStateUpdatedAt. Координаты и идентификаторы не выводятся.",
                                    color = Muted, fontSize = 12.sp
                                )
                                Button(enabled = !timezoneBusy, onClick = {
                                    timezoneBusy = true
                                    scope.launch {
                                        timezoneReport = try {
                                            withContext(Dispatchers.IO) { onTimezoneDiagnostics() }
                                        } catch (e: Exception) {
                                            e.message ?: "Не удалось прочитать диагностику"
                                        }
                                        timezoneBusy = false
                                    }
                                }) { Text(if (timezoneBusy) "Проверка…" else "Проверить") }
                                Text(timezoneReport, color = Color.White, fontSize = 12.sp)
                            }
                        }
                        TextButton(onClick = { showTechnicalSensors = !showTechnicalSensors }) {
                            Text(if (showTechnicalSensors) "Скрыть технические датчики" else "Показать технические датчики")
                        }
                        if (showTechnicalSensors) {
                            MetricCard("Технические датчики",
                                snapshot?.sensors?.entries?.joinToString("\\n") { "${it.key}: ${it.value}" } ?: "Нет данных",
                                "Показываются только значения, реально полученные от API")
                        }
                    }
                }
                TextButton(onClick = { refresh() }) { Text("Обновить данные") }
                Text("Снимков в локальной базе: $count", color = Muted)
            }
            Spacer(Modifier.height(12.dp))
            Text(status, color = Muted, fontSize = 12.sp)
            Card(Modifier.fillMaxWidth().padding(top = 8.dp), colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(14.dp)) {
                Column(Modifier.padding(12.dp)) {
                    Text("Диагностика сбора телеметрии", color = Cyan, fontSize = 13.sp)
                    Text(diagnostics, color = Muted, fontSize = 11.sp)
                }
            }
            Text("Только чтение через evaconnect-mcp • ключ зашифрован Android Keystore • снимки хранятся локально", color = Muted, fontSize = 11.sp)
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
