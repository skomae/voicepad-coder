package com.voicepad.app.coder

import android.content.Context
import android.content.Intent
import android.net.Uri

/**
 * A self-diagnosing Termux doctor, ordered as a ladder where each rung needs
 * the one before it:
 *
 *   1. package installed       — pure Android, no Termux needed.
 *   2. RUN_COMMAND permission  — runtime (dangerous); Termux refuses without it.
 *   3. bootstrapped            — `$PREFIX/bin/bash` exists (first launch done).
 *   4. external apps           — `allow-external-apps=true` in termux.properties.
 *   5. toolchain               — node / tmux / git / pi present.
 *   6. pi starts               — `pi --version` runs.
 *   7. storage write access    — Termux can write the shared workspace.
 *
 * The probe writes its answer to a file in the shared workspace and ends with
 * `sync`, because the app reads it back through the SAF DocumentsProvider,
 * which reads the *backing* store — Termux's raw writes are buffered in the
 * FUSE layer and are invisible to SAF until flushed. The app's readback polls
 * that file until the probe's nonce shows up, so a slow flush is tolerated
 * instead of being reported as "couldn't reach Termux".
 */
enum class DoctorStatus { OK, FAIL, UNKNOWN, CHECKING }

enum class FixKind { SELF_FIX, OPEN_TERMUX, OPEN_FDROID, REQUEST_PERMISSION, NONE }

data class DoctorStep(
    val id: String,
    val title: String,
    val status: DoctorStatus,
    val detail: String,
    /** The fix: a command to run, an instruction, or an intent label. */
    val fix: String? = null,
    val fixKind: FixKind = FixKind.NONE,
    /** The exact command line to copy (when there is one), for the Copy button. */
    val command: String? = null,
)

data class DoctorReport(
    val steps: List<DoctorStep>,
    val checkedAt: Long = System.currentTimeMillis(),
    val note: String? = null,
)

object TermuxDoctor {

    const val PACKAGE = "com.termux"
    private const val PREFIX = "/data/data/com.termux/files/usr"

    // Rung ids, stable for tests and the fix buttons.
    const val RUNG_INSTALLED = "installed"
    const val RUNG_PERMISSION = "permission"
    const val RUNG_TRANSPORT = "transport"
    const val RUNG_BOOT = "boot"
    const val RUNG_EXT = "ext"
    const val RUNG_TOOLCHAIN = "toolchain"
    const val RUNG_PI = "pi"
    const val RUNG_STORAGE = "storage"

    /** The one line that allows external apps; shown, never written to the clipboard. */
    const val ALLOW_EXTERNAL_LINE =
        "mkdir -p ~/.termux && grep -q '^allow-external-apps=true' ~/.termux/termux.properties || " +
            "echo 'allow-external-apps=true' >> ~/.termux/termux.properties; termux-reload-settings"

    const val INSTALL_TOOLCHAIN_CMD =
        "pkg update && pkg install -y git nodejs libc++ tmux && npm i -g @earendil-works/pi-coding-agent"

    const val FDROID_URL = "https://f-droid.org/en/packages/com.termux/"

    /** App-side check that needs no Termux. */
    fun installed(context: Context): Boolean =
        runCatching { context.packageManager.getPackageInfo(PACKAGE, 0) }.isSuccess

    /** Resolves the pi CLI the way TermuxBridge does: node for symlinked npm installs. */
    private val PI_RESOLVER = """
        pi_cmd() {
          p="$PREFIX/bin/pi"
          if [ -L "${'$'}p" ]; then printf 'node %s' "${'$'}(readlink -f "${'$'}p")"
          elif [ -x "${'$'}p" ]; then printf '%s' "${'$'}p"
          else printf 'pi'; fi
        }
    """.trimIndent()

