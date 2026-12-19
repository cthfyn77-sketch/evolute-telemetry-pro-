package ru.evolute.overlay

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) return

        // Do not start an empty overlay before the first successful phone pairing.
        val bridge = context.getSharedPreferences("bridge", Context.MODE_PRIVATE)
        val token = bridge.getString("token", null)
        val mac = bridge.getString("bt_mac", null)
        val host = bridge.getString("host", null)
        if (token.isNullOrBlank() || (mac.isNullOrBlank() && host.isNullOrBlank())) return
        if (!Settings.canDrawOverlays(context)) return

        val start = Intent(context, OverlayService::class.java).setAction(OverlayService.ACTION_SHOW)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(start)
            else context.startService(start)
        } catch (_: Exception) {
            // Some head-unit firmware blocks boot-time background starts.
            // The saved pairing remains intact and can be restored by opening the app.
        }
    }
}
