package com.evolute.telemetrypro

import android.Manifest
import android.content.pm.PackageManager
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import android.webkit.WebView
import androidx.core.content.ContextCompat
import com.evolute.telemetrypro.data.ApiClient
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import org.json.JSONObject
import java.io.IOException
import com.evolute.telemetrypro.data.KeystoreTokenStore
import com.evolute.telemetrypro.data.SnapshotDb
import com.evolute.telemetrypro.data.RangeEstimator
import com.evolute.telemetrypro.data.TripRecord
import com.evolute.telemetrypro.data.TripMetrics
import com.evolute.telemetrypro.data.TripRoutePoint
import com.evolute.telemetrypro.data.TripRouteGeometry
import com.evolute.telemetrypro.data.ChargingSession
import com.evolute.telemetrypro.data.SocSample
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val Graphite = Color(0xFF0B1117)
private val Panel = Color(0xFF15212A)
private val PanelElevated = Color(0xFF1B2B35)
private val Cyan = Color(0xFF35E0D0)
private val Muted = Color(0xFF91A6B2)

class MainActivity : ComponentActivity() {
    private lateinit var tokenStore: KeystoreTokenStore

    private fun ensurePython() {
        if (!Python.isStarted()) Python.start(AndroidPlatform(applicationContext))
    }

    private fun requestSms(phone: String, country: String) {
        require(phone.length in 8..15) { "Введите телефон с кодом страны" }
        ensurePython()
        val raw = Python.getInstance().getModule("evaconnect_android")
            .callAttr("request_otp", phone.trim().removePrefix("+"), country.trim().uppercase()).toString()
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
    }
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }
    private fun enableGpsRoutes() {
        ContextCompat.startForegroundService(
            this, Intent(this, CollectorService::class.java).setAction("ENABLE_GPS")
        )
    }

    private fun disableGpsRoutes() {
        ContextCompat.startForegroundService(this, Intent(this, CollectorService::class.java).setAction("DISABLE_GPS"))
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        tokenStore = KeystoreTokenStore(this)
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        val existingSession = runCatching { tokenStore.get() != null }.getOrDefault(false)
        if (existingSession) {
            runCatching { ContextCompat.startForegroundService(this, Intent(this, CollectorService::class.java)) }
        }
        setContent {
            TelemetryProApp(
                hasSession = existingSession,
                onRequestCode = { phone, country -> requestSms(phone, country) },
                onLogin = { phone, code ->
                    signIn(phone, code)
                    ContextCompat.startForegroundService(this, Intent(this, CollectorService::class.java))
                },
                onTrips = { SnapshotDb.get(this).recentTrips(30) },
                onAllTrips = { SnapshotDb.get(this).recentTrips(5000) },
                onTripMetrics = { trip -> SnapshotDb.get(this).tripMetrics(trip) },
                onTripRoute = { trip -> SnapshotDb.get(this).tripRoutePoints(trip.id) },
                onTripSocHistory = { trip ->
                    val endMs = trip.endedAtMs ?: trip.lastMovementMs
                    SnapshotDb.get(this).recentSocSamples(trip.startedAtMs, 5000, endMs)
                },
                onActiveTripRoute = { val db = SnapshotDb.get(this); db.activeTrip()?.let { db.tripRoutePoints(it.id) } ?: emptyList() },
                onEnableGps = { enableGpsRoutes() },
                onDisableGps = { disableGpsRoutes() },
                onChargingSessions = { SnapshotDb.get(this).recentChargingSessions(30) },
                onSocHistory = { sinceMs -> SnapshotDb.get(this).recentSocSamples(sinceMs) },
                onRefresh = {
                    val db = SnapshotDb.get(this)
                    val latest = db.latest()
                    val estimator = RangeEstimator()
                    db.recentSamples().forEach(estimator::add)
                    Triple(latest, db.count(), latest?.let { estimator.estimate(it.soc, it.stockRange) })
                }
            )
        }
    }

    override fun onStart() {
        super.onStart()
        val hasSession = runCatching { tokenStore.get() != null }.getOrDefault(false)
        if (hasSession) {
            runCatching { ContextCompat.startForegroundService(this, Intent(this, CollectorService::class.java)) }
        }
    }
}