    /**
     * The probe script, run through RUN_COMMAND in the background. It writes
     * one `key value` line per check to `workspace/logs/doctor.txt`, headed by
     * `probe <nonce>` so the app can tell this run's answer apart from a stale
     * file, and ends with `sync` so the SAF readback sees the flushed bytes.
     * With no workspace there is nowhere to drop the answer, so it only echoes.
     */
    fun probeScript(workspace: String?, nonce: String): String {
        val storage = if (workspace != null) {
            "if touch ${shellQuote("$workspace/.vpc-write-test")} 2>/dev/null; then echo \"storage ok\"; rm -f ${shellQuote("$workspace/.vpc-write-test")}; else echo \"storage blocked\"; fi"
        } else {
            "echo \"storage nok\""
        }
        val body = """
            if [ -x "$PREFIX/bin/bash" ]; then echo "boot ok"; else echo "boot missing"; fi
            if grep -q '^allow-external-apps=true' "${'$'}HOME/.termux/termux.properties" 2>/dev/null; then echo "ext ok"; else echo "ext blocked"; fi
            echo "node ${'$'}(node -v 2>/dev/null || echo missing)"
            echo "tmux ${'$'}(tmux -V 2>/dev/null | sed 's/^tmux //' || echo missing)"
            echo "git ${'$'}(git --version 2>/dev/null | sed 's/^git version //' || echo missing)"
            if [ -x "$PREFIX/bin/pi" ] || [ -L "$PREFIX/bin/pi" ]; then echo "pi present"; else echo "pi missing"; fi
            PV=${'$'}(pi_cmd)
            if ${'$'}PV --version >/dev/null 2>&1; then echo "piver ok ${'$'}(${'$'}PV --version 2>&1 | head -1)"; else echo "piver broken"; fi
            $storage
        """.trimIndent()
        return if (workspace != null) {
            val dir = "$workspace/${WorkspacePaths.LOGS}"
            val target = "$dir/doctor.txt"
            // Write to a temp file and rename it into place: the app's SAF read
            // sees either the old file or the complete new one, never a partial
            // write (the nonce is the first line, so a mid-write read would
            // otherwise match the nonce and parse half the checks).
            """
                export PATH=$PREFIX/bin:${'$'}PATH
                $PI_RESOLVER
                mkdir -p ${shellQuote(dir)}
                {
                  echo "probe $nonce"
                  $body
                } | tee ${shellQuote("$target.tmp")}
                mv ${shellQuote("$target.tmp")} ${shellQuote(target)}
                sync
            """.trimIndent()
        } else {
            """
                export PATH=$PREFIX/bin:${'$'}PATH
                $PI_RESOLVER
                echo "probe $nonce"
                $body
            """.trimIndent()
        }
    }

    /** The toolchain install; output goes to `logs/install.log` with a done marker and `sync`. */
    fun installScript(workspace: String?): String {
        val log = workspace?.let { shellQuote("$it/${WorkspacePaths.LOGS}/install.log") }
        return if (log != null) {
            """
                export PATH=$PREFIX/bin:${'$'}PATH
                mkdir -p ${shellQuote("$workspace/${WorkspacePaths.LOGS}")}
                { $INSTALL_TOOLCHAIN_CMD; } 2>&1 | tee $log
                echo vpc-install-done | tee -a $log
                sync
            """.trimIndent()
        } else {
            """
                export PATH=$PREFIX/bin:${'$'}PATH
                $INSTALL_TOOLCHAIN_CMD
            """.trimIndent()
        }
    }

