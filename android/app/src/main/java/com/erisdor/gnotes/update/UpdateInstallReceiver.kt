package com.erisdor.gnotes.update

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import com.erisdor.gnotes.App

/** The PackageInstaller session reports here (manifest component, not exported). */
class UpdateInstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION) return
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
        val updates = (context.applicationContext as? App)?.container?.updates
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                // Android wants one confirmation tap (always the first time, and where silent updates are not allowed)
                @Suppress("DEPRECATION")
                val confirm = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                else intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                if (confirm == null) { updates?.onInstallStatus(false, "The installer sent nothing to confirm"); return }
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                // Android silently drops activity launches from the background: UpdateManager launches it now only when the
                // app is in front, else holds it, posts a notification (taps may launch activities) and opens it on return.
                updates?.onConfirmationNeeded(
                    launch = { context.startActivity(confirm) },
                    notify = { UpdateNotifier.postReady(context, confirm) },
                )
            }
            PackageInstaller.STATUS_FAILURE_ABORTED -> updates?.onInstallStatus(false, "Install cancelled")
            PackageInstaller.STATUS_SUCCESS -> updates?.onInstallStatus(true, message)
            else -> updates?.onInstallStatus(false, message ?: "Installer status $status")
        }
    }

    companion object { const val ACTION = "com.erisdor.gnotes.action.UPDATE_STATUS" }
}