@Composable
private fun TelemetryProApp(
    hasSession: Boolean,
    onRequestCode: suspend (String, String) -> Unit,
    onLogin: suspend (String, String) -> Unit,
    onTrips: suspend () -> List<TripRecord>,
    onAllTrips: suspend () -> List<TripRecord>,
    onTripMetrics: suspend (TripRecord) -> TripMetrics,
    onTripRoute: suspend (TripRecord) -> List<TripRoutePoint>,
    onTripSocHistory: suspend (TripRecord) -> List<SocSample>,
    onActiveTripRoute: suspend () -> List<TripRoutePoint>,
    onEnableGps: () -> Unit,
    onDisableGps: () -> Unit,
    onChargingSessions: suspend () -> List<ChargingSession>,
    onSocHistory: suspend (Long) -> List<SocSample>,
    onRefresh: suspend () -> Triple<ApiClient.Telemetry?, Long, RangeEstimator.Estimate?>
) {
    val scope = rememberCoroutineScope()
    var phone by remember { mutableStateOf("") }
    var country by remember { mutableStateOf("RU") }
    var code by remember { mutableStateOf("") }
    var session by remember { mutableStateOf(hasSession) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf(if (hasSession) "Сессия найдена" else "Войдите в аккаунт Evolute") }
    var smsSent by remember { mutableStateOf(false) }
    var tab by remember { mutableStateOf("Главная") }
    var snapshot by remember { mutableStateOf<ApiClient.Telemetry?>(null) }
    var count by remember { mutableLongStateOf(0L) }
    var estimate by remember { mutableStateOf<RangeEstimator.Estimate?>(null) }
    var trips by remember { mutableStateOf<List<TripRecord>>(emptyList()) }
    var allTrips by remember { mutableStateOf<List<TripRecord>>(emptyList()) }
    var selectedTrip by remember { mutableStateOf<TripRecord?>(null) }
    var selectedTripMetrics by remember { mutableStateOf<TripMetrics?>(null) }
    var selectedTripRoute by remember { mutableStateOf<List<TripRoutePoint>>(emptyList()) }
    var selectedTripSocSamples by remember { mutableStateOf<List<SocSample>>(emptyList()) }
    var selectedTripSocIndex by remember { mutableIntStateOf(0) }
    var activeTripRoute by remember { mutableStateOf<List<TripRoutePoint>>(emptyList()) }
    var chargingSessions by remember { mutableStateOf<List<ChargingSession>>(emptyList()) }
    var socSamples by remember { mutableStateOf<List<SocSample>>(emptyList()) }
    var socPeriodDays by remember { mutableIntStateOf(1) }
    var selectedSocIndex by remember { mutableIntStateOf(0) }
    var analyticsPeriod by remember { mutableStateOf("День") }

    fun refresh() {
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) { onRefresh() }
                snapshot = result.first
                count = result.second
                estimate = result.third
                trips = withContext(Dispatchers.IO) { onTrips() }
                activeTripRoute = withContext(Dispatchers.IO) { onActiveTripRoute() }
                chargingSessions = withContext(Dispatchers.IO) { onChargingSessions() }
                status = if (snapshot == null) "Ожидание первого снимка телеметрии" else "Данные обновлены локально"
            } catch (e: Exception) { status = e.message ?: "Ошибка чтения данных" }
        }
    }

    LaunchedEffect(session) {
        if (session) {
            refresh()
            while (true) { kotlinx.coroutines.delay(5_000); refresh() }
        }
    }

    LaunchedEffect(session, tab) {
        if (session && (tab == "Батарея" || tab == "Аналитика")) {
            try {
                allTrips = withContext(Dispatchers.IO) { onAllTrips() }
            } catch (e: Exception) {
                status = e.message ?: "Не удалось загрузить историю поездок для аналитики"
            }
        }
    }

    LaunchedEffect(session, tab, socPeriodDays) {
        if (session && tab == "Батарея") {
            try {
                val since = if (socPeriodDays == 0) 0L
                    else System.currentTimeMillis() - socPeriodDays.toLong() * 86_400_000L
                socSamples = withContext(Dispatchers.IO) { onSocHistory(since) }
                selectedSocIndex = (socSamples.size - 1).coerceAtLeast(0)
            } catch (e: Exception) {
                status = e.message ?: "Не удалось загрузить историю SOC"
            }
        }
    }

    MaterialTheme(colorScheme = darkColorScheme(
        background = Graphite, surface = Panel, primary = Cyan,
        onBackground = Color.White, onSurface = Color.White
    )) {
        Scaffold(
            containerColor = Graphite,
            bottomBar = { ProBottomBar(selected = tab, onSelect = { tab = it }) }
        ) { contentPadding ->
        Column(Modifier.fillMaxSize().padding(contentPadding).background(Graphite).verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 16.dp)) {
            Text("EVOLUTE  /  PRO", color = Cyan, fontSize = 12.sp, letterSpacing = 2.sp)
            Text("Ваш автомобиль", color = Color.White, fontSize = 27.sp)
            Text("i-JOY  •  локальная телеметрия", color = Muted, fontSize = 12.sp)
            Spacer(Modifier.height(18.dp))
            if (!session) {
                Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(18.dp)) {
                    Column(Modifier.padding(16.dp)) {
                        Text("Авторизация Evolute", color = Cyan, fontSize = 18.sp)
                        OutlinedTextField(phone, { phone = it.filter(Char::isDigit).take(15) }, label = { Text("Телефон с кодом страны") }, singleLine = true)
                        OutlinedTextField(country, { country = it.take(2).uppercase() }, label = { Text("Код страны") }, singleLine = true)
                        Button(enabled = !busy, onClick = {
                            busy = true
                            scope.launch {
                                try {
                                    withContext(Dispatchers.IO) { onRequestCode(phone, country) }
                                    smsSent = true; status = "SMS-код запрошен"
                                } catch (e: Exception) { status = e.message ?: "Не удалось запросить код" }
                                finally { busy = false }
                            }
                        }) { Text(if (busy) "Подождите…" else "Запросить SMS-код") }
                        if (smsSent) {
                            OutlinedTextField(code, { code = it.filter(Char::isDigit).take(8) }, label = { Text("Код из SMS") }, singleLine = true)
                            Button(enabled = !busy, onClick = {
                                busy = true
                                scope.launch {
                                    try {
                                        withContext(Dispatchers.IO) { onLogin(phone, code) }
                                        session = true
                                        status = "Авторизация успешна • сбор запущен автоматически"
                                    } catch (e: Exception) { status = e.message ?: "Ошибка входа" }
                                    finally { busy = false }
                                }
                            }) { Text("Войти и начать сбор") }
                        }
                    }
                }
            } else {
                Spacer(Modifier.height(4.dp))
                when (tab) {
                    "Главная" -> {
                        SocHeroCard(
                            soc = snapshot?.soc,
                            range = estimate?.rangeKm?.toInt(),
                            subtitle = if (snapshot == null) "Ожидание телеметрии" else "Последний локальный снимок"
                        )
                        MetricCard(
                            "Запас хода",
                            estimate?.let { "${it.rangeKm.toInt()} км" } ?: "— км",
                            when (estimate?.source) {
                                RangeEstimator.Source.MEASURED_10_KM -> "Расчёт по фактическому расходу SOC за последние 10 км"
                                RangeEstimator.Source.OEM_FALLBACK -> "Штатный прогноз автомобиля • недостаточно истории"
                                else -> "Ожидание данных"
                            }
                        )
                        MetricCard("Одометр", snapshot?.let { "${"%.1f".format(it.odometer)} км" } ?: "—", "Штатный показатель автомобиля")
                        MetricCard("Состояние", snapshot?.let { if (it.online) "Онлайн" else "Офлайн" } ?: "Нет данных", status)
                    }
                    "Батарея" -> {
                        val batteryTrips = allTrips.filter { trip ->
                            socPeriodDays == 0 || trip.startedAtMs >= System.currentTimeMillis() - socPeriodDays.toLong() * 86_400_000L
                        }
                        val batteryEnergyTrips = batteryTrips.mapNotNull { trip ->
                            TripMetrics.calculate(trip, emptyList()).energyUsedKwh?.let { trip to it }
                        }
                        val batteryEnergyKwh = batteryEnergyTrips.sumOf { it.second }
                        val batteryDistanceKm = batteryEnergyTrips.sumOf { it.first.distanceKm }
                        val batteryConsumption = if (batteryDistanceKm > 0.0 && batteryEnergyTrips.isNotEmpty())
                            batteryEnergyKwh / batteryDistanceKm * 100.0 else null
                        val socValues = socSamples.map { it.soc }
                        MetricCard("Уровень заряда", snapshot?.let { "SOC ${it.soc.toInt()}%" } ?: "Нет данных",
                            "Текущий SOC по последнему снимку • локальных снимков: $count")
                        MetricCard("Минимальный SOC", socValues.minOrNull()?.let { "${"%.1f".format(it)}%" } ?: "—",
                            "За выбранный период")
                        MetricCard("Максимальный SOC", socValues.maxOrNull()?.let { "${"%.1f".format(it)}%" } ?: "—",
                            "За выбранный период")
                        Card(Modifier.fillMaxWidth().padding(bottom = 12.dp),
                            shape = RoundedCornerShape(18.dp),
                            colors = CardDefaults.cardColors(containerColor = Panel)) {
                            Column(Modifier.padding(14.dp)) {
                                Text("История заряда", color = Color.White, fontSize = 18.sp)
                                Spacer(Modifier.height(8.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                    listOf(1 to "24 ч", 7 to "7 дней", 30 to "30 дней", 0 to "Всё время").forEach { (days, label) ->
                                        FilterChip(selected = socPeriodDays == days,
                                            onClick = { socPeriodDays = days },
                                            label = { Text(label, fontSize = 10.sp) })
                                    }
                                }
                                val selected = socSamples.getOrNull(selectedSocIndex.coerceIn(0, (socSamples.size - 1).coerceAtLeast(0)))
                                SocHistoryChart(socSamples, chargingSessions, selectedSocIndex,
                                    onSelect = { selectedSocIndex = it })
                                if (selected != null) {
                                    Divider(color = Color(0xFF344650))
                                    Spacer(Modifier.height(8.dp))
                                    Text("Выбранный снимок", color = Cyan, fontSize = 13.sp)
                                    Text("${java.time.Instant.ofEpochMilli(selected.capturedAtMs).atZone(java.time.ZoneId.systemDefault()).toLocalDateTime().toString().replace('T', ' ')}",
                                        color = Color.White, fontSize = 14.sp)
                                    Text("SOC ${"%.1f".format(selected.soc)}% • Одометр ${"%.1f".format(selected.odometer)} км",
                                        color = Color.White, fontSize = 13.sp)
                                    val vehicleState = when {
                                        !selected.online -> "Офлайн"
                                        selected.ready -> "READY • автомобиль готов"
                                        else -> "Стоянка"
                                    }
                                    Text("Состояние: $vehicleState • Зарядка: ${if (selected.charging) "Подключена" else "Не подключена"}",
                                        color = Muted, fontSize = 12.sp)
                                    Text("Температура батареи: ${selected.batteryTemp?.let { "${"%.1f".format(it)} °C" } ?: "—"}",
                                        color = Muted, fontSize = 12.sp)
                                    if (selectedIndexInGap(socSamples, selectedSocIndex)) {
                                        Text("Пунктир показывает интервал без снимков; значение между точками не измерялось.",
                                            color = Color(0xFFFFD180), fontSize = 11.sp)
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        TextButton(enabled = selectedSocIndex > 0,
                                            onClick = { selectedSocIndex = (selectedSocIndex - 1).coerceAtLeast(0) }) { Text("← Предыдущий") }
                                        TextButton(enabled = selectedSocIndex < socSamples.lastIndex,
                                            onClick = { selectedSocIndex = (selectedSocIndex + 1).coerceAtMost(socSamples.lastIndex) }) { Text("Следующий →") }
                                    }
                                }
                                Text("Сплошная линия — последовательные снимки; пунктир — перерыв телеметрии более 90 секунд. Голубые отметки — события подключения кабеля.",
                                    color = Muted, fontSize = 11.sp)
                            }
                        }
                        Card(Modifier.fillMaxWidth().padding(bottom = 12.dp),
                            shape = RoundedCornerShape(18.dp),
                            colors = CardDefaults.cardColors(containerColor = Panel)) {
                            Column(Modifier.padding(14.dp)) {
                                Text("Расход энергии", color = Color.White, fontSize = 18.sp)
                                Text("Оценка по изменению SOC в сохранённых поездках; расчётная ёмкость батареи 52 кВт·ч.",
                                    color = Muted, fontSize = 11.sp)
                                Spacer(Modifier.height(8.dp))
                                MetricCard("Израсходовано", if (batteryEnergyValues.isEmpty()) "—" else "${"%.1f".format(batteryEnergyKwh)} кВт·ч",
                                    "За выбранный период")
                                MetricCard("Средний расход", batteryConsumption?.let { "${"%.1f".format(it)} кВт·ч/100 км" } ?: "—",
                                    "По данным сохранённых поездок")
                            }
                        }
                        Card(Modifier.fillMaxWidth().padding(bottom = 12.dp),
                            shape = RoundedCornerShape(18.dp),
                            colors = CardDefaults.cardColors(containerColor = Panel)) {
                            Column(Modifier.padding(14.dp)) {
                                Text("Параметры аккумулятора", color = Color.White, fontSize = 18.sp)
                                val batterySensors = snapshot?.sensors?.entries?.filter { entry ->
                                    val key = entry.key.lowercase()
                                    listOf("battery", "voltage", "current", "power", "temp").any { key.contains(it) }
                                }.orEmpty()
                                if (batterySensors.isEmpty()) {
                                    Text("Напряжение, ток, мощность и температура сейчас не переданы в доступных полях телеметрии.",
                                        color = Muted, fontSize = 12.sp)
                                } else batterySensors.forEach { entry ->
                                    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text(entry.key, color = Muted, fontSize = 12.sp, modifier = Modifier.weight(1f))
                                        Text(entry.value, color = Color.White, fontSize = 12.sp)
                                    }
                                    Divider(color = Color(0xFF263943))
                                }
                            }
                        }
                        MetricCard("Зарядные сессии", "${chargingSessions.size}", "Кабель и передача энергии учитываются отдельно")
                        if (chargingSessions.isEmpty()) {
                            MetricCard("История пока пуста", "Ожидание подключения", "Сессия будет записана при первом обнаружении подключённого разъёма")
                        } else {
                            chargingSessions.forEach { charge ->
                                fun time(ms: Long?): String = ms?.let {
                                    java.time.Instant.ofEpochMilli(it).toString().take(16).replace('T', ' ')
                                } ?: "—"
                                fun temp(value: Double?): String = value?.let { "${"%.1f".format(it)} °C" } ?: "—"
                                fun duration(ms: Long): String = "${ms / 3_600_000} ч ${(ms / 60_000) % 60} мин"
                                val cableDuration = charge.durationMs?.let(::duration) ?: "кабель подключён"
                                val transferDuration = duration(charge.energyDurationMs)
                                val before = (charge.socBeforeEnergy ?: charge.cableInsertedSoc)?.let { "${"%.0f".format(it)}%" } ?: "—"
                                val after = charge.socAfterEnergy?.let { "${"%.0f".format(it)}%" } ?: if (charge.cableRemovedAtMs == null) "ожидание" else "—"
                                val gain = charge.socGain?.let { "${if (it >= 0) "+" else ""}${"%.1f".format(it)} п.п." } ?: "—"
                                val sensorInfo = if (charge.hasEnergyStateSensor) "Индикатор передачи энергии найден" else "Отдельный индикатор передачи энергии пока не распознан"
                                MetricCard(
                                    time(charge.cableInsertedAtMs),
                                    "Кабель: $cableDuration • Передача энергии: $transferDuration",
                                    "Подключение: ${time(charge.cableInsertedAtMs)} • Первая передача: ${time(charge.energyStartedAtMs)} • Последняя остановка: ${time(charge.energyStoppedAtMs)} • Отключение: ${time(charge.cableRemovedAtMs)}\nSOC: $before → $after ($gain) • Температура: ${temp(charge.batteryTempBefore)} → ${temp(charge.batteryTempAfter)}\n$sensorInfo"
                                )
                            }
                        }
                    }
                    "Поездки" -> {
                        if (selectedTrip != null) {
                            val trip = selectedTrip!!
                            val metrics = selectedTripMetrics
                            fun dateTime(ms: Long): String = java.time.Instant.ofEpochMilli(ms)
                                .atZone(java.time.ZoneId.systemDefault())
                                .format(java.time.format.DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm"))
                            fun number(value: Double?, suffix: String): String =
                                value?.let { "${"%.1f".format(it)}$suffix" } ?: "—"
                            TextButton(onClick = {
                                selectedTrip = null
                                selectedTripMetrics = null
                                selectedTripRoute = emptyList()
                                selectedTripSocSamples = emptyList()
                                selectedTripSocIndex = 0
                            }) { Text("← К списку поездок") }
                            Text("Подробности поездки", color = Cyan, fontSize = 19.sp)
                            if (selectedTripRoute.isNotEmpty()) {
                                TripRouteMap(selectedTripRoute, live = trip.endedAtMs == null)
                                selectedTripRoute.lastOrNull()?.courseDegrees?.let { course ->
                                    MetricCard("Последний курс EVACONNECT", "${"%.0f".format(course)}°",
                                        "Направление движения по датчику автомобиля")
                                }
                            }
                            else Text("Маршрут EVACONNECT пока не записан или координаты автомобиля были недоступны.", color = Muted, fontSize = 12.sp)
                            MetricCard("Время начала", dateTime(trip.startedAtMs), "Локальное время устройства")
                            MetricCard("Время окончания", trip.endedAtMs?.let(::dateTime) ?: "Поездка продолжается",
                                if (trip.endedAtMs == null) "Ожидание завершения" else "Локальное время устройства")
                            MetricCard("Пройденное расстояние", number(trip.distanceKm, " км"), "По данным одометра")
                            MetricCard("Средняя скорость", number(metrics?.averageSpeedKmh, " км/ч"),
                                "Расстояние поездки / полное время поездки")
                            val measuredSpeeds = selectedTripRoute.mapNotNull { it.speedMetersPerSecond }
                                .filter { it.isFinite() && it >= 0.0 }.map { it * 3.6 }
                            MetricCard("Максимальная скорость", measuredSpeeds.maxOrNull()?.let { number(it, " км/ч") } ?: "—",
                                "Только если скорость присутствует в точках EVACONNECT")
                            Text("График заряда SOC", color = Cyan, fontSize = 17.sp)
                            if (selectedTripSocSamples.isNotEmpty()) {
                                SocHistoryChart(selectedTripSocSamples, emptyList(), selectedTripSocIndex,
                                    onSelect = { selectedTripSocIndex = it })
                            } else {
                                Text("Снимки SOC для этой поездки не найдены.", color = Muted, fontSize = 12.sp)
                            }
                            Text("График скорости", color = Cyan, fontSize = 17.sp)
                            TripSpeedChart(selectedTripRoute)
                            MetricCard("Начальный SOC", "${"%.1f".format(trip.startSoc)}%", "Заряд в начале поездки")
                            MetricCard("Конечный SOC", "${"%.1f".format(trip.endSoc)}%", "Заряд в конце поездки")
                            MetricCard("Потраченная энергия", number(metrics?.energyUsedKwh, " кВт·ч"),
                                "Оценка по изменению SOC при расчётной ёмкости батареи 52 кВт·ч")
                            MetricCard("Температура батареи",
                                "Мин. ${number(metrics?.minBatteryTempC, " °C")}",
                                "Средняя: ${number(metrics?.averageBatteryTempC, " °C")} • Максимальная: ${number(metrics?.maxBatteryTempC, " °C")} • Замеров: ${metrics?.temperatureSamples ?: 0}")
                            MetricCard("Средний расход", number(metrics?.consumptionKwhPer100Km, " кВт·ч/100 км"),
                                "Расчётная потраченная энергия / расстояние × 100")
                            if (metrics?.energyUsedKwh == null) {
                                Text("Расход энергии не рассчитан: SOC не показывает чистое снижение за поездку или нет достаточных данных.",
                                    color = Muted, fontSize = 11.sp)
                            }
                        } else {
                            val recentDistance = trips.sumOf { it.distanceKm }
                            val recentDurationMs = trips.sumOf { it.durationMs }
                            MetricCard("Поездок", trips.size.toString(), "Последние сохранённые поездки")
                            MetricCard("Общий пробег", "${"%.1f".format(recentDistance)} км",
                                "Сумма по загруженным поездкам")
                            MetricCard("Время в пути", if (recentDurationMs > 0L)
                                "${"%.1f".format(recentDurationMs / 3_600_000.0)} ч" else "—",
                                "Суммарная длительность загруженных поездок")
                            Button(onClick = onEnableGps, modifier = Modifier.fillMaxWidth()) { Text("Включить запись маршрута EVACONNECT") }
                            TextButton(onClick = onDisableGps, modifier = Modifier.fillMaxWidth()) { Text("Выключить запись маршрута EVACONNECT") }
                            Text("Точки берутся только из lat/lon/course EVACONNECT. При включённой записи опрос выполняется каждые 10 секунд во время активной поездки; телефонный GPS и разрешения геолокации не используются. Если координаты отсутствуют или не меняются, пропуски не заполняются искусственно.", color = Muted, fontSize = 11.sp)
                            if (activeTripRoute.isNotEmpty()) {
                                Text("Текущий маршрут", color = Cyan, fontSize = 17.sp)
                                TripRouteMap(activeTripRoute, live = true)
                                activeTripRoute.lastOrNull()?.courseDegrees?.let { course ->
                                    MetricCard("Последний курс EVACONNECT", "${"%.0f".format(course)}°",
                                        "Направление движения по датчику автомобиля")
                                }
                            }
                            MetricCard("Журнал поездок", "${trips.size}", "Начало по READY и движению; координаты — EVACONNECT")
                            if (trips.isEmpty()) {
                                MetricCard("Поездок пока нет", "Ожидание движения", "Запись начнётся при READY ON и подтверждённом движении по одометру или координатам автомобиля")
                            } else {
                                trips.forEach { trip ->
                                    val date = java.time.Instant.ofEpochMilli(trip.startedAtMs)
                                        .atZone(java.time.ZoneId.systemDefault())
                                        .format(java.time.format.DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm"))
                                    val state = when {
                                        trip.endedAtMs != null && trip.status == "interrupted" -> "Завершена с разрывом данных"
                                        trip.endedAtMs != null -> "Завершена"
                                        trip.status == "charging" -> "Ожидание во время подключённой зарядки"
                                        trip.status == "waiting_after_charge" -> "Окно возобновления после зарядки"
                                        trip.status == "waiting_ready_off" -> "Ожидание завершения (READY OFF)"
                                        else -> "Поездка продолжается"
                                    }
                                    MetricCard(
                                        date,
                                        "${"%.1f".format(trip.distanceKm)} км",
                                        "${"%.0f".format(trip.startSoc)}% → ${"%.0f".format(trip.endSoc)}% • $state • Нажмите для подробностей",
                                        onClick = {
                                            scope.launch {
                                                try {
                                                    val loaded = withContext(Dispatchers.IO) { onTripMetrics(trip) }
                                                    val route = withContext(Dispatchers.IO) { onTripRoute(trip) }
                                                    val history = withContext(Dispatchers.IO) { onTripSocHistory(trip) }
                                                    selectedTrip = trip
                                                    selectedTripMetrics = loaded
                                                    selectedTripRoute = route
                                                    selectedTripSocSamples = history
                                                    selectedTripSocIndex = (history.size - 1).coerceAtLeast(0)
                                                } catch (e: Exception) {
                                                    status = e.message ?: "Не удалось загрузить показатели поездки"
                                                }
                                            }
                                        }
                                    )
                                }
                            }
                        }
                    }
                    "Аналитика" -> {
                        val periodDays = when (analyticsPeriod) {
                            "День" -> 1
                            "Неделя" -> 7
                            "Месяц" -> 30
                            else -> 0
                        }
                        val cutoff = if (periodDays == 0) 0L
                            else System.currentTimeMillis() - periodDays.toLong() * 86_400_000L
                        val periodTrips = allTrips.filter { it.startedAtMs >= cutoff }
                        val totalDistance = periodTrips.sumOf { it.distanceKm }
                        val totalDurationMs = periodTrips.sumOf { it.durationMs }
                        val averageDistance = if (periodTrips.isNotEmpty()) totalDistance / periodTrips.size else null
                        val averageSpeed = if (totalDurationMs > 0L) totalDistance / (totalDurationMs / 3_600_000.0) else null
                        val energyTrips = periodTrips.mapNotNull { trip ->
                            TripMetrics.calculate(trip, emptyList()).energyUsedKwh?.let { trip to it }
                        }
                        val energy = energyTrips.sumOf { it.second }
                        val energyDistanceKm = energyTrips.sumOf { it.first.distanceKm }
                        val consumption = if (energyDistanceKm > 0.0 && energyTrips.isNotEmpty())
                            energy / energyDistanceKm * 100.0 else null
                        Card(Modifier.fillMaxWidth().padding(bottom = 12.dp),
                            shape = RoundedCornerShape(18.dp),
                            colors = CardDefaults.cardColors(containerColor = Panel)) {
                            Column(Modifier.padding(14.dp)) {
                                Text("Период аналитики", color = Color.White, fontSize = 18.sp)
                                Spacer(Modifier.height(8.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    listOf("День", "Неделя", "Месяц", "Всё время").forEach { period ->
                                        FilterChip(selected = analyticsPeriod == period,
                                            onClick = { analyticsPeriod = period },
                                            label = { Text(period, fontSize = 10.sp) })
                                    }
                                }
                            }
                        }
                        MetricCard("Пробег", "${"%.1f".format(totalDistance)} км", "За выбранный период")
                        MetricCard("Количество поездок", periodTrips.size.toString(), "Сохранённая история")
                        MetricCard("Время в пути", if (totalDurationMs > 0L) "${"%.1f".format(totalDurationMs / 3_600_000.0)} ч" else "—",
                            "Суммарная длительность")
                        MetricCard("Средняя дистанция", averageDistance?.let { "${"%.1f".format(it)} км" } ?: "—",
                            "На одну поездку")
                        MetricCard("Средняя скорость", averageSpeed?.let { "${"%.1f".format(it)} км/ч" } ?: "—",
                            "Пробег / время в пути")
                        MetricCard("Средний расход", consumption?.let { "${"%.1f".format(it)} кВт·ч/100 км" } ?: "—",
                            "Оценка по SOC и расчётной ёмкости 52 кВт·ч")
                        AnalyticsDistanceChart(periodTrips)
                        Text("Показатели рассчитаны по сохранённой истории поездок (до 5 000 последних записей). Энергия — оценка по изменению SOC, а не прямое измерение счётчиком кВт·ч.",
                            color = Muted, fontSize = 11.sp)
                    }
                    else -> {
                        MetricCard("Автомобиль", "EVOLUTE i-JOY",
                            snapshot?.let { if (it.online) "На связи • пробег ${"%.1f".format(it.odometer)} км" else "Офлайн • пробег ${"%.1f".format(it.odometer)} км" }
                                ?: "Нет данных телеметрии")
                        MetricCard("Последнее обновление", snapshot?.updatedAt ?: "Нет данных",
                            "Время, полученное от телеметрии автомобиля")
                        MetricCard("Текущая скорость", snapshot?.sensors?.entries?.firstOrNull {
                            it.key.contains("speed", true) && it.value.toDoubleOrNull() != null
                        }?.value?.let { "${it} км/ч" } ?: "Нет измерения",
                            "Только если датчик скорости присутствует в ответе")
                        Card(Modifier.fillMaxWidth().padding(bottom = 12.dp),
                            shape = RoundedCornerShape(18.dp),
                            colors = CardDefaults.cardColors(containerColor = Panel)) {
                            Column(Modifier.padding(14.dp)) {
                                Text("Диагностика автомобиля", color = Color.White, fontSize = 18.sp)
                                Text("Текущие ошибки и архив предупреждений появятся здесь, если EVACONNECT начнёт передавать диагностические коды.",
                                    color = Muted, fontSize = 12.sp)
                                Spacer(Modifier.height(8.dp))
                                Text("Диагностические коды сейчас недоступны от подключённого источника. Это не означает, что ошибок нет.",
                                    color = Color(0xFFFFD180), fontSize = 12.sp)
                                Divider(color = Color(0xFF344650))
                                Text("История диагностики", color = Cyan, fontSize = 14.sp)
                                Text("Записей пока нет: источник не предоставляет историю DTC.",
                                    color = Muted, fontSize = 12.sp)
                            }
                        }
                        Card(Modifier.fillMaxWidth().padding(bottom = 12.dp),
                            shape = RoundedCornerShape(18.dp),
                            colors = CardDefaults.cardColors(containerColor = Panel)) {
                            Column(Modifier.padding(14.dp)) {
                                Text("Технические датчики", color = Color.White, fontSize = 18.sp)
                                val sensorEntries = snapshot?.sensors?.entries?.toList().orEmpty()
                                if (sensorEntries.isEmpty()) Text("Нет данных", color = Muted)
                                else sensorEntries.forEach { entry ->
                                    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text(entry.key, color = Muted, fontSize = 12.sp, modifier = Modifier.weight(1f))
                                        Text(entry.value, color = Color.White, fontSize = 12.sp)
                                    }
                                    Divider(color = Color(0xFF263943))
                                }
                            }
                        }
                    }
                }
                TextButton(onClick = { refresh() }) { Text("Обновить данные") }
                Text("Снимков в локальной базе: $count", color = Muted)
            }
            Spacer(Modifier.height(12.dp))
            Text(status, color = Muted, fontSize = 12.sp)
            Text("Только чтение API • защищённое хранение • локальные данные", color = Muted, fontSize = 11.sp)
        }
        }
    }
}



