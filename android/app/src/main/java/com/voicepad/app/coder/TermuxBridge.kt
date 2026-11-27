package com.voicepad.app.coder

import android.content.Context
import android.content.Intent

/**
 * Runs commands inside Termux, where node, git and the coding agents live.
 *
 * Termux only accepts commands from other apps when `allow-external-apps=true`
 * is set in its properties; there is no way to ask, so [run] just sends the
 * command and the caller watches for the job marker it produces.
 */
object TermuxBridge {

    const val PACKAGE = "com.termux"
    private const val PREFIX = "/data/data/com.termux/files/usr"
    private const val SERVICE = "com.termux.app.RunCommandService"
    private const val ACTION = "com.termux.RUN_COMMAND"

    fun installed(context: Context): Boolean =
        runCatching { context.packageManager.getPackageInfo(PACKAGE, 0) }.isSuccess

    /** Sends [script] to Termux's bash. Returns false when the intent can't be delivered at all. */
    fun run(context: Context, script: String, background: Boolean = true): Boolean {
        if (!installed(context)) return false
        val intent = Intent(ACTION).apply {
            setClassName(PACKAGE, SERVICE)
            putExtra("com.termux.RUN_COMMAND_PATH", "$PREFIX/bin/bash")
            putExtra("com.termux.RUN_COMMAND_ARGUMENTS", arrayOf("-lc", script))
            putExtra("com.termux.RUN_COMMAND_WORKDIR", "$PREFIX/../home")
            putExtra("com.termux.RUN_COMMAND_BACKGROUND", background)
            // 0: use the existing session if there is one, else start quietly.
            putExtra("com.termux.RUN_COMMAND_SESSION_ACTION", "0")
        }
        return runCatching { context.startService(intent) }.isSuccess
    }

    /** Where the agent's project lives inside Termux (never on /sdcard: no exec bit there). */
    fun homeProject(slug: String) = "\$HOME/voicepad-coder/${slug}"

    /** Copies the app's staged copy of a project into Termux's home. */
    fun scriptImport(shared: String, slug: String): String = """
        set -e
        H="${homeProject(slug)}"
        rm -rf "${'$'}H"
        mkdir -p "${'$'}H"
        cp -a "$shared/${WorkspacePaths.staging(slug)}/." "${'$'}H/"
    """.trimIndent()

    /**
     * Runs the agent in the project and writes the log and a fresh tarball
     * back to the shared folder, so the app can show progress and build it.
     */
    fun scriptVibe(
        shared: String,
        slug: String,
        job: String,
        settings: AgentSettings,
        apiKey: String,
        prompt: String,
    ): String {
        val keyEnv = settings.provider.keyEnv
        val baseUrl = settings.baseUrl.trim()
        val command = when (settings.kind) {
            AgentKind.PI -> buildString {
                // JSONL, so the app can show what the agent is doing while it works.
                append("pi --mode json")
                if (settings.provider != Provider.LOCAL) append(" --provider ${settings.provider.piName}")
                if (settings.model.isNotBlank()) append(" --model ${shellQuote(settings.model)}")
                if (settings.extraArgs.isNotBlank()) append(" ").append(settings.extraArgs)
            }
            AgentKind.CLAUDE_CODE -> "claude -p --output-format stream-json --verbose --permission-mode acceptEdits" +
                (settings.extraArgs.takeIf { it.isNotBlank() }?.let { " $it" }.orEmpty())
            AgentKind.CUSTOM -> settings.extraArgs.ifBlank { "pi --mode json" }
        }
        val env = buildString {
            append("export $keyEnv=${shellQuote(apiKey)}\n")
            if (baseUrl.isNotEmpty()) append("export OPENAI_BASE_URL=${shellQuote(baseUrl)}\n")
            append("export PATH=$PREFIX/bin:\$PATH\n")
        }
        val jobFile = "$shared/${WorkspacePaths.job(slug, job)}"
        val logFile = "$shared/${WorkspacePaths.log(slug)}"
        val jsonFile = "$shared/${WorkspacePaths.jsonl(slug)}"
        val pidFile = "$shared/${WorkspacePaths.pid(slug)}"
        return """
            H="${homeProject(slug)}"
            J="$jobFile"
            L="$logFile"
            echo running > "${'$'}J"
            if [ ! -d "${'$'}H" ]; then echo no-project > "${'$'}J"; exit 1; fi
            cd "${'$'}H" || { echo failed > "${'$'}J"; exit 1; }
            $env
            echo "== ${'$'}(date '+%H:%M:%S') ${settings.kind.label} · ${settings.provider.label}/${settings.model}" >> "${'$'}L"
            echo "" > "$jsonFile"
            $command ${shellQuote(prompt)} >> "$jsonFile" 2>>"${'$'}L" &
            AGENT=${'$'}!
            echo "${'$'}AGENT" > "$pidFile"
            wait "${'$'}AGENT"
            CODE=${'$'}?
            echo "== exit ${'$'}CODE" >> "${'$'}L"
            rm -f "$pidFile"
            tar czf "$shared/${WorkspacePaths.export(slug)}" -C "${'$'}H" . 2>>"${'$'}L"
            echo done > "${'$'}J"
        """.trimIndent()
    }

    /** Tars the project into the shared folder without running the agent. */
    fun scriptExport(shared: String, slug: String, job: String): String {
        val home = homeProject(slug)
        return """
            J="$shared/${WorkspacePaths.job(slug, job)}"
            echo running > "${'$'}J"
            if [ ! -d "$home" ]; then echo no-project > "${'$'}J"; exit 1; fi
            tar czf "$shared/${WorkspacePaths.export(slug)}" -C "$home" . 2>&1 | tee -a "$shared/${WorkspacePaths.log(slug)}"
            echo done > "${'$'}J"
        """.trimIndent()
    }

    /** Stops the agent of [slug] and anything it started. */
    fun scriptHalt(shared: String, slug: String): String {
        val pidFile = "$shared/${WorkspacePaths.pid(slug)}"
        return """
            PID=${'$'}(cat "$pidFile" 2>/dev/null)
            if [ -n "${'$'}PID" ]; then
              pkill -TERM -P "${'$'}PID" 2>/dev/null
              kill -TERM "${'$'}PID" 2>/dev/null
            fi
            pkill -TERM -f 'bundle/cli.js' 2>/dev/null
            pkill -TERM -f 'claude-code' 2>/dev/null
            echo halted > "$shared/${WorkspacePaths.job(slug, "halt")}"
            echo halted
        """.trimIndent()
    }

    /** What the setup screen reports: node, the agent, git. */
    fun scriptDoctor(): String = """
        export PATH=$PREFIX/bin:${'$'}PATH
        echo "node ${'$'}(node --version 2>/dev/null || echo missing)"
        echo "pi ${'$'}(pi --version 2>/dev/null || echo missing)"
        echo "claude ${'$'}(claude --version 2>/dev/null || echo missing)"
        echo "git ${'$'}(git --version 2>/dev/null || echo missing)"
    """.trimIndent()

    /** The command that sets Termux up, for the clipboard when the intent is blocked. */
    fun setupHint(): String =
        "mkdir -p ~/.termux && grep -q '^allow-external-apps=true' ~/.termux/termux.properties || " +
            "echo 'allow-external-apps=true' >> ~/.termux/termux.properties; termux-reload-settings"
}
