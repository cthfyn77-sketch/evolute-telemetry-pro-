package ru.evolute.overlay

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var hostInput: EditText
    private lateinit var pinInput: EditText

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(28, 28, 28, 28)
            setBackgroundColor(0xFF10131A.toInt())
        }
        val title = TextView(this).apply {
            text = "EVOLUTE OVERLAY TEST"
            textSize = 22f
            setTextColor(0xFFFFFFFF.toInt())
            gravity = Gravity.CENTER
        }
        status = TextView(this).apply {
            text = "Введите IP и PIN из I-joy для подключения"
            textSize = 15f
            setTextColor(0xFFB8C0CC.toInt())
            gravity = Gravity.CENTER
            setPadding(0, 20, 0, 24)
        }
        val start = Button(this).apply {
            text = "Показать тестовый виджет"
            setOnClickListener { showOverlay() }
        }
        val stop = Button(this).apply {
            text = "Скрыть виджет"
            setOnClickListener {
                startService(Intent(this@MainActivity, OverlayService::class.java).setAction(OverlayService.ACTION_HIDE))
                status.text = "Виджет скрыт"
            }
        }
        hostInput = EditText(this).apply {
            hint = "IP телефона, например 192.168.1.10"
            setSingleLine(true)
            setTextColor(0xFFFFFFFF.toInt())
            setHintTextColor(0xFF8996A8.toInt())
            setPadding(18, 10, 18, 10)
            setText(getSharedPreferences("bridge", MODE_PRIVATE).getString("host", ""))
        }
        pinInput = EditText(this).apply {
            hint = "PIN из I-joy"
            setSingleLine(true)
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD
            setTextColor(0xFFFFFFFF.toInt())
            setHintTextColor(0xFF8996A8.toInt())
            setPadding(18, 10, 18, 10)
        }
        val pair = Button(this).apply {
            text = "Подключить телефон I-joy"
            setOnClickListener { pairPhone() }
        }
        root.addView(title)
        root.addView(status)
        root.addView(hostInput)
        root.addView(pinInput)
        root.addView(pair)
        root.addView(start)
        root.addView(stop)
        setContentView(root)
    }

    private fun pairPhone() {
        val host = hostInput.text.toString().trim()
        val pin = pinInput.text.toString().trim()
        if (host.isBlank() || pin.length != 6) {
            status.text = "Введите IP телефона и шестизначный PIN из I-joy."
            return
        }
        status.text = "Подключаемся к телефону…"
        Thread {
            try {
                val token = HeadUnitApi.pair(host, pin)
                getSharedPreferences("bridge", MODE_PRIVATE).edit()
                    .putString("host", host)
                    .putString("token", token)
                    .apply()
                runOnUiThread { status.text = "Телефон подключён. Можно запускать виджет." }
            } catch (error: Exception) {
                runOnUiThread { status.text = "Ошибка связи: ${error.message ?: "нет ответа"}" }
            }
        }.start()
    }

    private fun showOverlay() {
        if (!Settings.canDrawOverlays(this)) {
            status.text = "Разрешите отображение поверх других окон"
            val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            startActivity(intent)
            return
        }
        val intent = Intent(this, OverlayService::class.java).setAction(OverlayService.ACTION_SHOW)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent) else startService(intent)
        status.text = "Виджет запущен. Перейдите в Android Auto для проверки."
    }

    override fun onResume() {
        super.onResume()
        if (Settings.canDrawOverlays(this)) {
            val paired = !getSharedPreferences("bridge", MODE_PRIVATE).getString("token", null).isNullOrBlank()
            status.text = if (paired) "Телефон I-joy подключён. Нажмите «Показать»."
            else "Разрешение наложения выдано. Введите IP и PIN из I-joy."
        }
    }
}