@Composable
private fun TripSpeedChart(points: List<TripRoutePoint>) {
    val speeds = points.mapNotNull { point ->
        point.speedMetersPerSecond?.takeIf { it.isFinite() && it >= 0.0 }?.times(3.6)
    }.takeLast(60)
    if (speeds.isEmpty()) {
        Text("Скорость в точках маршрута EVACONNECT не записана.", color = Muted, fontSize = 12.sp)
        return
    }
    val maxSpeed = speeds.maxOrNull()?.coerceAtLeast(1.0) ?: 1.0
    Card(Modifier.fillMaxWidth().padding(bottom = 12.dp),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = Panel)) {
        Column(Modifier.padding(14.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Скорость, км/ч", color = Muted, fontSize = 12.sp)
                Text("Макс. ${"%.1f".format(maxSpeed)}", color = Cyan, fontSize = 12.sp)
            }
            Row(Modifier.fillMaxWidth().height(96.dp), horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = androidx.compose.ui.Alignment.Bottom) {
                speeds.forEach { speed ->
                    Box(Modifier.weight(1f).fillMaxHeight(),
                        contentAlignment = androidx.compose.ui.Alignment.BottomCenter) {
                        Box(Modifier.fillMaxWidth(0.72f).height((speed / maxSpeed * 88.0).coerceAtLeast(2.0).dp)
                            .background(Cyan, RoundedCornerShape(topStart = 3.dp, topEnd = 3.dp)))
                    }
                }
            }
            Text("Показаны последние ${speeds.size} измерений скорости из точек маршрута.",
                color = Muted, fontSize = 10.sp)
        }
    }
}

