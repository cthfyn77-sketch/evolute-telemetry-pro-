package com.evolute.telemetrypro.data

import com.evolute.telemetrypro.PhoneNumberNormalizer
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Refresh credentials are rejected; interactive sign-in is required. */
class AuthenticationRequiredException(message: String) : IOException(message)

class EvaAssistApiException(val statusCode: Int, message: String) : IOException(message)

/**
 * Native Android HTTP client for the Eva Assist API.
 *
 * This deliberately uses HttpURLConnection (Android's platform TLS trust store),
 * matching the proven 0.4.1 transport. The Python/httpx transport is not used by
 * the Android app's authentication or telemetry path.
 */
class ApiClient(private val tokens: TokenStore) {
    data class Tokens(
        val access: String,
        val refresh: String,
        val userId: String?,
        val userToken: String?,
        val widgetId: String?
    )

    data class Telemetry(
        val soc: Double,
        val odometer: Double,
        val stockRange: Double?,
        val online: Boolean,
        val ready: Boolean?,
        val updatedAt: String?,
        val payloadJson: String
    )

    private data class Response(val code: Int, val body: String)
    private val base = "https://app.evassist.ru"
    @Volatile private var cachedImei: String? = null

    private fun execute(path: String, method: String, body: JSONObject?, access: String?): Response {
        val connection = (URL(base + path).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 20_000
            readTimeout = 30_000
            instanceFollowRedirects = false
            useCaches = false
            setRequestProperty("accept", "application/json")
            setRequestProperty("cache-control", "no-cache")
            setRequestProperty("x-device", "android")
            setRequestProperty("x-app", "mobile")
            setRequestProperty("x-app-version", "5.1.22 (740)")
            setRequestProperty("content-type", "application/json")
            if (access != null) setRequestProperty("access-token", access)
            if (body != null) doOutput = true
        }
        try {
            if (body != null) {
                connection.outputStream.use {
                    it.write(body.toString().toByteArray(Charsets.UTF_8))
                }
            }
            val code = connection.responseCode
            val stream = if (code >= 400) connection.errorStream else connection.inputStream
            val responseBody = stream?.use { String(it.readBytes(), Charsets.UTF_8) }.orEmpty()
            return Response(code, responseBody)
        } finally {
            connection.disconnect()
        }
    }

    private fun request(
        path: String,
        method: String = "GET",
        body: JSONObject? = null,
        auth: Boolean = true,
        retry: Boolean = true
    ): JSONObject {
        val current = if (auth) tokens.get() ?: throw IOException("Требуется авторизация") else null
        val response = execute(path, method, body, current?.access)
        if (response.code == 401 && auth && retry) {
            // 0.4.1 behavior: refresh only on unauthorized, never on a generic 403.
            refresh(current!!)
            return request(path, method, body, auth, false)
        }
        if (response.code == 401 && auth && !retry) {
            tokens.clear()
            throw AuthenticationRequiredException(
                "Eva Assist отклонил запрос и после обновления сессии; требуется повторный вход"
            )
        }
        if (response.code !in 200..299) {
            val detail = try {
                val json = JSONObject(response.body)
                listOf("message", "error_description", "detail", "code")
                    .mapNotNull { key ->
                        json.optString(key).takeIf { it.isNotBlank() && it != "null" }
                    }
                    .joinToString("; ").take(180)
            } catch (_: Exception) {
                ""
            }
            val safePath = diagnosticPath(path)
            throw EvaAssistApiException(
                response.code,
                "Eva Assist HTTP ${response.code}: $safePath" +
                    if (detail.isBlank()) "" else " — $detail"
            )
        }
        return if (response.body.isBlank()) JSONObject() else JSONObject(response.body)
    }

    /** Redact dynamic vehicle identifiers while retaining the exact API stage in diagnostics. */
    private fun diagnosticPath(path: String): String = when {
        path == "/id-service/info" -> path
        path.startsWith("/id-service/auth/") -> path
        path == "/car-service/car/v2/search" -> path
        path.startsWith("/car-service/car/v2/") -> "/car-service/car/v2/{vehicle}"
        path.startsWith("/client-bff-service/telemetry/") -> "/client-bff-service/telemetry/{vehicle}"
        else -> path.substringBeforeLast('/').ifBlank { "/" }
    }

    /** Normalize Russian mobile numbers exactly as the working 0.4.1 login flow expects. */
    private fun normalizePhone(value: String): String {
        val normalized = PhoneNumberNormalizer.normalizeRussianPhone(value)
        require(normalized.matches(Regex("[0-9]{8,15}"))) {
            "Проверьте номер телефона: только цифры с кодом страны"
        }
        return normalized
    }

    /** Same SMS flow and endpoints as the working 0.4.1 implementation. */
    fun requestOtp(phone: String, country: String = "RU") {
        val normalizedPhone = normalizePhone(phone)
        require(country.matches(Regex("[A-Za-z]{2}"))) {
            "Код страны должен состоять из двух букв"
        }
        if (request("/id-service/info", auth = false).optBoolean("capcha", false)) {
            throw IOException("Eva Assist требует CAPTCHA; автоматический обход не выполняется")
        }
        request(
            "/id-service/auth/sign-up",
            "POST",
            JSONObject()
                .put("phone", normalizedPhone)
                .put("phoneCountry", country.lowercase())
                .put("capchaToken", ""),
            auth = false
        )
    }

