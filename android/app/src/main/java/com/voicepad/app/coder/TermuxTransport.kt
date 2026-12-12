package com.voicepad.app.coder

import android.content.Context

/** What the settings row calls each choice. */
fun Transport.label(): String = when (this) {
    Transport.AUTO -> "auto"
    Transport.INTENT -> "intent"
    Transport.QUEUE -> "queue"
}

/** What the user asked for, in settings. */
enum class Transport { AUTO, INTENT, QUEUE }

/** What is actually carrying commands right now. */
enum class Carrying { INTENT, QUEUE, NONE }

/**
 * Picks how a Termux command is delivered.
 *
 * Two carriers exist:
 *  - INTENT — Termux's `RUN_COMMAND` service. Direct, no setup, but a ROM can
 *    refuse the start (ColorOS does: `OplusAppStartupManager: prevent start
 *    com.termux … by com.voicepad.coder`) and the refusal is silent.
 *  - QUEUE — an envelope in the shared folder for `vpc-daemon.sh`, which runs
 *    inside Termux. Slower (~1 s), needs the daemon started once, but it cannot
 *    be blocked by the ROM and it reports its own liveness.
 *
 * Detection is by evidence, never by assumption: a fresh daemon heartbeat means
 * QUEUE; an unanswered intent probe means INTENT is dead; otherwise INTENT.
 */
object TermuxTransport {

    private const val PREFS = "coder"
    private const val KEY = "transport"

    @Volatile var forced: Transport = Transport.AUTO

    /** True once an intent-delivered probe went unanswered: the ROM blocks us. */
    @Volatile var intentBlocked: Boolean = false

    @Volatile var carrying: Carrying = Carrying.INTENT

    /** Last heartbeat age seen, for the doctor; null when the daemon never wrote one. */
    @Volatile var heartbeatAgeMs: Long? = null

    @Volatile private var ws: Workspace? = null
    @Volatile private var checkedAt = 0L

    fun attach(workspace: Workspace?) {
        ws = workspace
        checkedAt = 0
    }

    fun workspace(): Workspace? = ws

    fun daemonCommand(): String? = JobQueue.daemonCommand(ws?.realPath)

    fun load(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        forced = runCatching { Transport.valueOf(prefs.getString(KEY, null) ?: Transport.AUTO.name) }
            .getOrDefault(Transport.AUTO)
    }

    fun setForced(context: Context, transport: Transport, workspace: Workspace? = ws) {
        forced = transport
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, transport.name).apply()
        attach(workspace)
        evaluate(force = true)
    }

    /**
     * Recomputes [carrying] from what can be observed cheaply: the daemon's
     * heartbeat. The intent probe is asynchronous and lives in the controller;
     * its conclusion arrives as [intentBlocked].
     */
    fun evaluate(force: Boolean = false): Carrying {
        val now = System.currentTimeMillis()
        if (!force && now - checkedAt < 1_000) return carrying
        checkedAt = now
        val age = ws?.let { JobQueue(it).heartbeatAgeMs(now) }
        heartbeatAgeMs = age
        carrying = choose(forced, intentBlocked, JobQueue.alive(age))
        return carrying
    }

    fun choose(forced: Transport, intentBlocked: Boolean, daemonAlive: Boolean): Carrying = when (forced) {
        // Asked for the intent path explicitly: obey, but never pretend it works.
        Transport.INTENT -> if (intentBlocked && !daemonAlive) Carrying.NONE else Carrying.INTENT
        Transport.QUEUE -> if (daemonAlive) Carrying.QUEUE else Carrying.NONE
        Transport.AUTO -> when {
            daemonAlive -> Carrying.QUEUE
            intentBlocked -> Carrying.NONE
            else -> Carrying.INTENT
        }
    }

    /** One line for the doctor: what is carrying commands, and why. */
    fun describe(): String = when (carrying) {
        Carrying.QUEUE -> "queue · daemon alive" + (heartbeatAgeMs?.let { " ${it / 1000}s ago" } ?: "")
        Carrying.INTENT -> "intent" + if (intentBlocked) " (probe failed)" else ""
        Carrying.NONE -> buildString {
            append(if (intentBlocked) "off · the ROM blocks Termux's service" else "off · no daemon heartbeat")
            daemonCommand()?.let { append(" — run: $it") }
        }
    }
}
