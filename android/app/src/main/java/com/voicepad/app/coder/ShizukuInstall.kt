package com.voicepad.app.coder

import android.app.Activity
import android.content.pm.PackageManager
import android.os.ParcelFileDescriptor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.shizuku.server.IShizukuService
import rikka.shizuku.Shizuku

/**
 * Installs an APK with the shell user (uid 2000) through the same Shizuku
 * binder [ScreenCapture] uses.
 *
 * Why not `pm install /sdcard/…` directly: system_server has no read access to
 * the FUSE mount, so it fails with "System server has no access to read file
 * context … fuse:s0". The shell user *can* read /sdcard, so the APK is copied
 * to /data/local/tmp first and installed from there. That copy is also what
 * makes this a true in-place upgrade of an already installed app.
 *
 * Nothing here throws: every failure is a [Result]. [install] never runs on
 * the caller's thread.
 */
object ShizukuInstall {

    /** Where the shell stages the APK; readable by the shell user only. */
    const val STAGING_DIR = "/data/local/tmp"

    sealed class Result {
        /** `Success` came back from pm install. */
        data class Ok(val line: String) : Result()

        /** Shizuku isn't running or hasn't granted this app: fall back to PackageInstaller. */
        data class Unavailable(val reason: String) : Result()

        /** The shell ran, and pm refused — [line] is pm's own "Failure [reason]". */
        data class Failed(val line: String) : Result()
    }

    fun hasPermission(): Boolean = ScreenCapture.hasPermission()

    fun requestPermission(activity: Activity) = ScreenCapture.requestPermission(activity)

    /**
     * Installs [readableApkPath] — a path the *shell* can read (/sdcard/…),
     * never the app's private cache. [name] only names the staged copy.
     */
    suspend fun install(readableApkPath: String, name: String = "voicepad.apk"): Result =
        withContext(Dispatchers.IO) {
            try {
                if (!Shizuku.pingBinder()) return@withContext Result.Unavailable(ScreenCapture.NOT_RUNNING)
                if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                    return@withContext Result.Unavailable(ScreenCapture.NO_PERMISSION)
                }

                val safe = name.replace(Regex("[^A-Za-z0-9._-]"), "_").take(64).ifBlank { "voicepad.apk" }
                val remote = "$STAGING_DIR/vpc-$safe"
                val script = "cp ${screenCaptureShellQuote(readableApkPath)} ${screenCaptureShellQuote(remote)} && " +
                    "chmod 644 ${screenCaptureShellQuote(remote)} && " +
                    "pm install -r -t ${screenCaptureShellQuote(remote)}"

                val service = IShizukuService.Stub.asInterface(Shizuku.getBinder())
                val process = service.newProcess(arrayOf("sh", "-c", script), null, null)
                val out = readAll(process.inputStream)
                val err = readAll(process.errorStream)
                val exit = try {
                    process.waitFor()
                } catch (t: Throwable) {
                    -1
                }
                try {
                    process.destroy()
                } catch (t: Throwable) {
                    // Already gone.
                }

                val text = listOf(out, err).joinToString("\n").trim()
                val failure = text.lineSequence().map { it.trim() }.firstOrNull { it.startsWith("Failure") }
                when {
                    failure != null -> Result.Failed(failure)
                    text.lineSequence().any { it.trim() == "Success" } -> Result.Ok("Success")
                    else -> Result.Failed(
                        (text.lineSequence().lastOrNull { it.isNotBlank() } ?: "pm install exited with $exit and printed nothing")
                            .trim().take(200),
                    )
                }
            } catch (t: Throwable) {
                Result.Failed(t.message ?: t.javaClass.simpleName)
            }
        }

    private fun readAll(descriptor: ParcelFileDescriptor?): String = try {
        if (descriptor == null) "" else ParcelFileDescriptor.AutoCloseInputStream(descriptor)
            .use { String(it.readBytes(), Charsets.UTF_8) }
    } catch (t: Throwable) {
        ""
    }
}
