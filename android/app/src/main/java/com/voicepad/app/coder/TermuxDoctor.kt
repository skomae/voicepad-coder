package com.voicepad.app.coder

import android.content.Context
import android.content.Intent
import android.net.Uri

/**
 * A self-diagnosing Termux doctor, ordered as a ladder where each rung needs
 * the one before it:
 *
 *   1. package installed  — pure Android, no Termux needed.
 *   2. bootstrapped       — `$PREFIX/bin/bash` exists (first launch done).
 *   3. external apps      — `allow-external-apps=true` in termux.properties.
 *   4. toolchain          — node / tmux / git / pi present.
 *   5. pi starts          — `pi --version` runs.
 *
 * Chicken-and-egg: RUN_COMMAND only works once Termux is bootstrapped *and*
 * `allow-external-apps=true` is set. Until then the app cannot run a single
 * command inside Termux, so rungs 2 and 3 can only be fixed by the user (open
 * Termux once, run one line) — the app never pretends otherwise. Rungs 4 and 5
 * are fixable from the app once RUN_COMMAND works.
 */
enum class DoctorStatus { OK, FAIL, UNKNOWN, CHECKING }

enum class FixKind { SELF_FIX, OPEN_TERMUX, OPEN_FDROID, NONE }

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
     * The probe script, run through the RUN_COMMAND result receiver: it echoes
     * one `key value` line per check to stdout, which the app reads directly —
     * no write through shared storage (the com.termux uid may not be able to
     * reach the SAF tree). The storage rung is separate, because the agent needs
     * write access to the project folder regardless of RUN_COMMAND.
     */
    fun probeScript(workspace: String?): String {
        val storage = if (workspace != null) {
            "if touch ${shellQuote("$workspace/.vpc-write-test")} 2>/dev/null; then echo \"storage ok\"; rm -f ${shellQuote("$workspace/.vpc-write-test")}; else echo \"storage blocked\"; fi"
        } else {
            "echo \"storage nok\""
        }
        val body = """
            export PATH=$PREFIX/bin:${'$'}PATH
            $PI_RESOLVER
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
        // Echo to stdout (read through the result receiver) AND, when there is a
        // workspace, tee the same lines to a file the app can read via SAF. The
        // file is a fallback for Termux builds whose result receiver never fires;
        // the storage rung above still reports whether Termux can write the tree.
        return if (workspace != null) {
            "{\n$body\n} | tee ${shellQuote("$workspace/${WorkspacePaths.LOGS}/doctor.txt")}"
        } else {
            body
        }
    }

    /** The toolchain install; stdout/stderr are read back through the result receiver. */
    fun installScript(): String = """
        export PATH=$PREFIX/bin:${'$'}PATH
        $INSTALL_TOOLCHAIN_CMD
    """.trimIndent()

    /** Parses the probe file into the ordered ladder. */
    fun parse(lines: String, installed: Boolean): DoctorReport {
        val map = lines.lineSequence()
            .map { it.trim() }
            .filter { it.isNotBlank() && it.contains(' ') }
            .associate { it.substringBefore(' ').trim() to it.substringAfter(' ', "").trim() }

        val steps = mutableListOf<DoctorStep>()

        // 1. package installed
        steps += DoctorStep(
            id = "installed",
            title = "Termux installed",
            status = if (installed) DoctorStatus.OK else DoctorStatus.FAIL,
            detail = if (installed) "com.termux present" else "package not found",
            fix = "Install Termux from F-Droid (not Play).",
            fixKind = FixKind.OPEN_FDROID,
            command = FDROID_URL,
        )
        if (!installed) return DoctorReport(steps)

        // 2. bootstrapped
        steps += when (map["boot"]) {
            "ok" -> DoctorStep("boot", "bootstrapped", DoctorStatus.OK, "bash at $PREFIX/bin/bash")
            "missing" -> DoctorStep(
                "boot", "bootstrapped", DoctorStatus.FAIL, "bash not found — first launch not done",
                "Open Termux once to bootstrap.", FixKind.OPEN_TERMUX,
            )
            else -> DoctorStep(
                "boot", "bootstrapped", DoctorStatus.UNKNOWN, "couldn't reach Termux to check",
                "Open Termux once, then allow external apps.", FixKind.OPEN_TERMUX,
            )
        }

        // 3. external apps allowed
        steps += when (map["ext"]) {
            "ok" -> DoctorStep("ext", "external apps allowed", DoctorStatus.OK, "allow-external-apps=true")
            "blocked" -> DoctorStep(
                id = "ext",
                title = "external apps allowed",
                status = DoctorStatus.FAIL,
                detail = "allow-external-apps not set — the app can't run commands in Termux",
                fix = ALLOW_EXTERNAL_LINE,
                fixKind = FixKind.OPEN_TERMUX,
                command = ALLOW_EXTERNAL_LINE,
            )
            else -> DoctorStep(
                id = "ext",
                title = "external apps allowed",
                status = DoctorStatus.UNKNOWN,
                detail = "couldn't reach Termux to check",
                fix = ALLOW_EXTERNAL_LINE,
                fixKind = FixKind.OPEN_TERMUX,
                command = ALLOW_EXTERNAL_LINE,
            )
        }

        // If the channel isn't proven, the deeper checks can't run at all.
        if (map["boot"] != "ok") {
            steps += DoctorStep("toolchain", "toolchain (node · tmux · git · pi)", DoctorStatus.UNKNOWN, "needs a working RUN_COMMAND path")
            steps += DoctorStep("pi", "pi starts", DoctorStatus.UNKNOWN, "needs a working RUN_COMMAND path")
            steps += DoctorStep("storage", "workspace write access", DoctorStatus.UNKNOWN, "needs a working RUN_COMMAND path")
            return DoctorReport(steps)
        }

        // 4. toolchain
        val missing = mutableListOf<String>()
        for (tool in listOf("node", "tmux", "git", "pi")) {
            val v = map[tool]
            if (v == null || v == "missing") missing += tool
        }
        steps += if (missing.isEmpty()) {
            DoctorStep("toolchain", "toolchain (node · tmux · git · pi)", DoctorStatus.OK, "all present")
        } else {
            DoctorStep(
                id = "toolchain",
                title = "toolchain (node · tmux · git · pi)",
                status = DoctorStatus.FAIL,
                detail = "missing: ${missing.joinToString(", ")}",
                fix = INSTALL_TOOLCHAIN_CMD,
                fixKind = FixKind.SELF_FIX,
                command = INSTALL_TOOLCHAIN_CMD,
            )
        }

        // 5. pi starts
        val piPresent = map["pi"] == "present"
        val piver = map["piver"]
        steps += when {
            !piPresent -> DoctorStep("pi", "pi starts", DoctorStatus.FAIL, "pi missing", INSTALL_TOOLCHAIN_CMD, FixKind.SELF_FIX, INSTALL_TOOLCHAIN_CMD)
            piver == "broken" -> DoctorStep("pi", "pi starts", DoctorStatus.FAIL, "pi is present but won't run", INSTALL_TOOLCHAIN_CMD, FixKind.SELF_FIX, INSTALL_TOOLCHAIN_CMD)
            piver?.startsWith("ok") == true -> DoctorStep("pi", "pi starts", DoctorStatus.OK, piver.removePrefix("ok").trim())
            else -> DoctorStep("pi", "pi starts", DoctorStatus.UNKNOWN, "couldn't check", INSTALL_TOOLCHAIN_CMD, FixKind.SELF_FIX, INSTALL_TOOLCHAIN_CMD)
        }

        // 6. storage access to the workspace tree (the on-device agent needs it)
        steps += when (map["storage"]) {
            "ok" -> DoctorStep("storage", "workspace write access", DoctorStatus.OK, "Termux can write the project folder")
            "blocked" -> DoctorStep(
                "storage", "workspace write access", DoctorStatus.FAIL,
                "Termux can't write the project folder — the on-device agent needs this",
                "Grant Termux storage access, or pick a folder Termux can reach.", FixKind.OPEN_TERMUX,
            )
            "nok" -> DoctorStep("storage", "workspace write access", DoctorStatus.UNKNOWN, "no workspace folder picked")
            else -> DoctorStep("storage", "workspace write access", DoctorStatus.UNKNOWN, "couldn't check")
        }

        return DoctorReport(steps)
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
