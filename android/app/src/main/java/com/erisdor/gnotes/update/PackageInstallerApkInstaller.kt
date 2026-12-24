package com.erisdor.gnotes.update

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import android.util.Log
import java.io.File

/**
 * PackageInstaller session first (it reports back and can update without a prompt where Android allows it); if the session
 * cannot be created, the system installer through a FileProvider URI. Both need the "install unknown apps" switch for this app.
 */
class PackageInstallerApkInstaller(private val context: Context) : ApkInstaller {
    override fun canInstall(): Boolean = context.packageManager.canRequestPackageInstalls()

    override fun openInstallPermissionSettings() {
        val i = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(i)
    }

    override fun install(apk: File, expectedVersion: String) {
        val info = context.packageManager.getPackageArchiveInfo(apk.path, 0)
            ?: throw UpdateException(UpdateException.Kind.Install, NOT_THIS_APP)
        if (info.packageName != context.packageName) {
            throw UpdateException(UpdateException.Kind.Install, NOT_THIS_APP)
        }
        try {
            commitSession(apk)
        } catch (e: UpdateException) {
            throw e
        } catch (e: Exception) {
            Log.w("AppUpdate", "install session failed (${e.javaClass.simpleName}), using the system installer")
            viaSystemInstaller(apk)
        }
    }

    override fun abandonSessions() {
        val pi = context.packageManager.packageInstaller
        pi.mySessions.forEach { runCatching { pi.abandonSession(it.sessionId) } }
    }

    override fun clearConfirmNotification() = UpdateNotifier.clear(context)

    private companion object { const val NOT_THIS_APP = "The download is not this app, so it was not installed" }

    private fun commitSession(apk: File) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            apk.inputStream().use { input ->
                session.openWrite("app.apk", 0, apk.length()).use { out ->
                    input.copyTo(out)
                    session.fsync(out)
                }
            }
            // explicit component: the manifest receiver has no intent-filter, so an action+package intent never
            // reached it and the confirm screen never opened (v1.3.0/v1.4.0 bug, "handed to Android's installer")
            val intent = Intent(context, UpdateInstallReceiver::class.java).setAction(UpdateInstallReceiver.ACTION)
            // the system fills in the status extras, so the PendingIntent has to be mutable
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            session.commit(PendingIntent.getBroadcast(context, id, intent, flags).intentSender)
        }
    }

    private fun viaSystemInstaller(apk: File) {
        val uri = FileProvider.getUriForFile(context, context.packageName + ".files", apk)
        @Suppress("DEPRECATION")
        val i = Intent(Intent.ACTION_INSTALL_PACKAGE).setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(i)
    }
}
