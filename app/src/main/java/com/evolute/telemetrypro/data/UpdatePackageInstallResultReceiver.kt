package com.evolute.telemetrypro.data

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.os.Build
import com.evolute.telemetrypro.EvoluteTelemetryApplication

/**
 * Receives the OS-owned PackageInstaller result. The callback is explicit and
 * package-private; only the system PendingIntent created by Core can invoke it.
 */
class UpdatePackageInstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_UPDATE_INSTALL_RESULT) return
        val version = intent.getStringExtra(EXTRA_VERSION)?.takeIf(String::isNotBlank) ?: return

        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirmation = if (Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT) as? Intent
                } ?: return
                confirmation.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { context.startActivity(confirmation) }
            }
            PackageInstaller.STATUS_SUCCESS -> {
                (context.applicationContext as? EvoluteTelemetryApplication)
                    ?.coreRuntime
                    ?.recordUpdateInstallResult(version, applied = true)
            }
            else -> {
                val status = intent.getIntExtra(
                    PackageInstaller.EXTRA_STATUS,
                    PackageInstaller.STATUS_FAILURE
                )
                (context.applicationContext as? EvoluteTelemetryApplication)
                    ?.coreRuntime
                    ?.recordUpdateInstallResult(
                        version,
                        applied = false,
                        reasonCode = "PACKAGE_INSTALL_STATUS_$status"
                    )
            }
        }
    }

    companion object {
        const val ACTION_UPDATE_INSTALL_RESULT =
            "com.evolute.telemetrypro.action.UPDATE_INSTALL_RESULT"
        const val EXTRA_VERSION = "com.evolute.telemetrypro.extra.UPDATE_VERSION"
    }
}
