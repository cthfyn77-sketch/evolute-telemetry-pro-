package ru.evolute.overlay

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return
        if (!android.provider.Settings.canDrawOverlays(context)) return
        val start = Intent(context, OverlayService::class.java).setAction(OverlayService.ACTION_SHOW)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(start)
        else context.startService(start)
    }
}