    /**
     * Builds the ladder. [probe] is the raw doctor.txt text (null when the
     * probe never answered); [hasWorkspace] is whether a shared folder is
     * picked. Every rung gets a real pass/fail when the probe answered, and a
     * specific reason (not "couldn't reach") when it didn't.
     */
    fun report(
        installed: Boolean,
        permissionGranted: Boolean,
        probe: String?,
        hasWorkspace: Boolean,
        transport: String? = null,
        daemonCommand: String? = null,
    ): DoctorReport {
        val map = probe.orEmpty().lineSequence()
            .map { it.trim() }
            .filter { it.isNotBlank() && it.contains(' ') }
            .associate { it.substringBefore(' ').trim() to it.substringAfter(' ', "").trim() }
        val answered = map.containsKey("boot") || map.containsKey("ext")

        val steps = mutableListOf<DoctorStep>()

        // 1. package installed
        steps += DoctorStep(
            id = RUNG_INSTALLED,
            title = "Termux installed",
            status = if (installed) DoctorStatus.OK else DoctorStatus.FAIL,
            detail = if (installed) "com.termux present" else "package not found",
            fix = "Install Termux from F-Droid (not Play).",
            fixKind = FixKind.OPEN_FDROID,
            command = FDROID_URL,
        )
        if (!installed) return DoctorReport(steps)

        // 2. RUN_COMMAND permission
        steps += if (permissionGranted) {
            DoctorStep(RUNG_PERMISSION, "RUN_COMMAND permission", DoctorStatus.OK, "com.termux.permission.RUN_COMMAND granted")
        } else {
            DoctorStep(
                id = RUNG_PERMISSION,
                title = "RUN_COMMAND permission",
                status = DoctorStatus.FAIL,
                detail = "permission denied — Termux will refuse every command",
                fix = "Grant the permission, then re-check.",
                fixKind = FixKind.REQUEST_PERMISSION,
            )
        }

        // transport: which carrier is actually reaching Termux, and what to do if none
        steps += transportStep(transport, daemonCommand)

        // 3. bootstrapped
        steps += when {
            map["boot"] == "ok" -> DoctorStep(RUNG_BOOT, "bootstrapped", DoctorStatus.OK, "bash at $PREFIX/bin/bash")
            map["boot"] == "missing" -> DoctorStep(
                RUNG_BOOT, "bootstrapped", DoctorStatus.FAIL, "bash not found — first launch not done",
                "Open Termux once to bootstrap.", FixKind.OPEN_TERMUX,
            )
            !answered -> blocked("boot", "bootstrapped", permissionGranted, hasWorkspace)
            else -> DoctorStep(RUNG_BOOT, "bootstrapped", DoctorStatus.UNKNOWN, "no answer")
        }

        // 4. external apps allowed
        steps += when {
            map["ext"] == "ok" -> DoctorStep(RUNG_EXT, "external apps allowed", DoctorStatus.OK, "allow-external-apps=true")
            map["ext"] == "blocked" -> DoctorStep(
                id = RUNG_EXT,
                title = "external apps allowed",
                status = DoctorStatus.FAIL,
                detail = "allow-external-apps not set — the app can't run commands in Termux",
                fix = ALLOW_EXTERNAL_LINE,
                fixKind = FixKind.OPEN_TERMUX,
                command = ALLOW_EXTERNAL_LINE,
            )
            !answered -> blocked("ext", "external apps allowed", permissionGranted, hasWorkspace)
            else -> DoctorStep(RUNG_EXT, "external apps allowed", DoctorStatus.UNKNOWN, "no answer")
        }

        // 5. toolchain
        if (answered) {
            val missing = listOf("node", "tmux", "git", "pi").filter { map[it] == null || map[it] == "missing" }
            steps += if (missing.isEmpty()) {
                DoctorStep(RUNG_TOOLCHAIN, "toolchain (node · tmux · git · pi)", DoctorStatus.OK, "all present")
            } else {
                DoctorStep(
                    id = RUNG_TOOLCHAIN,
                    title = "toolchain (node · tmux · git · pi)",
                    status = DoctorStatus.FAIL,
                    detail = "missing: ${missing.joinToString(", ")}",
                    fix = INSTALL_TOOLCHAIN_CMD,
                    fixKind = FixKind.SELF_FIX,
                    command = INSTALL_TOOLCHAIN_CMD,
                )
            }
        } else {
            steps += blocked("toolchain", "toolchain (node · tmux · git · pi)", permissionGranted, hasWorkspace)
        }

        // 6. pi starts
        steps += when {
            !answered -> blocked("pi", "pi starts", permissionGranted, hasWorkspace)
            map["pi"] != "present" -> DoctorStep(RUNG_PI, "pi starts", DoctorStatus.FAIL, "pi missing", INSTALL_TOOLCHAIN_CMD, FixKind.SELF_FIX, INSTALL_TOOLCHAIN_CMD)
            map["piver"] == "broken" -> DoctorStep(RUNG_PI, "pi starts", DoctorStatus.FAIL, "pi is present but won't run", INSTALL_TOOLCHAIN_CMD, FixKind.SELF_FIX, INSTALL_TOOLCHAIN_CMD)
            map["piver"]?.startsWith("ok") == true -> DoctorStep(RUNG_PI, "pi starts", DoctorStatus.OK, map["piver"]!!.removePrefix("ok").trim())
            else -> DoctorStep(RUNG_PI, "pi starts", DoctorStatus.UNKNOWN, "couldn't check", INSTALL_TOOLCHAIN_CMD, FixKind.SELF_FIX, INSTALL_TOOLCHAIN_CMD)
        }

        // 7. storage access to the workspace tree (the on-device agent needs it)
        steps += when {
            !answered -> blocked("storage", "workspace write access", permissionGranted, hasWorkspace)
            map["storage"] == "ok" -> DoctorStep(RUNG_STORAGE, "workspace write access", DoctorStatus.OK, "Termux can write the project folder")
            map["storage"] == "blocked" -> DoctorStep(
                RUNG_STORAGE, "workspace write access", DoctorStatus.FAIL,
                "Termux can't write the project folder — the on-device agent needs this",
                "Grant Termux storage access, or pick a folder Termux can reach.", FixKind.OPEN_TERMUX,
            )
            map["storage"] == "nok" || !hasWorkspace -> DoctorStep(RUNG_STORAGE, "workspace write access", DoctorStatus.UNKNOWN, "no workspace folder picked")
            else -> DoctorStep(RUNG_STORAGE, "workspace write access", DoctorStatus.UNKNOWN, "couldn't check")
        }

        val note = when {
            !permissionGranted -> "RUN_COMMAND permission denied — grant it to run the agent."
            !hasWorkspace -> "Pick a workspace folder to run the on-device agent."
            !answered -> "No answer from Termux — open Termux once and allow external apps."
            else -> null
        }
        return DoctorReport(steps, note = note)
    }

