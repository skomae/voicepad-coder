package com.voicepad.app.coder

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Receives Termux's RUN_COMMAND result broadcasts (stdout/stderr/exit code) and
 * hands them to the single probe that is currently listening. A manifest
 * receiver is used because Termux delivers the result through a PendingIntent
 * broadcast, which needs a stable, exported receiver — a dynamically-registered
 * receiver with a per-call action proved unreliable.
 */
class TermuxResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val out = intent.getStringExtra("com.termux.RUN_COMMAND_STDOUT").orEmpty()
        val err = intent.getStringExtra("com.termux.RUN_COMMAND_STDERR").orEmpty()
        val code = intent.getIntExtra("com.termux.RUN_COMMAND_EXIT_CODE", -1)
        TermuxResultBus.deliver(out, err, code)
    }
}

/** One-listener bus: the doctor probe and its self-fix are the only users, and they run serially. */
object TermuxResultBus {
    @Volatile
    var listener: ((stdout: String, stderr: String, exitCode: Int) -> Unit)? = null

    fun deliver(stdout: String, stderr: String, exitCode: Int) {
        val l = listener ?: return
        android.os.Handler(android.os.Looper.getMainLooper()).post { l(stdout, stderr, exitCode) }
    }
}
