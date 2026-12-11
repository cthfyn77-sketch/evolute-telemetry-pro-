package com.ijoy.app

import android.app.Activity
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.evolute.telemetrypro.data.ApiClient
import com.evolute.telemetrypro.data.EvaAssistApiException
import com.evolute.telemetrypro.data.KeystoreTokenStore
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private val executor = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val diagnosticLines = ArrayDeque<String>()
    private lateinit var tokenStore: KeystoreTokenStore
    private lateinit var api: ApiClient

    private lateinit var phone: EditText
    private lateinit var code: EditText
    private lateinit var status: TextView
    private lateinit var diagnostics: TextView
    private lateinit var telemetry: TextView
    private lateinit var requestCode: Button
    private lateinit var signIn: Button
    private lateinit var refresh: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        tokenStore = KeystoreTokenStore(applicationContext)
        api = ApiClient(tokenStore)
        buildScreen()
        recordDiagnostic("Приложение", "Готово", "Проверка сети: ${networkState()}")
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
            setPadding(0, 20, 0, 16)
        }
        val diagnosticsTitle = TextView(this).apply {
            text = "Диагностика связи"
            textSize = 18f
            setPadding(0, 8, 0, 6)
        }
        diagnostics = TextView(this).apply {
            text = "Ожидание проверки Eva Assist…"
            textSize = 13f
            setPadding(12, 12, 12, 12)
            setBackgroundColor(0xFFEFEFEF.toInt())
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
            text = "Проверить связь и обновить данные"
            visibility = View.GONE
            setOnClickListener { fetchTelemetry() }
        }
        telemetry = TextView(this).apply {
            textSize = 18f
            setPadding(0, 24, 0, 0)
        }
        root.addView(title, matchWrap())
        root.addView(status, matchWrap())
        root.addView(diagnosticsTitle, matchWrap())
        root.addView(diagnostics, matchWrap())
        root.addView(phone, matchWrap())
        root.addView(code, matchWrap())
        root.addView(requestCode, matchWrap())
        root.addView(signIn, matchWrap())
        root.addView(refresh, matchWrap())
        root.addView(telemetry, matchWrap())
        setContentView(ScrollView(this).apply { addView(root) })
    }

    private fun requestOtp() {
        val value = phone.text.toString().trim()
        if (value.isBlank()) {
            status.text = "Введите номер телефона"
            recordDiagnostic("Запрос SMS", "Не выполнен", "Не указан номер телефона")
            return
        }
        setBusy(true, "Запрашиваем SMS-код…")
        recordDiagnostic("Сеть устройства", networkState(), "Перед запросом SMS")
        recordDiagnostic("Eva Assist / SMS", "Выполняется", "Проверка сервера и запрос SMS-кода")
        executor.execute {
            val result = runCatching { api.requestOtp(value, "RU") }
            main.post {
                setBusy(false, result.fold(
                    onSuccess = {
                        code.visibility = View.VISIBLE
                        signIn.visibility = View.VISIBLE
                        recordDiagnostic("Eva Assist / SMS", "Успешно", "Запрос принят сервером")
                        "Код запрошен. Проверьте SMS."
                    },
                    onFailure = {
                        recordDiagnostic("Eva Assist / SMS", "Ошибка", describeError(it))
                        it.message ?: "Не удалось запросить код"
                    }
                ))
            }
        }
    }

    private fun signIn() {
        val phoneValue = phone.text.toString().trim()
        val codeValue = code.text.toString().trim()
        if (phoneValue.isBlank() || codeValue.isBlank()) {
            status.text = "Введите номер и SMS-код"
            recordDiagnostic("Авторизация", "Не выполнена", "Не заполнен номер или SMS-код")
            return
        }
        setBusy(true, "Выполняется вход…")
        recordDiagnostic("Eva Assist / Авторизация", "Выполняется", "Отправка SMS-кода")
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
                        recordDiagnostic("Eva Assist / Авторизация", "Успешно", "Сессия сохранена")
                        "Вход выполнен. Запрашиваем телеметрию."
                    },
                    onFailure = {
                        recordDiagnostic("Eva Assist / Авторизация", "Ошибка", describeError(it))
                        it.message ?: "Ошибка авторизации"
                    }
                ))
                if (result.isSuccess) fetchTelemetry()
            }
        }
    }

    private fun fetchTelemetry() {
        setBusy(true, "Проверяем связь и получаем данные автомобиля…")
        recordDiagnostic("Сеть устройства", networkState(), "Перед запросом телеметрии")
        recordDiagnostic("Eva Assist / Автомобиль и телеметрия", "Выполняется", "Проверка сессии, списка автомобилей и телеметрии")
        executor.execute {
            val result = runCatching { api.fetchTelemetry() }
            main.post {
                setBusy(false, result.fold(
                    onSuccess = {
                        telemetry.text = buildString {
                            append("SOC: ${it.soc.toInt()}%\n")
                            append("Пробег: ${"%.1f".format(Locale.US, it.odometer)} км\n")
                            append("Запас хода EvaAssist: ${it.stockRange?.let { range -> "%.0f".format(Locale.US, range) } ?: "—"} км\n")
                            append("Связь автомобиля: ${if (it.online) "на связи" else "нет связи"}")
                        }
                        recordDiagnostic("Eva Assist / Автомобиль и телеметрия", "Успешно", "Телеметрия получена; SOC ${it.soc.toInt()}%")
                        "Телеметрия получена"
                    },
                    onFailure = {
                        recordDiagnostic("Eva Assist / Автомобиль и телеметрия", "Ошибка", describeError(it))
                        it.message ?: "Не удалось получить телеметрию"
                    }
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
            recordDiagnostic("Локальная сессия", "Найдена", "Проверяем доступ к Eva Assist")
            fetchTelemetry()
        } else {
            status.text = "Войдите через EvaAssist"
            recordDiagnostic("Локальная сессия", "Не найдена", "Для проверки API выполните вход")
        }
    }

    private fun networkState(): String {
        val manager = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = manager.activeNetwork ?: return "Нет активной сети"
        val capabilities = manager.getNetworkCapabilities(network) ?: return "Сеть недоступна"
        return when {
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) -> "Интернет доступен"
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) -> "Сеть есть, интернет не подтверждён"
            else -> "Нет доступа к интернету"
        }
    }

    private fun describeError(error: Throwable): String {
        val httpCode = when (error) {
            is EvaAssistApiException -> error.statusCode
            else -> Regex("HTTP (\\d{3})").find(error.message.orEmpty())?.groupValues?.getOrNull(1)?.toIntOrNull()
        }
        val reason = when (error) {
            is com.evolute.telemetrypro.data.AuthenticationRequiredException -> "Сервер отклонил сессию; требуется повторный вход"
            is java.net.UnknownHostException -> "Не удалось найти сервер Eva Assist (DNS)"
            is java.net.SocketTimeoutException -> "Истекло время ожидания ответа сервера"
            is java.net.ConnectException -> "Не удалось установить соединение с сервером"
            else -> error.message?.replace(Regex("\\b\\d{8,}\\b"), "[скрыто]")?.take(180)
                ?.takeIf { it.isNotBlank() } ?: error.javaClass.simpleName
        }
        return if (httpCode != null) "HTTP $httpCode — $reason" else reason
    }

    private fun recordDiagnostic(stage: String, result: String, detail: String) {
        val time = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        diagnosticLines.addFirst("$time  $stage: $result\n$detail")
        while (diagnosticLines.size > 8) diagnosticLines.removeLast()
        diagnostics.text = diagnosticLines.joinToString("\n\n")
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
