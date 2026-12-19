package ru.evolute.overlay

import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var diagnostics: TextView
    private lateinit var hostInput: EditText
    private lateinit var pinInput: EditText
    private val uiHandler = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(28, 28, 28, 28)
            setBackgroundColor(0xFF10131A.toInt())
        }
        val title = TextView(this).apply {
            text = "EVOLUTE OVERLAY"
            textSize = 22f
            setTextColor(0xFFFFFFFF.toInt())
            gravity = Gravity.CENTER
        }
        status = TextView(this).apply {
            text = "Подключите телефон I-joy по Bluetooth или Wi-Fi"
            textSize = 15f
            setTextColor(0xFFB8C0CC.toInt())
            gravity = Gravity.CENTER
            setPadding(0, 20, 0, 18)
        }
        diagnostics = TextView(this).apply {
            textSize = 13f
            setTextColor(0xFFB8C0CC.toInt())
            setPadding(14, 12, 14, 12)
            setBackgroundColor(0xFF181E28.toInt())
        }
        hostInput = EditText(this).apply {
            hint = "IP телефона (резервный Wi-Fi)"
            setSingleLine(true)
            setTextColor(0xFFFFFFFF.toInt())
            setHintTextColor(0xFF8996A8.toInt())
            setPadding(18, 10, 18, 10)
            setText(getSharedPreferences("bridge", MODE_PRIVATE).getString("host", ""))
        }
        pinInput = EditText(this).apply {
            hint = "Шестизначный PIN из I-joy"
            setSingleLine(true)
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD
            setTextColor(0xFFFFFFFF.toInt())
            setHintTextColor(0xFF8996A8.toInt())
            setPadding(18, 10, 18, 10)
        }
        val bluetoothPair = Button(this).apply {
            text = "Подключить I-joy по Bluetooth"
            setOnClickListener { chooseBluetoothPhone() }
        }
        val wifiPair = Button(this).apply {
            text = "Подключить по Wi-Fi (резерв)"
            setOnClickListener { pairPhone() }
        }
        val start = Button(this).apply {
            text = "Показать виджет"
            setOnClickListener { showOverlay() }
        }
        val check = Button(this).apply {
            text = "Проверить связь"
            setOnClickListener {
                val intent = Intent(this@MainActivity, OverlayService::class.java).setAction(OverlayService.ACTION_CHECK)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent) else startService(intent)
                status.text = "Проверяем Bluetooth и резервный Wi-Fi…"
                uiHandler.postDelayed({ refreshDiagnostics() }, 1500)
            }
        }
        val stop = Button(this).apply {
            text = "Скрыть виджет"
            setOnClickListener {
                startService(Intent(this@MainActivity, OverlayService::class.java).setAction(OverlayService.ACTION_HIDE))
                status.text = "Виджет скрыт"
            }
        }
        root.addView(title)
        root.addView(status)
        root.addView(diagnostics)
        root.addView(hostInput)
        root.addView(pinInput)
        root.addView(bluetoothPair)
        root.addView(wifiPair)
        root.addView(check)
        root.addView(start)
        root.addView(stop)
        setContentView(root)
        refreshDiagnostics()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(android.Manifest.permission.BLUETOOTH_CONNECT), REQUEST_BLUETOOTH)
        }
    }

    private fun chooseBluetoothPhone() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(android.Manifest.permission.BLUETOOTH_CONNECT), REQUEST_BLUETOOTH)
            status.text = "Разрешите доступ к Bluetooth и нажмите подключение ещё раз."
            return
        }
        val adapter = BluetoothAdapter.getDefaultAdapter()
        if (adapter == null) {
            status.text = "На головном устройстве нет Bluetooth."
            return
        }
        val devices = runCatching { adapter.bondedDevices.toList() }.getOrDefault(emptyList())
        if (devices.isEmpty()) {
            status.text = "Сначала сопрягите телефон с ГУ в настройках Bluetooth."
            return
        }
        val labels = devices.map { "${it.name ?: "Устройство"}  •  ${it.address}" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Выберите телефон I-joy")
            .setItems(labels) { _, index -> pairBluetooth(devices[index].address) }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun pairBluetooth(mac: String) {
        val pin = pinInput.text.toString().trim()
        if (pin.length != 6) {
            status.text = "Введите шестизначный PIN, показанный в I-joy."
            return
        }
        status.text = "Сопрягаемся с телефоном по Bluetooth…"
        Thread {
            try {
                val client = HeadUnitBluetoothClient(applicationContext)
                val token = try { client.pair(mac, pin) } finally { client.close() }
                getSharedPreferences("bridge", MODE_PRIVATE).edit()
                    .putString("bt_mac", mac)
                    .putString("token", token)
                    .putString("diag_status", "Bluetooth сопряжён")
                    .apply()
                runOnUiThread {
                    launchWidgetAfterPair()
                    refreshDiagnostics()
                }
            } catch (error: Exception) {
                runOnUiThread { status.text = "Ошибка Bluetooth: ${error.message ?: "нет ответа"}" }
            }
        }.start()
    }

    private fun pairPhone() {
        val host = hostInput.text.toString().trim()
        val pin = pinInput.text.toString().trim()
        if (host.isBlank() || pin.length != 6) {
            status.text = "Введите IP телефона и шестизначный PIN из I-joy."
            return
        }
        status.text = "Подключаемся к телефону по Wi-Fi…"
        Thread {
            try {
                val token = HeadUnitApi.pair(host, pin)
                getSharedPreferences("bridge", MODE_PRIVATE).edit()
                    .putString("host", host)
                    .putString("token", token)
                    .apply()
                runOnUiThread {
                    launchWidgetAfterPair()
                    refreshDiagnostics()
                }
            } catch (error: Exception) {
                runOnUiThread { status.text = "Ошибка Wi-Fi: ${error.message ?: "нет ответа"}" }
            }
        }.start()
    }

    private fun launchWidgetAfterPair() {
        if (!Settings.canDrawOverlays(this)) {
            status.text = "Связь сохранена. Разрешите Overlay показываться поверх других окон — затем виджет запустится автоматически."
            val settingsIntent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            startActivity(settingsIntent)
            return
        }
        val intent = Intent(this, OverlayService::class.java).setAction(OverlayService.ACTION_SHOW)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent) else startService(intent)
        status.text = "I-joy подключён. Плавающий виджет запущен; переподключение будет автоматическим."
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
        status.text = "Виджет запущен. Канал связи выбирается автоматически."
    }

    private fun refreshDiagnostics() {
        val prefs = getSharedPreferences("bridge", MODE_PRIVATE)
        val token = !prefs.getString("token", null).isNullOrBlank()
        val mac = prefs.getString("bt_mac", null)
        val host = prefs.getString("host", null)
        val last = prefs.getLong("diag_success_ms", 0L)
        val age = if (last > 0L) "${((System.currentTimeMillis() - last) / 1000L).coerceAtLeast(0)} с назад" else "ещё не было"
        diagnostics.text = buildString {
            append("Сопряжение: ${if (token) "есть" else "нет"}\n")
            append("Bluetooth: ${mac ?: "не настроен"}\n")
            append("Wi-Fi IP: ${host ?: "не настроен"}\n")
            append("Состояние: ${prefs.getString("diag_status", "ожидание")}\n")
            append("Канал: ${prefs.getString("diag_transport", "—")}\n")
            append("Последний ответ канала: $age\n")
            val dataAge = prefs.getLong("diag_data_age_ms", -1L)
            val dataAgeLabel = if (dataAge >= 0L) "${dataAge / 1000L} с" else "не определён"
            append("Возраст телеметрии Core: $dataAgeLabel\n")
            append("Время ответа: ${prefs.getLong("diag_latency_ms", 0L)} мс\n")
            val error = prefs.getString("diag_error", "").orEmpty()
            if (error.isNotBlank()) append("Ошибка: $error")
        }
    }

    override fun onResume() {
        super.onResume()
        refreshDiagnostics()

        // Also restore the overlay when the user returns from Android's
        // "display over other apps" permission screen or opens the app later.
        val bridge = getSharedPreferences("bridge", MODE_PRIVATE)
        val token = bridge.getString("token", null)
        val mac = bridge.getString("bt_mac", null)
        val host = bridge.getString("host", null)
        if (!token.isNullOrBlank() && (!mac.isNullOrBlank() || !host.isNullOrBlank()) &&
            Settings.canDrawOverlays(this)
        ) {
            val start = Intent(this, OverlayService::class.java).setAction(OverlayService.ACTION_SHOW)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(start)
            else startService(start)
        }
    }

    companion object {
        private const val REQUEST_BLUETOOTH = 4108
    }
}
