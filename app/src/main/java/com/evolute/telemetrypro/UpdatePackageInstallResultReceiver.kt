package com.evolute.telemetrypro

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build

/**
 * Receives PackageInstaller's asynchronous result. User confirmation is delegated
 * to Android's system confirmation activity; no install action is performed here.
 */
class UpdatePackageInstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_UPDATE_INSTALL_RESULT) return
        val version = intent.getStringExtra(EXTRA_VERSION)?.takeIf { it.isNotBlank() } ?: return
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)

        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            val confirmationIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(Intent.EXTRA_INTENT) as? Intent
            }
            if (confirmationIntent != null) {
                confirmationIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(confirmationIntent)
            }
            return
        }

        val applied = status == PackageInstaller.STATUS_SUCCESS
        val reasonCode = if (applied) null else "PACKAGE_INSTALL_STATUS_$status"
        val application = context.applicationContext as? EvoluteTelemetryApplication ?: return
        application.coreRuntime.recordUpdateInstallResult(version, applied, reasonCode)
    }

    companion object {
        const val ACTION_UPDATE_INSTALL_RESULT =
            "com.evolute.telemetrypro.action.UPDATE_INSTALL_RESULT"
        const val EXTRA_VERSION = "com.evolute.telemetrypro.extra.UPDATE_VERSION"
    }
}