@Composable
private fun AnalyticsDistanceChart(trips: List<TripRecord>) {
    val values = trips.sortedBy { it.startedAtMs }.takeLast(12)
    if (values.isEmpty()) {
        MetricCard("Динамика пробега", "Нет данных", "Поездки за выбранный период не сохранены")
        return
    }
    val maxDistance = values.maxOf { it.distanceKm }.coerceAtLeast(0.1)
    Card(Modifier.fillMaxWidth().padding(bottom = 12.dp),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = Panel)) {
        Column(Modifier.padding(14.dp)) {
            Text("Дистанция последних поездок", color = Color.White, fontSize = 16.sp)
            Row(Modifier.fillMaxWidth().height(112.dp), horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = androidx.compose.ui.Alignment.Bottom) {
                values.forEach { trip ->
                    Box(Modifier.weight(1f).fillMaxHeight(),
                        contentAlignment = androidx.compose.ui.Alignment.BottomCenter) {
                        Box(Modifier.fillMaxWidth(0.7f).height((trip.distanceKm / maxDistance * 92.0).coerceAtLeast(2.0).dp)
                            .background(Cyan, RoundedCornerShape(topStart = 3.dp, topEnd = 3.dp)))
                    }
                }
            }
            Text("км на одну поездку • максимум ${"%.1f".format(maxDistance)} км",
                color = Muted, fontSize = 10.sp)
        }
    }
}

