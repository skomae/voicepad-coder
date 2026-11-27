package com.voicepad.app.coder

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import java.io.File

/** Installs a built APK onto this phone, the same way an app store would. */
object ApkInstaller {

    data class Result(val ok: Boolean, val message: String)

    fun install(context: Context, apk: File): Result {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
            runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
            return Result(false, "Allow \"Install unknown apps\" for VoicePad Coder, then tap Install again.")
        }
        return try {
            val installer = context.packageManager.packageInstaller
            val session = installer.createSession(
                PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                    setSize(apk.length())
                }
            )
            installer.openSession(session).use { stream ->
                stream.openWrite("base.apk", 0, apk.length()).use { out ->
                    apk.inputStream().use { it.copyTo(out) }
                }
                val done = Intent("com.voicepad.coder.INSTALL_RESULT").setPackage(context.packageName)
                stream.commit(
                    android.app.PendingIntent.getBroadcast(
                        context,
                        session,
                        done,
                        android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE,
                    ).intentSender
                )
            }
            Result(true, "Installing…")
        } catch (e: Exception) {
            Result(false, "Install failed: ${e.message}")
        }
    }

    /** True when this phone already has an app with [appId] installed. */
    fun installed(context: Context, appId: String): Boolean =
        runCatching { context.packageManager.getPackageInfo(appId, 0) }.isSuccess

    fun open(context: Context, appId: String) {
        val intent = context.packageManager.getLaunchIntentForPackage(appId) ?: return
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
