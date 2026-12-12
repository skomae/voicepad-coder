package com.voicepad.app.coder

import android.content.Context
import kotlinx.coroutines.delay
import java.util.Base64
import java.util.UUID

/**
 * The job queue the Termux daemon polls (see `assets/vpc-daemon.sh`).
 *
 * On ROMs that refuse to let this app start Termux's RUN_COMMAND service, the
 * app cannot hand a command over — but it can write a file. Each job is one
 * JSON envelope in `jobs/in/`, published by rename so a half-written file is
 * never visible, and the answer appears as `jobs/out/<id>.{out,err,exit}`.
 * `jobs/daemon.heartbeat` is the daemon's liveness: no fresh heartbeat means
 * nothing is listening, which the UI has to say out loud instead of showing
 * "Sending to pi…" forever.
 *
 * The envelope carries base64 because the script is arbitrary bash: newlines,
 * quotes and `$` must survive the trip without any escaping rules.
 */
class JobQueue(private val workspace: Workspace) {

    data class Outcome(
        val stdout: String,
        val stderr: String,
        val exit: Int,
        val timedOut: Boolean = false,
    ) {
        val ok: Boolean get() = exit == 0
        /** What to show a person: stdout, or stderr when stdout is empty. */
        val text: String get() = if (stdout.isBlank()) stderr.trim() else stdout.trim()
    }

    /** Writes [script] as a job; returns its id, or null when the folder refused the write. */
    fun enqueue(script: String, tag: String): String? {
        val id = newId()
        if (!workspace.mkdirs(WorkspacePaths.JOB_IN)) return null
        if (!workspace.writeText(WorkspacePaths.jobTemp(id), envelope(script, tag, System.currentTimeMillis()))) return null
        if (!workspace.rename(WorkspacePaths.jobTemp(id), "$id.json")) {
            workspace.delete(WorkspacePaths.jobTemp(id))
            return null
        }
        return id
    }

    /** Milliseconds since the daemon last touched its heartbeat, or null when it never did. */
    fun heartbeatAgeMs(now: Long = System.currentTimeMillis()): Long? {
        val at = workspace.lastModified(WorkspacePaths.HEARTBEAT)
        if (at <= 0) return null
        return (now - at).coerceAtLeast(0)
    }

    fun bridgeAlive(now: Long = System.currentTimeMillis()): Boolean = alive(heartbeatAgeMs(now))

    /** Waits for `jobs/out/<id>.exit`, which the daemon writes last. */
    suspend fun await(
        id: String,
        capMs: Long = DEFAULT_CAP_MS,
        pollMs: Long = 200,
    ): Outcome? {
        val deadline = System.currentTimeMillis() + capMs
        while (System.currentTimeMillis() < deadline) {
            val exit = parseExit(workspace.readText(WorkspacePaths.jobExit(id)))
            if (exit != null) {
                return Outcome(
                    stdout = workspace.readText(WorkspacePaths.jobStdout(id)).orEmpty(),
                    stderr = workspace.readText(WorkspacePaths.jobStderr(id)).orEmpty(),
                    exit = exit,
                )
            }
            delay(pollMs)
        }
        return Outcome("", "no answer from the Termux daemon in ${capMs} ms", -1, timedOut = true)
    }

    /** Drops the daemon script in the shared folder so Termux can run it after a reinstall. */
    fun installDaemon(context: Context): Boolean {
        val bytes = runCatching { context.assets.open(DAEMON_ASSET).use { it.readBytes() } }.getOrNull() ?: return false
        if (workspace.readText(WorkspacePaths.DAEMON)?.let { it.toByteArray().contentEquals(bytes) } == true) return true
        return workspace.write(WorkspacePaths.DAEMON, bytes)
    }

    companion object {
        const val DAEMON_ASSET = "vpc-daemon.sh"
        /** The daemon touches the heartbeat every second; 10 s is "off", not "slow". */
        const val HEARTBEAT_STALE_MS = 10_000L
        const val DEFAULT_CAP_MS = 30_000L

        fun newId(): String = UUID.randomUUID().toString().replace("-", "").take(12)

        fun envelope(script: String, tag: String, ts: Long): String {
            val b64 = Base64.getEncoder().encodeToString(script.toByteArray())
            return "{\"script_b64\":\"$b64\",\"tag\":\"${safeTag(tag)}\",\"ts\":$ts}"
        }

        /** Nothing but a label ever reaches the daemon's log: no quotes, no spaces. */
        fun safeTag(raw: String): String =
            raw.lowercase().replace(Regex("[^a-z0-9-]+"), "-").trim('-').take(24).ifBlank { "job" }

        fun alive(heartbeatAgeMs: Long?): Boolean = heartbeatAgeMs != null && heartbeatAgeMs <= HEARTBEAT_STALE_MS

        fun parseExit(text: String?): Int? = text?.trim()?.toIntOrNull()

        /** The exact line to paste in Termux, for the doctor and the strip. */
        fun daemonCommand(workspaceRealPath: String?): String? {
            val root = workspaceRealPath?.takeIf { it.isNotBlank() } ?: return null
            return "tmux new -d -s vpc-daemon bash $root/${WorkspacePaths.DAEMON}"
        }
    }
}