@Composable
private fun ProBottomBar(selected: String, onSelect: (String) -> Unit) {
    val items = listOf(
        Triple("Главная", "⌂", "Главная"),
        Triple("Батарея", "◉", "Батарея"),
        Triple("Поездки", "↗", "Поездки"),
        Triple("Аналитика", "▥", "Аналитика"),
        Triple("Техника", "⚙", "Техника")
    )
    NavigationBar(containerColor = Panel, contentColor = Color.White, tonalElevation = 0.dp) {
        items.forEach { (destination, glyph, label) ->
            NavigationBarItem(
                selected = selected == destination,
                onClick = { onSelect(destination) },
                icon = { Text(glyph, fontSize = 19.sp) },
                label = { Text(label, fontSize = 9.sp, maxLines = 1) },
                colors = NavigationBarItemDefaults.colors(
                    selectedIconColor = Cyan,
                    selectedTextColor = Cyan,
                    indicatorColor = Color(0xFF25434A),
                    unselectedIconColor = Muted,
                    unselectedTextColor = Muted
                )
            )
        }
    }
}

@Composable
private fun SocHeroCard(soc: Double?, range: Int?, subtitle: String) {
    val progress = ((soc ?: 0.0) / 100.0).toFloat().coerceIn(0f, 1f)
    Card(
        modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = PanelElevated)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(20.dp),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            Box(contentAlignment = androidx.compose.ui.Alignment.Center, modifier = Modifier.size(116.dp)) {
                CircularProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.fillMaxSize(),
                    color = Cyan,
                    trackColor = Color(0xFF30434D),
                    strokeWidth = 9.dp
                )
                Column(horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
                    Text(soc?.let { "${it.toInt()}%" } ?: "—", color = Color.White, fontSize = 27.sp)
                    Text("ЗАРЯД", color = Muted, fontSize = 9.sp, letterSpacing = 1.sp)
                }
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text("БАТАРЕЯ", color = Muted, fontSize = 11.sp, letterSpacing = 1.5.sp)
                Text(range?.let { "$it км" } ?: "— км", color = Color.White, fontSize = 29.sp)
                Text("Расчётный запас хода", color = Cyan, fontSize = 12.sp)
                Text(subtitle, color = Muted, fontSize = 10.sp)
            }
        }
    }
}

