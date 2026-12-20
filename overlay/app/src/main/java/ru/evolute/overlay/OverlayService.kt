package ru.evolute.overlay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.ClipDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Build
import android.os.IBinder
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

class OverlayService : Service() {
    private lateinit var windowManager: WindowManager
    private var widget: View? = null
    private lateinit var params: WindowManager.LayoutParams
    private var density = 1f
    private val mainHandler = Handler(Looper.getMainLooper())
    private var poller: ScheduledExecutorService? = null
    private var consumptionValueView: TextView? = null
    private var remainingValueView: TextView? = null
    private var socValueView: TextView? = null
    private var tripValueView: TextView? = null
    private var vehicleStatusView: TextView? = null
    private var vehicleIconView: VehicleStatusIconView? = null
    private var rangeScaleView: ProgressBar? = null
    private var connectionStatusView: TextView? = null
    private val bluetoothClient by lazy { HeadUnitBluetoothClient(applicationContext) }

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        density = resources.displayMetrics.density
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_HIDE) {
            hideWidget()
        } else {
            startForeground(NOTIFICATION_ID, buildNotification())
            if (intent?.action == ACTION_CHECK) startPolling() else showWidget()
        }
        return START_STICKY
    }

    private fun dp(value: Int) = (value * density).roundToInt()

    private fun showWidget() {
        if (widget != null || !android.provider.Settings.canDrawOverlays(this)) return

        val prefs = getSharedPreferences("overlay", MODE_PRIVATE)
        params = WindowManager.LayoutParams(
            prefs.getInt("width", dp(270)).coerceIn(dp(210), dp(520)),
            prefs.getInt("height", dp(142)).coerceIn(dp(116), dp(300)),
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = prefs.getInt("x", dp(24))
            y = prefs.getInt("y", dp(100))
        }

        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(13), dp(9), dp(9), dp(8))
            background = GradientDrawable().apply {
                setColor(0xF0141B27.toInt())
                cornerRadius = dp(15).toFloat()
                setStroke(dp(1), 0xFF3B526B.toInt())
            }
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val title = TextView(this).apply {
            text = "НАКОПИТЕЛЬНЫЙ РАСХОД"
            textSize = 10f
            letterSpacing = 0.045f
            setTextColor(0xFF9FB2C8.toInt())
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            maxLines = 1
        }
        vehicleStatusView = TextView(this).apply {
            text = "—"
            textSize = 8f
            maxLines = 1
            setSingleLine(true)
            setTextColor(0xFF9FB2C8.toInt())
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(dp(3), 0, dp(3), 0)
            includeFontPadding = false
        }
        vehicleIconView = VehicleStatusIconView(this).apply {
            contentDescription = "Автомобиль: цвет показывает связь с I-joy"
        }
        val close = TextView(this).apply {
            text = "×"
            textSize = 21f
            setTextColor(0xFFDAE4F0.toInt())
            gravity = Gravity.CENTER
            setPadding(dp(9), 0, dp(3), 0)
            setOnClickListener { hideWidget() }
        }
        connectionStatusView = TextView(this).apply {
            text = "●"
            textSize = 14f
            setTextColor(0xFFE5A83B.toInt())
            setPadding(dp(8), 0, dp(8), 0)
            contentDescription = "Открыть диагностику связи с I-joy"
            setOnClickListener {
                val open = Intent(this@OverlayService, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(open)
            }
        }
        header.addView(title, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(vehicleStatusView)
        header.addView(vehicleIconView, LinearLayout.LayoutParams(dp(27), dp(19)))
        header.addView(connectionStatusView)
        header.addView(close)

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(5), 0, dp(5))
        }

        // Left: compact consumption; the unit stays on one line.
        val consumptionColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
        }
        consumptionValueView = TextView(this).apply {
            text = "—"
            textSize = 21f
            setTextColor(Color.WHITE)
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            includeFontPadding = false
        }
        val unit = TextView(this).apply {
            text = "кВт·ч/100 км"
            textSize = 8f
            maxLines = 1
            setSingleLine(true)
            setTextColor(0xFF9FB2C8.toInt())
            includeFontPadding = false
        }
        consumptionColumn.addView(consumptionValueView!!)
        consumptionColumn.addView(unit)

        // Center: remaining estimated range is the dominant value.
        val remainingColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(3), 0, dp(3), 0)
        }
        val remainingLabel = TextView(this).apply {
            text = "ОСТАТОК ЗАПАСА"
            textSize = 8f
            letterSpacing = 0.035f
            maxLines = 1
            setTextColor(0xFF9FB2C8.toInt())
            gravity = Gravity.CENTER
        }
        remainingValueView = TextView(this).apply {
            text = "—"
            textSize = 36f
            maxLines = 1
            setTextColor(Color.WHITE)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            includeFontPadding = false
            gravity = Gravity.CENTER
        }
        val remainingUnit = TextView(this).apply {
            text = "км"
            textSize = 10f
            setTextColor(0xFF9FB2C8.toInt())
            gravity = Gravity.CENTER
        }
        remainingColumn.addView(remainingLabel)
        remainingColumn.addView(remainingValueView!!)
        remainingColumn.addView(remainingUnit)

        // Right: each metric is kept on one line.
        val metrics = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
        }
        fun metricRow(label: String, assignValue: (TextView) -> Unit): LinearLayout {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val labelView = TextView(this).apply {
                text = label
                textSize = 9f
                maxLines = 1
                setSingleLine(true)
                setTextColor(0xFF9FB2C8.toInt())
                includeFontPadding = false
            }
            val valueView = TextView(this).apply {
                text = "—"
                textSize = 15f
                maxLines = 1
                setSingleLine(true)
                setTextColor(0xFFEAF2FA.toInt())
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                gravity = Gravity.END or Gravity.CENTER_VERTICAL
                includeFontPadding = false
            }
            assignValue(valueView)
            row.addView(labelView, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(valueView)
            return row
        }
        metrics.addView(metricRow("SOC") { socValueView = it })
        metrics.addView(
            metricRow("Пробег") { tripValueView = it }.apply { setPadding(0, dp(7), 0, 0) }
        )

        content.addView(consumptionColumn, LinearLayout.LayoutParams(
            0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.95f
        ))
        content.addView(remainingColumn, LinearLayout.LayoutParams(
            0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.35f
        ))
        content.addView(metrics, LinearLayout.LayoutParams(
            0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.15f
        ))

        val scaleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), dp(2), 0)
        }
        val scaleBackground = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(4).toFloat()
            setColor(0xFF344253.toInt())
        }
        val scaleProgress = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(4).toFloat()
            setColor(0xFF27B879.toInt())
        }
        rangeScaleView = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            progressDrawable = LayerDrawable(arrayOf(
                scaleBackground,
                ClipDrawable(scaleProgress, Gravity.START, ClipDrawable.HORIZONTAL)
            )).apply {
                setId(0, android.R.id.background)
                setId(1, android.R.id.progress)
            }
            progressTintList = android.content.res.ColorStateList.valueOf(0xFF27B879.toInt())
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(0xFF344253.toInt())
        }
        scaleRow.addView(rangeScaleView!!, LinearLayout.LayoutParams(0, dp(4), 1f))

        val footer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val footerText = TextView(this).apply {
            text = "ЗАПАС ХОДА · 100% = 350 КМ"
            textSize = 8f
            letterSpacing = 0.06f
            setTextColor(0xFF73869C.toInt())
            setPadding(0, dp(4), 0, 0)
        }
        val resize = TextView(this).apply {
            text = "◢"
            textSize = 15f
            setTextColor(0xFF7890A9.toInt())
            gravity = Gravity.BOTTOM or Gravity.END
            setPadding(dp(12), dp(2), dp(1), 0)
            contentDescription = "Изменить размер виджета"
        }
        footer.addView(footerText, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        footer.addView(resize)

        panel.addView(header)
        panel.addView(content, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ))
        panel.addView(scaleRow)
        panel.addView(footer)

        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        header.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX; downY = event.rawY
                    startX = params.x; startY = params.y
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = startX + (event.rawX - downX).roundToInt()
                    params.y = startY + (event.rawY - downY).roundToInt()
                    runCatching { windowManager.updateViewLayout(panel, params) }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    prefs.edit().putInt("x", params.x).putInt("y", params.y).apply()
                    true
                }
                else -> false
            }
        }

        var resizeRawX = 0f
        var resizeRawY = 0f
        var startWidth = params.width
        var startHeight = params.height
        resize.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    resizeRawX = event.rawX; resizeRawY = event.rawY
                    startWidth = params.width; startHeight = params.height
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val metrics = resources.displayMetrics
                    val maxWidth = (metrics.widthPixels * 0.85f).roundToInt()
                    val maxHeight = (metrics.heightPixels * 0.65f).roundToInt()
                    params.width = (startWidth + event.rawX - resizeRawX).roundToInt().coerceIn(dp(210), maxWidth)
                    params.height = (startHeight + event.rawY - resizeRawY).roundToInt().coerceIn(dp(116), maxHeight)
                    runCatching { windowManager.updateViewLayout(panel, params) }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    prefs.edit().putInt("width", params.width).putInt("height", params.height).apply()
                    true
                }
                else -> false
            }
        }

        widget = panel
        runCatching { windowManager.addView(panel, params) }
            .onFailure { widget = null }
            .onSuccess { startPolling() }
    }

    private fun startPolling() {
        stopPolling()
        val prefs = getSharedPreferences("bridge", MODE_PRIVATE)
        val token = prefs.getString("token", null)
        val host = prefs.getString("host", null)
        val mac = prefs.getString("bt_mac", null)
        if (token.isNullOrBlank() || (host.isNullOrBlank() && mac.isNullOrBlank())) {
            prefs.edit().putString("diag_status", "Телефон I-joy не сопряжён").apply()
            connectionStatusView?.setTextColor(0xFFE5A83B.toInt())
            return
        }
        poller = Executors.newSingleThreadScheduledExecutor().also { executor ->
            executor.scheduleWithFixedDelay({
                val startedAt = System.currentTimeMillis()
                try {
                    var transport = "Bluetooth"
                    val state = if (!mac.isNullOrBlank()) {
                        try {
                            bluetoothClient.fetch(mac, token)
                        } catch (btError: Exception) {
                            if (host.isNullOrBlank()) throw btError
                            transport = "Wi-Fi"
                            HeadUnitApi.fetch(host, token)
                        }
                    } else {
                        transport = "Wi-Fi"
                        HeadUnitApi.fetch(host!!, token)
                    }
                    val now = System.currentTimeMillis()
                    val stateTimestamp = state.optLong("timestampMs", 0L)
                    val dataAgeMs = if (stateTimestamp > 0L) now - stateTimestamp else Long.MAX_VALUE
                    val timestampValid = stateTimestamp > 0L && dataAgeMs >= -5_000L
                    val dataFresh = state.optBoolean("available", false) &&
                        timestampValid && dataAgeMs <= MAX_DATA_AGE_MS
                    val status = when {
                        !state.optBoolean("available", false) -> "Связь есть, Core пока недоступен"
                        !timestampValid -> "Связь есть, время данных не определено"
                        dataAgeMs > MAX_DATA_AGE_MS -> "Связь есть, данные устарели"
                        else -> "Данные Core актуальны"
                    }
                    prefs.edit()
                        .putString("diag_status", status)
                        .putString("diag_transport", transport)
                        .putString("diag_error", "")
                        .putLong("diag_success_ms", now)
                        .putLong("diag_latency_ms", now - startedAt)
                        .putLong("diag_state_timestamp", stateTimestamp)
                        .putLong("diag_data_age_ms", if (timestampValid) dataAgeMs.coerceAtLeast(0L) else -1L)
                        .apply()
                    mainHandler.post {
                        if (dataFresh) renderState(state)
                        else vehicleIconView?.connected = false
                        connectionStatusView?.setTextColor(
                            if (dataFresh) 0xFF27B879.toInt() else 0xFFE5A83B.toInt()
                        )
                    }
                } catch (error: Exception) {
                    prefs.edit()
                        .putString("diag_status", "Нет связи с I-joy")
                        .putString("diag_error", error.message ?: error.javaClass.simpleName)
                        .putLong("diag_latency_ms", System.currentTimeMillis() - startedAt)
                        .apply()
                    mainHandler.post {
                        connectionStatusView?.setTextColor(0xFFE05252.toInt())
                        vehicleIconView?.connected = false
                    }
                }
            }, 0, 1, TimeUnit.SECONDS)
        }
    }

    private fun stopPolling() {
        poller?.shutdownNow()
        poller = null
    }

    private fun renderState(state: org.json.JSONObject) {
        if (widget == null) return
        fun number(key: String): Double? =
            if (state.isNull(key) || !state.has(key)) null
            else state.optDouble(key, Double.NaN).takeIf { it.isFinite() }
        fun fmt(value: Double?): String = value?.let {
            String.format(Locale("ru", "RU"), "%.1f", it)
        } ?: "—"

        consumptionValueView?.text = fmt(number("consumptionKwhPer100Km"))
        val range = number("remainingRangeKm")
        val distance = number("tripDistanceKm")
        remainingValueView?.text = range?.let { it.roundToInt().toString() } ?: "—"
        socValueView?.text = "${fmt(number("socSpent"))}%"
        tripValueView?.text = "${fmt(distance)} км"
        vehicleStatusView?.text = when {
            state.optBoolean("charging", false) || state.optBoolean("chargingCableConnected", false) -> "Зарядка"
            state.optBoolean("tripActive", false) -> "В пути"
            else -> "Стоянка"
        }
        vehicleIconView?.connected = state.optBoolean("online", false)

        val fraction = ((range ?: 0.0) / 350.0).coerceIn(0.0, 1.0)
        val color = when {
            fraction >= 0.60 -> 0xFF27B879.toInt()
            fraction >= 0.30 -> 0xFFE5A83B.toInt()
            else -> 0xFFE05252.toInt()
        }
        rangeScaleView?.apply {
            progress = (fraction * 100.0).roundToInt()
            progressTintList = android.content.res.ColorStateList.valueOf(color)
        }
    }

    private fun hideWidget() {
        stopPolling()
        bluetoothClient.close()
        widget?.let { runCatching { windowManager.removeView(it) } }
        widget = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }


    /** Minimal schematic crossover icon; color reflects the vehicle's Core online flag. */
    private class VehicleStatusIconView(context: android.content.Context) : View(context) {
        var connected: Boolean = false
            set(value) {
                field = value
                invalidate()
            }

        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val scale = min(width / 30f, height / 20f)
            if (scale <= 0f) return
            canvas.save()
            canvas.translate((width - 30f * scale) / 2f, (height - 20f * scale) / 2f)
            canvas.scale(scale, scale)
            paint.color = if (connected) Color.rgb(39, 184, 121) else Color.rgb(224, 82, 82)
            paint.strokeWidth = 1.7f
            paint.strokeCap = Paint.Cap.ROUND
            paint.strokeJoin = Paint.Join.ROUND
            paint.style = Paint.Style.STROKE

            val body = Path().apply {
                moveTo(2.5f, 14f)
                lineTo(4.5f, 9.5f)
                lineTo(8f, 8.5f)
                lineTo(11f, 4.2f)
                lineTo(20f, 4.2f)
                lineTo(23f, 8.5f)
                lineTo(26f, 9.5f)
                lineTo(27.5f, 14f)
                lineTo(26.5f, 16f)
                lineTo(3.5f, 16f)
                close()
            }
            canvas.drawPath(body, paint)

            val windows = Path().apply {
                moveTo(9f, 8.2f)
                lineTo(11.7f, 5.2f)
                lineTo(19.3f, 5.2f)
                lineTo(22f, 8.2f)
            }
            canvas.drawPath(windows, paint)
            canvas.drawLine(15.5f, 5.2f, 15.5f, 8.2f, paint)
            canvas.drawLine(5f, 11.2f, 25f, 11.2f, paint)

            paint.style = Paint.Style.FILL
            canvas.drawCircle(8f, 16f, 2.1f, paint)
            canvas.drawCircle(22f, 16f, 2.1f, paint)
            canvas.restore()
        }
    }

    private fun buildNotification(): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
                .setContentTitle("Evolute Overlay")
                .setContentText("Виджет накопительного расхода активен")
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .setContentIntent(open)
                .setOngoing(true)
                .build()
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
                .setContentTitle("Evolute Overlay")
                .setContentText("Виджет накопительного расхода активен")
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .setContentIntent(open)
                .setOngoing(true)
                .build()
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Overlay service", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    override fun onDestroy() {
        stopPolling()
        bluetoothClient.close()
        widget?.let { runCatching { windowManager.removeView(it) } }
        widget = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_SHOW = "ru.evolute.overlay.SHOW"
        const val ACTION_HIDE = "ru.evolute.overlay.HIDE"
        const val ACTION_CHECK = "ru.evolute.overlay.CHECK_CONNECTION"
        private const val CHANNEL_ID = "evolute_overlay"
        private const val NOTIFICATION_ID = 71
        private const val MAX_DATA_AGE_MS = 45_000L
    }
}
