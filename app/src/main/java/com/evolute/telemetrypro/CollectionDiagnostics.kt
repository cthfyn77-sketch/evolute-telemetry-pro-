package com.evolute.telemetrypro

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Safe on-device diagnostics. Tokens, IMEI and raw API payloads are never stored. */
object CollectionDiagnostics {
    private const val PREFS = "collection_diagnostics"

    data class Snapshot(
        val lastMessage: String?,
        val lastEventAtMs: Long?,
        val lastSuccessAtMs: Long?,
        val lastOutcome: String?,
        val lastFailureCode: String?,
        val successCount: Long,
        val failureCount: Long
    )

    fun record(
        context: Context,
        message: String,
        success: Boolean? = null,
        diagnosticCode: String? = null
    ) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val safe = message.replace(Regex("[\\r\\n\\t]+"), " ").take(220)
        val editor = prefs.edit()
            .putString("last_message", safe)
            .putLong("last_time", now)
        if (success == true) {
            editor.putLong("success_count", prefs.getLong("success_count", 0L) + 1L)
            editor.putLong("last_success_time", now)
            editor.putString("last_outcome", "SUCCESS")
        }
        if (success == false) {
            editor.putLong("failure_count", prefs.getLong("failure_count", 0L) + 1L)
            editor.putString("last_outcome", "FAILURE")
            diagnosticCode?.takeIf { it.matches(Regex("[A-Z0-9_]{1,80}")) }?.let {
                editor.putString("last_failure_code", it)
            }
        }
        editor.apply()
    }

    fun snapshot(context: Context): Snapshot {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return Snapshot(
            lastMessage = prefs.getString("last_message", null),
            lastEventAtMs = prefs.getLong("last_time", 0L).takeIf { it > 0L },
            lastSuccessAtMs = prefs.getLong("last_success_time", 0L).takeIf { it > 0L },
            lastOutcome = prefs.getString("last_outcome", null),
            lastFailureCode = prefs.getString("last_failure_code", null),
            successCount = prefs.getLong("success_count", 0L),
            failureCount = prefs.getLong("failure_count", 0L)
        )
    }

    fun summary(context: Context): String {
        val state = snapshot(context)
        val stamp = state.lastEventAtMs?.let {
            SimpleDateFormat("dd.MM HH:mm:ss", Locale.getDefault()).format(Date(it))
        } ?: "ещё не запускался"
        val message = state.lastMessage ?: "Нет записей диагностики"
        return "Сбор: $message • $stamp\nУспешных снимков: ${state.successCount} • ошибок: ${state.failureCount}"
    }
}