@Composable
private fun TripRouteMap(points: List<TripRoutePoint>, live: Boolean) {
    // Split the route at telemetry gaps; never draw a straight line across missing data.
    val segmentsJson = remember(points) {
        org.json.JSONArray().apply {
            TripRouteGeometry.splitAtGaps(points).forEach { segment ->
                put(org.json.JSONArray().apply {
                    segment.forEach { point ->
                        put(org.json.JSONArray().put(point.latitude).put(point.longitude))
                    }
                })
            }
        }.toString()
    }
    val endLabel = if (live) "Текущее положение" else "Окончание"
    val cameraCommand = if (live) {
        "map.setView(allPts[allPts.length-1],16);"
    } else {
        "if(allPts.length>1) map.fitBounds(L.latLngBounds(allPts).pad(0.15)); else map.setView(allPts[0],16);"
    }
    val html = remember(segmentsJson, endLabel, cameraCommand) {
        """
        <!doctype html><html><head><meta name="viewport" content="width=device-width, initial-scale=1.0">
        <link rel="stylesheet" href="https://unpkg.com/leaflet@1.9.4/dist/leaflet.css">
        <style>html,body,#map{height:100%;margin:0;background:#101820}.leaflet-container{background:#101820}</style>
        <script src="https://unpkg.com/leaflet@1.9.4/dist/leaflet.js"></script></head>
        <body><div id="map"></div><script>
        const segments=$segmentsJson;
        const allPts=segments.flat();
        const map=L.map('map',{zoomControl:true}).setView([48.85,2.35],5);
        L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png',{
          maxZoom:19, attribution:'&copy; OpenStreetMap contributors'
        }).addTo(map);
        if(allPts.length){
          segments.forEach(segment=>{
            if(segment.length>1){
              L.polyline(segment,{color:'#28d7d0',weight:5,opacity:0.9}).addTo(map);
            } else {
              L.circleMarker(segment[0],{radius:3,color:'#28d7d0',fillOpacity:1}).addTo(map);
            }
          });
          L.circleMarker(allPts[0],{radius:7,color:'#fff',fillColor:'#16a34a',fillOpacity:1}).addTo(map).bindPopup('Начало');
          L.circleMarker(allPts[allPts.length-1],{radius:7,color:'#fff',fillColor:'#ef4444',fillOpacity:1}).addTo(map).bindPopup('$endLabel');
          $cameraCommand
        }
        </script></body></html>
        """.trimIndent()
    }
    AndroidView(
        factory = { context ->
            WebView(context).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                setBackgroundColor(android.graphics.Color.rgb(16, 24, 32))
            }
        },
        update = { view ->
            val key = html.hashCode()
            if (view.tag != key) {
                view.tag = key
                view.loadDataWithBaseURL("https://unpkg.com", html, "text/html", "UTF-8", null)
            }
        },
        modifier = Modifier.fillMaxWidth().height(280.dp)
    )
}

private fun selectedIndexInGap(samples: List<SocSample>, index: Int): Boolean =
    index > 0 && index < samples.size && samples[index].gapBefore

@Composable
private fun MetricCard(title: String, value: String, detail: String, onClick: (() -> Unit)? = null) {
    Card(Modifier.fillMaxWidth().padding(bottom = 12.dp).clickable(enabled = onClick != null) {
        onClick?.invoke()
    }, shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = Panel)) {
        Column(Modifier.padding(18.dp)) {
            Text(title, color = Muted)
            Text(value, color = Color.White, fontSize = 26.sp)
            Text(detail, color = Muted, fontSize = 12.sp)
        }
    }
}
