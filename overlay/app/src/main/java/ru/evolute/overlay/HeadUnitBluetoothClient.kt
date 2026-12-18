package ru.evolute.overlay

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import android.content.Context
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.UUID

/** Persistent authenticated RFCOMM client. Wi-Fi remains available as fallback. */
class HeadUnitBluetoothClient(private val context: Context) {
    @Volatile private var socket: BluetoothSocket? = null
    @Volatile private var reader: BufferedReader? = null
    @Volatile private var writer: java.io.BufferedWriter? = null

    @Synchronized
    fun pair(mac: String, pin: String): String {
        connect(mac)
        try {
            val response = exchange(JSONObject().put("action", "pair").put("pin", pin))
            if (!response.optBoolean("ok")) throw IllegalStateException("PIN Bluetooth не принят")
            return response.getString("token")
        } catch (error: Exception) {
            close()
            throw error
        }
    }

    @Synchronized
    fun fetch(mac: String, token: String): JSONObject {
        connect(mac)
        try {
            val response = exchange(JSONObject().put("action", "state").put("token", token))
            if (!response.optBoolean("ok")) throw IllegalStateException("Bluetooth: требуется сопряжение")
            return response.getJSONObject("state")
        } catch (error: Exception) {
            close()
            throw error
        }
    }

    @Synchronized
    private fun connect(mac: String) {
        if (socket?.isConnected == true) return
        close()
        val adapter = BluetoothAdapter.getDefaultAdapter()
            ?: throw IllegalStateException("Bluetooth отсутствует")
        val device: BluetoothDevice = adapter.getRemoteDevice(mac)
        val candidate = device.createRfcommSocketToServiceRecord(SERVICE_UUID)
        candidate.connect()
        socket = candidate
        reader = BufferedReader(InputStreamReader(candidate.inputStream, Charsets.UTF_8))
        writer = candidate.outputStream.bufferedWriter(Charsets.UTF_8)
    }

    private fun exchange(request: JSONObject): JSONObject {
        val out = writer ?: throw IllegalStateException("Bluetooth не подключён")
        val input = reader ?: throw IllegalStateException("Bluetooth не подключён")
        out.write(request.toString())
        out.newLine()
        out.flush()
        val line = input.readLine() ?: throw IllegalStateException("Телефон закрыл Bluetooth-соединение")
        return JSONObject(line)
    }

    @Synchronized
    fun close() {
        runCatching { socket?.close() }
        socket = null
        reader = null
        writer = null
    }

    companion object {
        val SERVICE_UUID: UUID = UUID.fromString("6d3f2a10-8c4b-4e91-a2d7-5f6b8c9d0e11")
    }
}