    fun signIn(phone: String, code: String) {
        val normalizedPhone = normalizePhone(phone)
        require(code.matches(Regex("[0-9]{4,8}"))) { "Проверьте SMS-код" }
        val json = request(
            "/id-service/auth/sign-in",
            "POST",
            JSONObject().put("phone", normalizedPhone).put("code", code),
            auth = false
        )
        val access = json.optString("accessToken")
        val refresh = json.optString("refreshToken")
        if (access.isBlank() || refresh.isBlank()) {
            throw IOException("Ответ Eva Assist не содержит пару токенов")
        }
        tokens.save(
            Tokens(
                access,
                refresh,
                json.optString("userId").takeIf { it.isNotBlank() },
                json.optString("userToken").takeIf { it.isNotBlank() },
                json.optString("widgetId").takeIf { it.isNotBlank() }
            )
        )
    }

    private fun refresh(rejected: Tokens) {
        synchronized(REFRESH_LOCK) {
            val current = tokens.get() ?: throw AuthenticationRequiredException("Требуется повторная авторизация")
            if (current.access != rejected.access || current.refresh != rejected.refresh) return
            val response = execute(
                "/id-service/auth/refresh-token",
                "POST",
                JSONObject().put("refreshToken", current.refresh),
                null
            )
            if (response.code in TERMINAL_REFRESH_CODES) {
                tokens.clear()
                throw AuthenticationRequiredException("Сессия Eva Assist истекла или отозвана; войдите заново")
            }
            if (response.code !in 200..299) {
                throw IOException("Не удалось обновить сессию Eva Assist: HTTP ${response.code}")
            }
            val json = try {
                JSONObject(response.body)
            } catch (error: Exception) {
                throw IOException("Некорректный ответ обновления сессии Eva Assist", error)
            }
            val access = json.optString("accessToken").ifBlank { json.optString("access_token") }
            val refresh = json.optString("refreshToken").ifBlank { json.optString("refresh_token") }
            if (access.isBlank() || refresh.isBlank()) {
                throw IOException("Eva Assist не вернул новую пару токенов; повторите вход")
            }
            tokens.save(
                Tokens(
                    access,
                    refresh,
                    json.optString("userId").takeIf { it.isNotBlank() } ?: current.userId,
                    json.optString("userToken").takeIf { it.isNotBlank() } ?: current.userToken,
                    json.optString("widgetId").takeIf { it.isNotBlank() } ?: current.widgetId
                )
            )
        }
    }

    private fun resolveImei(): String {
        cachedImei?.let { return it }
        synchronized(this) {
            cachedImei?.let { return it }
            val list = request(
                "/car-service/car/v2/search",
                "POST",
                JSONObject().put("limit", 20).put("offset", 0).put("filters", JSONArray())
            )
            val rows = list.optJSONArray("rows")
                ?: throw IOException("Eva Assist не вернул список автомобилей")
            if (rows.length() == 0) throw IOException("В аккаунте Eva Assist не найден автомобиль")
            val carId = rows.getJSONObject(0).optString("_id")
            if (carId.isBlank()) throw IOException("Eva Assist не вернул идентификатор автомобиля")
            val car = request("/car-service/car/v2/$carId")
            val imei = car.optString("imei")
            if (imei.isBlank()) throw IOException("В карточке автомобиля Eva Assist отсутствует телеметрический идентификатор")
            cachedImei = imei
            return imei
        }
    }

    fun fetchTelemetry(): Telemetry {
        val json = request("/client-bff-service/telemetry/${resolveImei()}")
        val sensors = json.optJSONObject("sensors")
            ?: throw IOException("В ответе Eva Assist отсутствует sensors")

        fun number(key: String): Double? {
            val value = sensors.opt(key) ?: return null
            if (value == JSONObject.NULL || value is Boolean) return null
            return value.toString().toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 }
        }

        val soc = number("batteryPercentage")?.takeIf { it <= 100.0 }
            ?: throw IOException("Eva Assist не вернул корректный SOC")
        val odometer = number("odometer")
            ?: throw IOException("Eva Assist не вернул одометр")
        val stockRange = (number("remainsBatteryMileage") ?: number("remainsMileage"))
        val readyValue = json.opt("isCarStateReady")
        val ready = if (readyValue is Boolean) readyValue else null
        val updatedAt = json.optString("carStateUpdatedAt").takeIf { it.isNotBlank() && it != "null" }

        // Keep useful sensor values for Core analytics, but never persist identifiers,
        // credentials, GPS coordinates, or route/location data.
        val safePayload = sanitize(json) as? JSONObject
            ?: JSONObject().put("sensors", sanitize(sensors))
        return Telemetry(
            soc = soc,
            odometer = odometer,
            stockRange = stockRange,
            online = json.optBoolean("isOnline", false),
            ready = ready,
            updatedAt = updatedAt,
            payloadJson = safePayload.toString()
        )
    }

    private fun sanitize(value: Any?): Any? = when (value) {
        is JSONObject -> {
            val clean = JSONObject()
            val keys = value.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                if (!SENSITIVE_FIELD.containsMatchIn(key)) {
                    clean.put(key, sanitize(value.opt(key)))
                }
            }
            clean
        }
        is JSONArray -> JSONArray().also { clean ->
            for (index in 0 until value.length()) clean.put(sanitize(value.opt(index)))
        }
        else -> value
    }

    companion object {
        private val REFRESH_LOCK = Any()
        // Only an explicit unauthorized response revokes refresh credentials.\n        // 400/403 may represent API policy or request-shape failures and must not\n        // erase a session that was successfully stored after SMS sign-in.\n        internal val TERMINAL_REFRESH_CODES = setOf(401)
        private val SENSITIVE_FIELD = Regex(
            "(?i)(access.?token|refresh.?token|authorization|password|secret|imei|vin|phone|" +
                "user.?id|car.?id|vehicle.?id|(^|_)id$|latitude|longitude|gps|coordinate|" +
                "route|location|position)"
        )
    }
}

interface TokenStore {
    fun get(): ApiClient.Tokens?
    fun save(tokens: ApiClient.Tokens)
    fun clear()
}
