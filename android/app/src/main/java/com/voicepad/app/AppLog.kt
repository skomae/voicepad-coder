package com.voicepad.app

import android.content.Context
import android.os.Build
import android.util.Log
import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStreamWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The app's own log, kept on disk so a session can be read back afterwards —
 * what was said, what the agent was told, what failed — without a debugger:
 *
 *   adb shell ls -l /sdcard/Android/data/com.voicepad.coder/files/logs
 *   adb pull /sdcard/Android/data/com.voicepad.coder/files/logs
 *   adb shell cat /sdcard/Android/data/com.voicepad.coder/files/logs/voicepad.log
 *
 * The external files dir is used because `adb` can read it on a release
 * install too (`run-as` only works on debuggable builds). Everything also goes
 * to logcat, so `adb logcat -s VoicePad.agent` still works while watching live.
 *
 * Rotation: at [MAX_BYTES] the file becomes `voicepad.1.log` and a fresh one
 * starts, so a device that runs for months cannot fill its storage. The switch
 * in coder settings stops writing immediately; the files stay until deleted.
 *
 * Every entry is one line: `12-02 00:31:02.123 I agent  prompt accepted`.
 */
object AppLog {
    const val DIR = "logs"
    private const val FILE = "voicepad.log"
    private const val ROTATED = "voicepad.1.log"
    private const val MAX_BYTES = 1_500_000L
    private const val PREFS = "logs"
    private const val KEY_ENABLED = "logging"
    /** Logcat tags are namespaced so `adb logcat -s VoicePad.agent` is exact. */
    private const val TAG_PREFIX = "VoicePad"

    private val lock = Any()
    private var appContext: Context? = null
    private var out: BufferedWriter? = null
    private var isEnabled = true
    private val clock = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)

    /** Called once from [VoicePadApplication.onCreate], after [CrashLog.install]. */
    fun install(context: Context) {
        val app = context.applicationContext
        appContext = app
        isEnabled = prefs(app).getBoolean(KEY_ENABLED, true)
        if (!isEnabled) return
        val version = runCatching { app.packageManager.getPackageInfo(app.packageName, 0).versionName }.getOrNull() ?: "?"
        write("S", "app", "session start · $version · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · ${Build.MANUFACTURER} ${Build.MODEL}")
        // Whatever the last launch left behind is the most useful thing in the file.
        runCatching { CrashLog.pending(app) }.getOrNull()?.let { write("C", "crash", "previous close:\n$it") }
    }

    /** False when the user turned logging off; nothing is written then. */
    fun enabled(): Boolean = isEnabled

    fun setEnabled(context: Context, on: Boolean) {
        appContext = context.applicationContext
        // The "off" line has to be written while logging is still on, or it is
        // the one line that never lands in the file.
        if (!on) write("S", "app", "logging off")
        isEnabled = on
        prefs(context).edit().putBoolean(KEY_ENABLED, on).apply()
        if (on) write("S", "app", "logging on")
    }

    fun i(tag: String, message: String) = write("I", tag, message)
    fun w(tag: String, message: String) = write("W", tag, message)
    fun e(tag: String, message: String) = write("E", tag, message)

    /** Where the log lives; created on first use. Never null. */
    fun dir(context: Context): File {
        val app = context.applicationContext
        val external = runCatching { app.getExternalFilesDir(DIR) }.getOrNull()
        val dir = external ?: File(app.filesDir, DIR)
        runCatching { if (!dir.exists()) dir.mkdirs() }
        return dir
    }

    fun file(context: Context): File = File(dir(context), FILE)

    private fun files(context: Context): List<File> {
        val d = dir(context)
        return listOf(File(d, FILE), File(d, ROTATED)).filter { it.exists() }
    }

    /** Bytes on disk, rotated file included — what settings shows. */
    fun size(context: Context): Long = files(context).sumOf { it.length() }

    /** The log as text, newest end kept when it is longer than [maxChars]. */
    fun read(context: Context, maxChars: Int = 200_000): String {
        val text = buildString {
            for (f in files(context).sortedBy { it.name == ROTATED }) {
                append(runCatching { f.readText() }.getOrElse { "(${f.name}: ${it.message})" })
            }
        }
        return if (text.length <= maxChars) text else "…${text.takeLast(maxChars)}"
    }

    /** Deletes the logs and the pending crash report in one go. */
    fun clear(context: Context) {
        synchronized(lock) {
            close()
            for (f in listOf(File(dir(context), FILE), File(dir(context), ROTATED), CrashLog.file(context))) {
                runCatching { f.delete() }
            }
        }
        // Logcat only: the point of deleting is an empty folder, so nothing is
        // written back into the file here.
        runCatching { Log.i(logcatTag("app"), "logs cleared") }
    }

    /** One line to the file and to logcat. Never throws: logging must not break a run. */
    private fun write(level: String, tag: String, message: String) {
        if (!isEnabled) return
        val tagText = if (tag.length <= 14) tag else tag.take(14)
        val text = message.trimEnd('\n')
        runCatching {
            when (level) {
                "W" -> Log.w(logcatTag(tagText), text)
                "E" -> Log.e(logcatTag(tagText), text)
                else -> Log.i(logcatTag(tagText), text)
            }
        }
        synchronized(lock) {
            runCatching {
                val context = appContext ?: return
                val file = file(context)
                if (out == null) open(file)
                val writer = out ?: return
                writer.write("${clock.format(Date())} $level $tagText  $text\n")
                // Blocking flush: a crash right after this line must not lose it.
                writer.flush()
                if (file.length() > MAX_BYTES) rotate(context, file)
            }
        }
    }

    private fun open(file: File) {
        out = BufferedWriter(OutputStreamWriter(FileOutputStream(file, true), Charsets.UTF_8))
    }

    private fun close() {
        runCatching { out?.close() }
        out = null
    }

    private fun rotate(context: Context, file: File) {
        close()
        runCatching {
            val rotated = File(dir(context), ROTATED)
            rotated.delete()
            file.renameTo(rotated)
        }
        runCatching { open(file(context)) }
    }

    private fun logcatTag(tag: String) = "$TAG_PREFIX.$tag"

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
