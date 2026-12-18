package ru.evolute.overlay

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import android.content.Context
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.UUID
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicReference

/** Bounded RFCOMM requests. Wi-Fi remains available as fallback. */
class HeadUnitBluetoothClient(private val context: Context) {
    private val activeSocket = AtomicReference<BluetoothSocket?>(null)

    fun pair(mac: String, pin: String): String {
        val response = exchangeWithTimeout(mac, JSONObject().put("action", "pair").put("pin", pin))
        if (!response.optBoolean("ok")) throw IllegalStateException("PIN Bluetooth не принят")
        return response.getString("token")
    }

    fun fetch(mac: String, token: String): JSONObject {
        val response = exchangeWithTimeout(mac, JSONObject().put("action", "state").put("token", token))
        if (!response.optBoolean("ok")) throw IllegalStateException("Bluetooth: требуется сопряжение")
        return response.getJSONObject("state")
    }

    private fun exchangeWithTimeout(mac: String, request: JSONObject): JSONObject {
        val task = FutureTask<JSONObject> {
            val adapter = BluetoothAdapter.getDefaultAdapter()
                ?: throw IllegalStateException("Bluetooth отсутствует")
            val device: BluetoothDevice = adapter.getRemoteDevice(mac)
            runCatching { adapter.cancelDiscovery() }
            val candidate = device.createRfcommSocketToServiceRecord(SERVICE_UUID)
            activeSocket.set(candidate)
            try {
                candidate.connect()
                val out = candidate.outputStream.bufferedWriter(Charsets.UTF_8)
                val input = BufferedReader(InputStreamReader(candidate.inputStream, Charsets.UTF_8))
                out.write(request.toString())
                out.newLine()
                out.flush()
                val line = input.readLine()
                    ?: throw IllegalStateException("Телефон закрыл Bluetooth-соединение")
                JSONObject(line)
            } finally {
                activeSocket.compareAndSet(candidate, null)
                runCatching { candidate.close() }
            }
        }
        Thread(task, "OverlayBluetoothRequest").apply {
            isDaemon = true
            start()
        }
        return try {
            task.get(IO_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        } catch (timeout: TimeoutException) {
            close()
            task.cancel(true)
            throw IllegalStateException("Тайм-аут Bluetooth (" + IO_TIMEOUT_SECONDS + " с)", timeout)
        } catch (error: Exception) {
            close()
            task.cancel(true)
            val cause = error.cause ?: error
            if (cause is Exception) throw cause
            throw IllegalStateException("Ошибка Bluetooth", cause)
        }
    }

    fun close() {
        activeSocket.getAndSet(null)?.let { runCatching { it.close() } }
    }

    companion object {
        val SERVICE_UUID: UUID = UUID.fromString("6d3f2a10-8c4b-4e91-a2d7-5f6b8c9d0e11")
        private const val IO_TIMEOUT_SECONDS = 7L
    }
}
