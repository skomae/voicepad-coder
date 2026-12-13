package com.voicepad.app.coder

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import java.io.File

/**
 * Installs a built APK onto this phone, the same way an app store would.
 *
 * APKs that are already signed (anything from a GitHub release pipeline)
 * are installed byte-for-byte: they keep the key their pipeline gave them, so
 * they update the app that pipeline installed. Only an unsigned build (a vibed
 * project's CI artifact or a Mac build) is signed first, with the phone's key
 * ([CoderKeystore]) — see CoderController.signAndInstall.
 *
 * Nothing is ever uninstalled: an install is an update over the running app.
 */
object ApkInstaller {

    private const val TAG = "ApkInstaller"
    private const val ACTION_RESULT = "com.voicepad.coder.INSTALL_RESULT"

    /** PackageManager.INSTALL_REASON_USER; the constant itself is not in the SDK. */
    private const val INSTALL_REASON_USER = 4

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
        // The caller hands over an APK that is ready to install (signed already):
        // nothing is signed or re-signed here.
        val signed = apk
        return try {
            val installer = context.packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                setSize(signed.length())
                // The user tapped Install on this app's card: say so, and ask the
                // platform to install without a second confirmation. Without the
                // reason/action the session sits sealed and unapplied on ROMs
                // that treat UNSPECIFIED as "wait for the user" (seen on the
                // Retroid, where it never gets past 0.8 progress).
                runCatching { setInstallReason(INSTALL_REASON_USER) }
                    .onFailure { Log.w(TAG, "Could not set install reason: ${it.message}") }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    runCatching { setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED) }
                        .onFailure { Log.w(TAG, "Could not set USER_ACTION_NOT_REQUIRED: ${it.message}") }
                }
            }
            val session = installer.createSession(params)
            val opened = installer.openSession(session)
            var committed = false
            try {
                opened.openWrite("base.apk", 0, signed.length()).use { out ->
                    signed.inputStream().use { it.copyTo(out) }
                    // Flush the staged bytes before handing the session over.
                    opened.fsync(out)
                }
                val done = Intent(ACTION_RESULT).setPackage(context.packageName)
                opened.commit(
                    android.app.PendingIntent.getBroadcast(
                        context,
                        session,
                        done,
                        android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE,
                    ).intentSender
                )
                committed = true
            } finally {
                // After commit the platform owns the session; closing it here
                // races the (asynchronous) install. On this ROM that left the
                // session sealed but never committed. Only close on failure.
                if (!committed) runCatching { opened.close() }
            }
            Result(true, "Installing…")
        } catch (e: Exception) {
            Log.e(TAG, "Install of ${signed.name} failed", e)
            Result(false, "Install failed: ${e.message}")
        }
    }

    /** Signs an unsigned [apk] with the phone's key and returns the signed copy in the cache. */
    fun sign(context: Context, apk: File): File {
        val keystore = CoderKeystore.forApp(context)
        val signed = File(context.cacheDir, "coder/${apk.nameWithoutExtension}-signed.apk")
        signed.parentFile?.mkdirs()
        val bytes = ApkSigner.sign(apk.readBytes(), keystore)
        signed.writeBytes(bytes)
        Log.i(TAG, "signed ${apk.name} (${apk.length()} → ${signed.length()} bytes) with ${keystore.fingerprint}")
        return signed
    }

    /** True when this phone already has an app with [appId] installed. */
    fun installed(context: Context, appId: String): Boolean =
        runCatching { context.packageManager.getPackageInfo(appId, 0) }.isSuccess

    fun open(context: Context, appId: String) {
        val intent = context.packageManager.getLaunchIntentForPackage(appId) ?: return
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