    /**
     * The transport rung: a ROM that refuses to start Termux's service looks
     * exactly like a Termux that won't answer, so this names the carrier and,
     * when nothing is carrying commands, the one line that fixes it.
     */
    private fun transportStep(transport: String?, daemonCommand: String?): DoctorStep {
        val text = transport ?: "not checked yet"
        val working = transport != null && !transport.startsWith("off")
        if (working) return DoctorStep(RUNG_TRANSPORT, "transport", DoctorStatus.OK, text)
        return DoctorStep(
            id = RUNG_TRANSPORT,
            title = "transport",
            status = DoctorStatus.FAIL,
            detail = text,
            fix = daemonCommand?.let { "start the bridge in Termux: $it" }
                ?: "pick a workspace folder, then start the bridge in Termux",
            fixKind = if (daemonCommand != null) FixKind.OPEN_TERMUX else FixKind.NONE,
            command = daemonCommand,
        )
    }

    /** A rung the probe couldn't answer, with a reason that points at the fix. */
    private fun blocked(id: String, title: String, permissionGranted: Boolean, hasWorkspace: Boolean): DoctorStep = when {
        !permissionGranted -> DoctorStep(
            id, title, DoctorStatus.FAIL, "grant Termux's RUN_COMMAND permission first",
            "Grant the permission, then re-check.", FixKind.REQUEST_PERMISSION,
        )
        !hasWorkspace -> DoctorStep(id, title, DoctorStatus.UNKNOWN, "needs a workspace folder to check")
        else -> DoctorStep(
            id, title, DoctorStatus.FAIL, "no answer from Termux",
            ALLOW_EXTERNAL_LINE, FixKind.OPEN_TERMUX, ALLOW_EXTERNAL_LINE,
        )
    }

    fun openTermux(context: Context) {
        val intent = context.packageManager.getLaunchIntentForPackage(PACKAGE) ?: run {
            openFdroid(context)
            return
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }
    }

    fun openFdroid(context: Context) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://f-droid.org/en/packages/com.termux/"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }
    }
}
