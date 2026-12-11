package com.ijoy.app

import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import com.evolute.telemetrypro.data.ApiClient
import com.evolute.telemetrypro.data.KeystoreTokenStore
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private val executor = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private lateinit var tokenStore: KeystoreTokenStore
    private lateinit var api: ApiClient

    private lateinit var phone: EditText
    private lateinit var code: EditText
    private lateinit var status: TextView
    private lateinit var telemetry: TextView
    private lateinit var requestCode: Button
    private lateinit var signIn: Button
    private lateinit var refresh: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        tokenStore = KeystoreTokenStore(applicationContext)
        api = ApiClient(tokenStore)
        buildScreen()
        showSessionState()
    }

    private fun buildScreen() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(28, 36, 28, 28)
        }
        val title = TextView(this).apply {
            text = "I-joy"
            textSize = 30f
            gravity = Gravity.CENTER
        }
        status = TextView(this).apply {
            text = "Подключение к EvaAssist"
            textSize = 16f
            setPadding(0, 20, 0, 20)
        }
        phone = EditText(this).apply {
            hint = "Номер телефона с кодом страны"
            inputType = 3
            setSingleLine(true)
        }
        code = EditText(this).apply {
            hint = "Код из SMS"
            inputType = 2
            setSingleLine(true)
            visibility = View.GONE
        }
        requestCode = Button(this).apply {
            text = "Получить SMS-код"
            setOnClickListener { requestOtp() }
        }
        signIn = Button(this).apply {
            text = "Войти"
            visibility = View.GONE
            setOnClickListener { signIn() }
        }
        refresh = Button(this).apply {
            text = "Обновить данные автомобиля"
            visibility = View.GONE
            setOnClickListener { fetchTelemetry() }
        }
        telemetry = TextView(this).apply {
            textSize = 18f
            setPadding(0, 24, 0, 0)
        }
        root.addView(title, matchWrap())
        root.addView(status, matchWrap())
        root.addView(phone, matchWrap())
        root.addView(code, matchWrap())
        root.addView(requestCode, matchWrap())
        root.addView(signIn, matchWrap())
        root.addView(refresh, matchWrap())
        root.addView(telemetry, matchWrap())
        setContentView(root)
    }

    private fun requestOtp() {
        val value = phone.text.toString().trim()
        if (value.isBlank()) {
            status.text = "Введите номер телефона"
            return
        }
        setBusy(true, "Запрашиваем SMS-код…")
        executor.execute {
            val result = runCatching { api.requestOtp(value, "RU") }
            main.post {
                setBusy(false, result.fold(
                    onSuccess = { code.visibility = View.VISIBLE; signIn.visibility = View.VISIBLE; "Код запрошен. Проверьте SMS." },
                    onFailure = { it.message ?: "Не удалось запросить код" }
                ))
            }
        }
    }

    private fun signIn() {
        val phoneValue = phone.text.toString().trim()
        val codeValue = code.text.toString().trim()
        if (phoneValue.isBlank() || codeValue.isBlank()) {
            status.text = "Введите номер и SMS-код"
            return
        }
        setBusy(true, "Выполняется вход…")
        executor.execute {
            val result = runCatching { api.signIn(phoneValue, codeValue) }
            main.post {
                setBusy(false, result.fold(
                    onSuccess = {
                        phone.visibility = View.GONE
                        code.visibility = View.GONE
                        requestCode.visibility = View.GONE
                        signIn.visibility = View.GONE
                        refresh.visibility = View.VISIBLE
                        "Вход выполнен. Запрашиваем телеметрию."
                    },
                    onFailure = { it.message ?: "Ошибка авторизации" }
                ))
                if (result.isSuccess) fetchTelemetry()
            }
        }
    }

    private fun fetchTelemetry() {
        setBusy(true, "Получаем данные автомобиля…")
        executor.execute {
            val result = runCatching { api.fetchTelemetry() }
            main.post {
                setBusy(false, result.fold(
                    onSuccess = {
                        telemetry.text = buildString {
                            append("SOC: ${it.soc.toInt()}%\n")
                            append("Пробег: ${"%.1f".format(it.odometer)} км\n")
                            append("Запас хода EvaAssist: ${it.stockRange?.let { range -> "%.0f".format(range) } ?: "—"} км\n")
                            append("Связь: ${if (it.online) "на связи" else "нет связи"}")
                        }
                        "Телеметрия получена"
                    },
                    onFailure = { it.message ?: "Не удалось получить телеметрию" }
                ))
            }
        }
    }

    private fun showSessionState() {
        val hasSession = runCatching { tokenStore.get() != null }.getOrDefault(false)
        if (hasSession) {
            phone.visibility = View.GONE
            requestCode.visibility = View.GONE
            refresh.visibility = View.VISIBLE
            status.text = "Сессия EvaAssist сохранена"
            fetchTelemetry()
        } else {
            status.text = "Войдите через EvaAssist"
        }
    }

    private fun setBusy(busy: Boolean, message: String) {
        status.text = message
        requestCode.isEnabled = !busy
        signIn.isEnabled = !busy
        refresh.isEnabled = !busy
    }

    private fun matchWrap() = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT
    )

    override fun onDestroy() {
        executor.shutdown()
        super.onDestroy()
    }
}
