package com.voicepad.app.coder

import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.os.ParcelFileDescriptor
import androidx.core.app.ActivityCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.shizuku.server.IShizukuService
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuProvider
import java.io.File

/**
 * Screenshots without a MediaProjection consent dialog: Shizuku runs
 * `screencap` as the shell user, which is exactly what `adb shell screencap`
 * would do. Nothing here throws — every failure is a [ScreenCapture.Result].
 *
 * Integration:
 *  - Call [ScreenCapture.hasPermission] before offering the "take a screenshot"
 *    affordance, and [ScreenCapture.requestPermission] from an Activity when
 *    Shizuku is running but not yet granted (it shows Shizuku's own dialog and
 *    the result arrives in the Activity's onRequestPermissionsResult).
 *  - [capture] does blocking I/O on Dispatchers.IO; call it from a coroutine,
 *    never the main thread.
 *  - Shizuku must be started (ADB or wireless debugging) and kept alive; when
 *    its binder is dead the result is Unavailable, not Failed.
 */
object ScreenCapture {

    const val PERMISSION_REQUEST_CODE = 6412

    const val NOT_RUNNING =
        "Shizuku is not running — open Shizuku and start it over ADB or wireless debugging"

    const val NO_PERMISSION =
        "Shizuku is running but VoicePad has no permission — open Shizuku and allow VoicePad"

    sealed class Result {
        data class Ok(val path: String) : Result()
        data class Unavailable(val reason: String) : Result()
        data class Failed(val message: String) : Result()
    }

    /** True only when Shizuku's binder is alive *and* the API permission is granted. */
    fun hasPermission(): Boolean = try {
        Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (t: Throwable) {
        false
    }

    /**
     * Asks Shizuku for the API permission. No-op when Shizuku is down or the
     * permission is already granted. Shizuku < 11 has no runtime permission.
     */
    fun requestPermission(activity: Activity) {
        try {
            if (!Shizuku.pingBinder()) return
            if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) return
            if (Shizuku.isPreV11()) return
            try {
                Shizuku.requestPermission(PERMISSION_REQUEST_CODE)
            } catch (t: Throwable) {
                // Older managers answer only the classic runtime-permission path.
                ActivityCompat.requestPermissions(activity, arrayOf(ShizukuProvider.PERMISSION), PERMISSION_REQUEST_CODE)
            }
        } catch (t: Throwable) {
            // Never throw at the UI: the caller re-checks hasPermission().
        }
    }

    /**
     * Writes a PNG of the current screen to [targetFile] (parent dirs created,
     * an existing file replaced). Runs `screencap` as the shell user via
     * Shizuku, then verifies the exit code and the PNG signature before
     * reporting Ok — a zero exit alone is not trusted.
     */
    suspend fun capture(context: Context, targetFile: File): Result = withContext(Dispatchers.IO) {
        try {
            if (!Shizuku.pingBinder()) return@withContext Result.Unavailable(NOT_RUNNING)
            if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                return@withContext Result.Unavailable(NO_PERMISSION)
            }

            val parent = targetFile.parentFile
            if (parent != null && !parent.exists() && !parent.mkdirs()) {
                return@withContext Result.Failed("couldn't create ${parent.absolutePath}")
            }
            if (targetFile.exists() && !targetFile.delete()) {
                return@withContext Result.Failed("couldn't replace ${targetFile.absolutePath}")
            }

            val path = targetFile.absolutePath
            val quoted = screenCaptureShellQuote(path)
            val script = "screencap -p $quoted && chmod 644 $quoted"

            // Shizuku 13 keeps `Shizuku.newProcess` private; the public route to
            // the same call is its IShizukuService binder (what the library
            // itself uses internally). On <= 13.1.5 this is a shell process.
            val service = IShizukuService.Stub.asInterface(Shizuku.getBinder())
            val process = service.newProcess(arrayOf("sh", "-c", script), null, null)
            val stderr = try {
                ParcelFileDescriptor.AutoCloseInputStream(process.errorStream)
                    .use { String(it.readBytes(), Charsets.UTF_8) }
            } catch (t: Throwable) {
                ""
            }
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

            if (exit != 0) {
                val detail = stderr.trim().takeIf { it.isNotEmpty() }?.let { ": ${it.take(200)}" }.orEmpty()
                return@withContext Result.Failed("screencap exited with $exit$detail")
            }
            if (!targetFile.isFile || targetFile.length() == 0L) {
                return@withContext Result.Failed("screencap reported success but wrote no file to $path")
            }
            if (!screenCaptureIsPng(targetFile)) {
                return@withContext Result.Failed("$path is not a PNG — screencap wrote something else")
            }
            Result.Ok(path)
        } catch (t: Throwable) {
            Result.Failed(t.message ?: t.javaClass.simpleName)
        }
    }
}

/** Single-quotes a path for `sh -c`, escaping embedded quotes the POSIX way. */
internal fun screenCaptureShellQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

/** True when [file] starts with the 8-byte PNG signature. */
internal fun screenCaptureIsPng(file: File): Boolean {
    if (!file.isFile || file.length() < PNG_SIGNATURE.size) return false
    return try {
        file.inputStream().use { input ->
            val header = ByteArray(PNG_SIGNATURE.size)
            var read = 0
            while (read < header.size) {
                val n = input.read(header, read, header.size - read)
                if (n <= 0) break
                read += n
            }
            read == header.size && header.contentEquals(PNG_SIGNATURE)
        }
    } catch (t: Throwable) {
        false
    }
}

private val PNG_SIGNATURE = byteArrayOf(
    0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
)
