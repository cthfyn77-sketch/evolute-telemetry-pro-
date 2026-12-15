package ru.evolute.overlay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.roundToInt

class OverlayService : Service() {
    private lateinit var windowManager: WindowManager
    private var widget: View? = null
    private lateinit var params: WindowManager.LayoutParams

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_HIDE -> hideWidget()
            else -> {
                startForeground(NOTIFICATION_ID, buildNotification())
                showWidget()
            }
        }
        return START_STICKY
    }

    private fun showWidget() {
        if (widget != null || !android.provider.Settings.canDrawOverlays(this)) return

        val density = resources.displayMetrics.density
        val prefs = getSharedPreferences("overlay", MODE_PRIVATE)
        params = WindowManager.LayoutParams(
            (214 * density).roundToInt(),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = prefs.getInt("x", (24 * density).roundToInt())
            y = prefs.getInt("y", (100 * density).roundToInt())
        }

        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((14 * density).roundToInt(), (10 * density).roundToInt(), (10 * density).roundToInt(), (10 * density).roundToInt())
            background = GradientDrawable().apply {
                setColor(0xE619202B.toInt())
                cornerRadius = 16 * density
                setStroke((1 * density).roundToInt(), 0xFF65758B.toInt())
            }
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val label = TextView(this).apply {
            text = "EVOLUTE  •  TEST"
            textSize = 12f
            setTextColor(0xFFB8C7DA.toInt())
            typeface = Typeface.DEFAULT_BOLD
        }
        val close = TextView(this).apply {
            text = "×"
            textSize = 22f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding((8 * density).roundToInt(), 0, (4 * density).roundToInt(), 0)
            setOnClickListener { hideWidget() }
        }
        header.addView(label, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(close)
        val test = TextView(this).apply {
            text = "OVERLAY ACTIVE"
            textSize = 17f
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, (7 * density).roundToInt(), 0, 0)
        }
        val hint = TextView(this).apply {
            text = "Перетащите за верхнюю строку"
            textSize = 10f
            setTextColor(0xFF9BA9BA.toInt())
            setPadding(0, (3 * density).roundToInt(), 0, 0)
        }
        panel.addView(header)
        panel.addView(test)
        panel.addView(hint)

        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        header.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    startX = params.x
                    startY = params.y
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = startX + (event.rawX - downX).roundToInt()
                    params.y = startY + (event.rawY - downY).roundToInt()
                    runCatching { windowManager.updateViewLayout(panel, params) }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    getSharedPreferences("overlay", MODE_PRIVATE).edit()
                        .putInt("x", params.x).putInt("y", params.y).apply()
                    true
                }
                else -> false
            }
        }

        widget = panel
        runCatching { windowManager.addView(panel, params) }.onFailure { widget = null }
    }

    private fun hideWidget() {
        widget?.let { runCatching { windowManager.removeView(it) } }
        widget = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun buildNotification(): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
                .setContentTitle("Evolute Overlay")
                .setContentText("Тестовый виджет активен")
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .setContentIntent(open)
                .setOngoing(true)
                .build()
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
                .setContentTitle("Evolute Overlay")
                .setContentText("Тестовый виджет активен")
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
        widget?.let { runCatching { windowManager.removeView(it) } }
        widget = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_SHOW = "ru.evolute.overlay.SHOW"
        const val ACTION_HIDE = "ru.evolute.overlay.HIDE"
        private const val CHANNEL_ID = "evolute_overlay"
        private const val NOTIFICATION_ID = 71
    }
}
