package ru.evolute.overlay

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

object HeadUnitApi {
    fun normalizeBase(host: String): String {
        val trimmed = host.trim().removeSuffix("/")
        val withScheme = if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) trimmed else "http://$trimmed"
        return if (withScheme.substringAfter("://").contains(":")) withScheme else "$withScheme:8765"
    }

    fun pair(host: String, pin: String): String {
        val connection = (URL("${normalizeBase(host)}/v1/pair").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 4_000
            readTimeout = 4_000
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
        }
        try {
            val body = JSONObject().put("pin", pin).toString().toByteArray(Charsets.UTF_8)
            connection.outputStream.use { it.write(body) }
            val code = connection.responseCode
            val response = (if (code in 200..299) connection.inputStream else connection.errorStream)
                ?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) throw IllegalStateException("PIN не принят (HTTP $code)")
            return JSONObject(response).getString("token")
        } finally {
            connection.disconnect()
        }
    }

    fun fetch(host: String, token: String): JSONObject {
        val connection = (URL("${normalizeBase(host)}/v1/state").openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 3_000
            readTimeout = 3_000
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Cache-Control", "no-cache")
        }
        try {
            val code = connection.responseCode
            if (code != 200) throw IllegalStateException("Нет доступа к I-joy (HTTP $code)")
            val response = connection.inputStream.bufferedReader().use { it.readText() }
            return JSONObject(response)
        } finally {
            connection.disconnect()
        }
    }
}
