package com.evolute.telemetrypro

import com.evolute.core.collection.CollectionSourceException
import com.evolute.core.collection.PollingFailureCategory
import com.evolute.core.collection.TelemetrySource
import com.evolute.core.contracts.RawObservation
import com.evolute.telemetrypro.data.ApiClient
import com.evolute.telemetrypro.data.AuthenticationRequiredException
import com.evolute.telemetrypro.data.EvaAssistApiException
import com.evolute.telemetrypro.data.KeystoreTokenStore
import java.io.IOException
import java.security.MessageDigest
import java.time.Instant
import java.time.OffsetDateTime

/**
 * The sole vehicle data source. Requests are made natively over Android TLS;
 * Core remains responsible for normalization, quality, persistence and analytics.
 */
class EvaAssistTelemetrySource(
    private val tokenStore: KeystoreTokenStore
) : TelemetrySource {
    private val apiClient = ApiClient(tokenStore)

    override fun read(): RawObservation {
        if (tokenStore.get() == null) {
            throw CollectionSourceException(PollingFailureCategory.AUTHENTICATION, "AUTH_REQUIRED")
        }

        val telemetry = try {
            apiClient.fetchTelemetry()
        } catch (error: AuthenticationRequiredException) {
            throw CollectionSourceException(
                PollingFailureCategory.AUTHENTICATION,
                error.message ?: "EVAASSIST_AUTHENTICATION_REQUIRED"
            )
        } catch (error: EvaAssistApiException) {
            val category = when {
                error.statusCode == 401 || error.statusCode == 403 -> PollingFailureCategory.AUTHENTICATION
                error.statusCode == 429 -> PollingFailureCategory.RATE_LIMITED
                error.statusCode >= 500 -> PollingFailureCategory.SERVER
                else -> PollingFailureCategory.CONNECTION
            }
            throw CollectionSourceException(category, error.message ?: "EVAASSIST_HTTP_ERROR")
        } catch (error: IOException) {
            throw CollectionSourceException(
                PollingFailureCategory.CONNECTION,
                error.message ?: "EVAASSIST_CONNECTION_ERROR"
            )
        }

        val captured = Instant.now()
        val measured = telemetry.updatedAt?.let(::parseInstant)
        val values = mapOf(
            "soc" to telemetry.soc.toString(),
            "odometer" to telemetry.odometer.toString(),
            "stock_range" to (telemetry.stockRange?.toString() ?: ""),
            "online" to telemetry.online.toString(),
            "ready" to (telemetry.ready?.toString() ?: ""),
            "updated_at" to (telemetry.updatedAt ?: "")
        )
        val digest = sha256(values.toSortedMap().toString() + "|" + telemetry.payloadJson)
        val sourceId = "evaassist-primary-vehicle"
        val observationId = sha256(
            sourceId + "|" + (measured?.toString() ?: captured.toString()) + "|" + digest
        )
        return RawObservation(
            observationId,
            sourceId,
            "evaassist-telemetry-v1",
            measured,
            captured,
            captured,
            values,
            digest,
            telemetry.payloadJson
        )
    }

    private fun parseInstant(value: String): Instant? =
        runCatching { Instant.parse(value) }.getOrNull()
            ?: runCatching { OffsetDateTime.parse(value).toInstant() }.getOrNull()

    private fun sha256(value: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
}
