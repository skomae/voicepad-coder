package com.voicepad.app.coder

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import com.voicepad.app.AppLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * Runs commands inside Termux, where node, git and the coding agents live.
 *
 * Termux only accepts commands from other apps when `allow-external-apps=true`
 * is set in its properties; there is no way to ask, so [run] just sends the
 * command and the caller watches the job marker it produces.
 *
 * pi is driven as a **long-lived RPC session inside tmux**: the app appends one
 * JSON record per line to `cmd.jsonl`, `tail -f` feeds that to `pi --mode rpc`,
 * and `tee` copies pi's JSONL answers into `events.jsonl`, which the app polls.
 * The tmux pane shows the same stream, so the user can attach from Termux and
 * watch — or steer — while the agent works. See [attachCommand].
 */
object TermuxBridge {

    const val PACKAGE = "com.termux"
    private const val PREFIX = "/data/data/com.termux/files/usr"
    private const val SERVICE = "com.termux.app.RunCommandService"
    private const val ACTION = "com.termux.RUN_COMMAND"
    const val RUN_COMMAND_PERMISSION = "com.termux.permission.RUN_COMMAND"
    private const val RESULT_ACTION = "com.voicepad.coder.action.TERMUX_RESULT"
    private const val RESULT_REQUEST_CODE = 6413

    /** Folder (inside the shared workspace) holding one session dir per project. */
    const val SESSIONS = "sessions"

    private val json = Json { encodeDefaults = false }

    /** Shell function that names the pi CLI in a way the Termux shell can actually exec.
     *  Emitted into every agent script, after PATH is exported. */
    private val PI_RESOLVER = """
        pi_cmd() {
          p="$PREFIX/bin/pi"
          if [ -L "${'$'}p" ]; then printf 'node %s' "${'$'}(readlink -f "${'$'}p")"
          elif [ -x "${'$'}p" ]; then printf '%s' "${'$'}p"
          else printf 'pi'; fi
        }
    """.trimIndent()

    fun installed(context: Context): Boolean =
        runCatching { context.packageManager.getPackageInfo(PACKAGE, 0) }.isSuccess

    /** Jobs are awaited off the caller's thread (see [runWithResult]). */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * Sends [script] to Termux's bash through whichever carrier is working:
     * the RUN_COMMAND intent, or the job queue the Termux daemon polls. Returns
     * false when neither took it — a true return means the script *left*, not
     * that Termux ran it (that is what [probeIntent] and the doctor are for).
     */
    fun run(context: Context, script: String, background: Boolean = true): Boolean {
        if (!installed(context)) {
            AppLog.w("termux", "not installed — command dropped (${script.length} chars)")
            return false
        }
        return when (TermuxTransport.evaluate()) {
            Carrying.QUEUE -> enqueue(script, "run")
            Carrying.INTENT -> sendIntent(context, script, background, null)
            Carrying.NONE -> {
                AppLog.w("termux", "no transport (${TermuxTransport.describe()}) — ${script.length} chars dropped")
                false
            }
        }
    }

    /** Drops [script] in the queue for `vpc-daemon.sh`. */
    private fun enqueue(script: String, tag: String): Boolean {
        val workspace = TermuxTransport.workspace()
        if (workspace == null) {
            AppLog.w("termux", "no workspace — job dropped (${script.length} chars)")
            return false
        }
        val id = JobQueue(workspace).enqueue(script, tag)
        if (id == null) {
            AppLog.w("termux", "the workspace refused the job (${script.length} chars)")
            return false
        }
        AppLog.i("termux", "job $id ($tag) queued · ${script.length} chars")
        return true
    }

    /** The RUN_COMMAND intent itself. [pending] is only set for [runWithResult]. */
    private fun sendIntent(
        context: Context,
        script: String,
        background: Boolean,
        pending: PendingIntent?,
    ): Boolean {
        val intent = Intent(ACTION).apply {
            setClassName(PACKAGE, SERVICE)
            putExtra("com.termux.RUN_COMMAND_PATH", "$PREFIX/bin/bash")
            putExtra("com.termux.RUN_COMMAND_ARGUMENTS", arrayOf("-lc", script))
            putExtra("com.termux.RUN_COMMAND_WORKDIR", "$PREFIX/../home")
            putExtra("com.termux.RUN_COMMAND_BACKGROUND", background)
            // 0: use the existing session if there is one, else start quietly.
            putExtra("com.termux.RUN_COMMAND_SESSION_ACTION", if (background) "0" else "1")
            if (pending != null) putExtra("com.termux.RUN_COMMAND_RESULT_RECEIVER", pending)
        }
        val sent = runCatching { context.startService(intent) }.isSuccess
        if (!sent) AppLog.w("termux", "Termux refused the command (${script.length} chars) — allow-external-apps?")
        return sent
    }

    /**
     * Runs [script] in the foreground and delivers its stdout, stderr and exit
     * code to [onResult] (on the main thread). On the intent carrier that is
     * Termux's RUN_COMMAND result receiver; on the queue carrier the daemon's
     * answer files are awaited on a background thread.
     */
    fun runWithResult(
        context: Context,
        script: String,
        onResult: (stdout: String, stderr: String, exitCode: Int) -> Unit,
    ): Boolean {
        if (!installed(context)) {
            AppLog.w("termux", "not installed — result command dropped (${script.length} chars)")
            return false
        }
        when (TermuxTransport.evaluate()) {
            Carrying.QUEUE -> {
                val workspace = TermuxTransport.workspace() ?: return false
                val queue = JobQueue(workspace)
                val id = queue.enqueue(script, "probe") ?: return false
                AppLog.i("termux", "probe $id queued · ${script.length} chars")
                scope.launch {
                    val outcome = queue.await(id)
                    val deliver = { onResult(outcome?.stdout.orEmpty(), outcome?.stderr.orEmpty(), outcome?.exit ?: -1) }
                    Handler(Looper.getMainLooper()).post(deliver)
                }
            }
            Carrying.NONE -> {
                AppLog.w("termux", "no transport (${TermuxTransport.describe()}) — probe dropped")
                return false
            }
            Carrying.INTENT -> {
                TermuxResultBus.listener = onResult
                // Explicit component: a mutable PendingIntent with an implicit intent is
                // refused outright from targetSdk 34 (API 34+), which killed the probe
                // before it was ever sent.
                val resultIntent = Intent(context, TermuxResultReceiver::class.java).setAction(RESULT_ACTION)
                val pending = PendingIntent.getBroadcast(
                    context,
                    RESULT_REQUEST_CODE,
                    resultIntent,
                    // Mutable: Termux fills the stdout/stderr/exit extras via send(intent).
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
                )
                return sendIntent(context, script, background = false, pending = pending)
            }
        }
        return true
    }

    /**
     * The one honest test of the intent carrier: ask Termux to write a nonce into
     * the shared folder and see whether it arrives. `startService` succeeding
     * proves nothing — a ROM can drop the start silently.
     */
    suspend fun probeIntent(context: Context, workspace: Workspace, timeoutMs: Long = 3_000): Boolean {
        val shared = workspace.realPath ?: return false
        val nonce = "vpc-" + System.currentTimeMillis().toString(36)
        val rel = "${WorkspacePaths.LOGS}/intent-probe.txt"
        workspace.delete(rel)
        val script = "printf '%s' ${shellQuote(nonce)} > ${shellQuote("$shared/$rel")}; sync"
        if (!sendIntent(context, script, background = true, pending = null)) return false
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (workspace.readText(rel)?.trim() == nonce) return true
            delay(150)
        }
        return false
    }

    /** base64 for the tmux pane launcher: the pipeline must survive any login shell. */
    private fun pipelineB64(pipeline: String): String =
        java.util.Base64.getEncoder().encodeToString(pipeline.toByteArray())

    /** Where the agent's project lives inside Termux (never on /sdcard: no exec bit there). */
    fun homeProject(slug: String) = "\$HOME/voicepad-coder/${slug}"

    /**
     * The same folder as an absolute path. The pi command line is expanded by
     * tmux's own shell, where `$HOME` is not the variable the outer script set,
     * so the system-prompt path has to be literal.
     */
    fun homeProjectPath(slug: String) = "/data/data/com.termux/files/home/voicepad-coder/$slug"

    /** Absolute path of the project's direction file inside Termux. */
    fun directionFile(slug: String) = "${homeProjectPath(slug)}/${Direction.PATH}"

    // region Session layout

    /** The tmux session name; one live pi per project. */
    fun tmuxSession(slug: String) = "vpc-$slug"

    /** Workspace-relative dir holding this project's command channel, events and stderr. */
    fun sessionDir(slug: String) = "$SESSIONS/$slug"

    fun sessionCmd(slug: String) = "${sessionDir(slug)}/cmd.jsonl"

    fun sessionEvents(slug: String) = "${sessionDir(slug)}/events.jsonl"

    fun sessionErr(slug: String) = "${sessionDir(slug)}/err.log"

    /** Touched by the pipeline once `tail -f` is attached, so the app knows a send will land. */
    fun sessionReady(slug: String) = "${sessionDir(slug)}/ready"

    /**
     * What the user types in Termux to watch (and steer) this project's agent.
     * PATH first, because a RUN_COMMAND shell and a fresh Termux shell differ.
     */
    fun attachCommand(slug: String): String =
        "export PATH=$PREFIX/bin:\$PATH; tmux attach -t ${tmuxSession(slug)}"

    // endregion

    /** Copies the app's staged copy of a project into Termux's home. */
    fun scriptImport(shared: String, slug: String): String = """
        set -e
        H="${homeProject(slug)}"
        rm -rf "${'$'}H"
        mkdir -p "${'$'}H"
        cp -a "$shared/${WorkspacePaths.staging(slug)}/." "${'$'}H/"
    """.trimIndent()

    /**
     * [scriptImport], but only when no session is running: a live pi has the
     * project as its working directory, and replacing it underfoot would pull
     * the ground out from under the agent mid-run.
     */
    fun scriptImportIdle(shared: String, slug: String): String = """
        export PATH=$PREFIX/bin:${'$'}PATH
        TMUX_TMPDIR=$PREFIX/var/run; export TMUX_TMPDIR
        if command -v tmux >/dev/null 2>&1 && tmux has-session -t "${tmuxSession(slug)}" 2>/dev/null; then
          echo session-alive
          exit 0
        fi
        H="${homeProject(slug)}"
        rm -rf "${'$'}H"
        mkdir -p "${'$'}H"
        cp -a "$shared/${WorkspacePaths.staging(slug)}/." "${'$'}H/"
    """.trimIndent()

    // region Session transport

    /**
     * Starts pi's RPC loop inside tmux, or leaves a running one alone.
     *
     * `tail -n 0 -f cmd.jsonl` keeps stdin open (a closed stdin would end RPC)
     * and replays nothing from earlier runs; the `( : > ready; cat )` stage
     * marks the moment the channel is attached and then passes bytes through;
     * `tee -a events.jsonl` gives the app a file to poll while the pane shows
     * the same stream to a human. stderr goes to err.log, never into the JSONL.
     */
    fun scriptSessionStart(shared: String, slug: String, settings: AgentSettings, apiKey: String): String =
        sessionStart(shared, slug, settings, apiKey, killFirst = false)

    /** Same, but ends whatever loop is running first: a clean context for a fresh start. */
    fun scriptSessionRestart(shared: String, slug: String, settings: AgentSettings, apiKey: String): String =
        sessionStart(shared, slug, settings, apiKey, killFirst = true)

    private fun sessionStart(
        shared: String,
        slug: String,
        settings: AgentSettings,
        apiKey: String,
        killFirst: Boolean,
    ): String {
        val dir = "$shared/${sessionDir(slug)}"
        val name = tmuxSession(slug)
        val pipeline = "tail -n 0 -f ${shellQuote("$dir/cmd.jsonl")} | " +
            "( : > ${shellQuote("$dir/ready")}; cat ) | " +
            "\$PI ${rpcArgs(settings, directionFile(slug))} 2>>${shellQuote("$dir/err.log")} | " +
            "tee -a ${shellQuote("$dir/events.jsonl")}"
        val kill = if (killFirst) "tmux kill-session -t \"\$N\" 2>/dev/null" else ":"
        val keyEnv = settings.provider.keyEnv
        val boot = "boot-${newId()}"
        val bootRecord = line("id" to boot, "type" to "get_state")
        val env = buildString {
            append("export $keyEnv=${shellQuote(apiKey)}\n")
            append("export PATH=$PREFIX/bin:\$PATH")
        }
        val vpcInstall = vpcScript()
        return """
            $env
            $PI_RESOLVER
            $vpcInstall
            D="$dir"
            C="$dir/cmd.jsonl"
            E="$dir/events.jsonl"
            X="$dir/err.log"
            R="$dir/ready"
            N="$name"
            H="${homeProject(slug)}"
            TMUX_TMPDIR=$PREFIX/var/run; export TMUX_TMPDIR
            mkdir -p "${'$'}TMUX_TMPDIR" "${'$'}D"
            if [ ! -d "${'$'}H" ]; then echo no-project; exit 1; fi
            # The direction is the session's system-prompt appendix: refresh it
            # from the app's copy (a restart picks up an edited direction) and
            # never leave the flag pointing at a missing file.
            mkdir -p "${'$'}H/docs"
            if [ -f "$shared/${WorkspacePaths.staging(slug)}/${Direction.PATH}" ]; then
              cp "$shared/${WorkspacePaths.staging(slug)}/${Direction.PATH}" "${'$'}H/${Direction.PATH}"
            fi
            [ -f "${'$'}H/${Direction.PATH}" ] || : > "${'$'}H/${Direction.PATH}"
            # Prepend the vpc phone-control tool list to the system-prompt appendix.
            { printf '%s\n\n' ${shellQuote(vpcToolList())}; cat "${'$'}H/${Direction.PATH}"; } > "${'$'}H/.direction.vpc"
            mv "${'$'}H/.direction.vpc" "${'$'}H/${Direction.PATH}"
            $kill
            if tmux has-session -t "${'$'}N" 2>/dev/null; then echo running; exit 0; fi
            [ -f "${'$'}C" ] || : > "${'$'}C"
            : > "${'$'}E"
            : > "${'$'}X"
            rm -f "${'$'}R"
            PI=${'$'}(pi_cmd)
            # The pane's bash is a fresh shell: it sees only exported names.
            export D C E X R N H PI
            echo "== ${'$'}(date '+%H:%M:%S') pi · ${settings.provider.label}/${settings.model} · rpc in tmux ${'$'}N" >> ${shellQuote("$shared/${WorkspacePaths.log(slug)}")}
            # tmux runs a pane's command string with its `default-shell`, which
            # inherits the user's login shell. With fish or zsh there the bash
            # pipeline above is a syntax error: the pane dies instantly, no
            # `ready`, no events, exit 1, nothing printed. Pin bash on our own
            # server — set-option needs a live server, so a keeper holds it for
            # the length of this script and is dropped once the real pane exists.
            tmux has-session -t vpc-keepalive 2>/dev/null || tmux new-session -d -s vpc-keepalive "sleep 60"
            tmux set-option -g default-shell "$PREFIX/bin/bash" 2>/dev/null
            tmux new-session -d -s "${'$'}N" -c "${'$'}H" "${pipeline}"
            tmux kill-session -t vpc-keepalive 2>/dev/null
            $WAIT_FN
            # `tail -f` opens the file at EOF, so a record written before it is
            # attached is lost. Prove the channel with a throwaway get_state
            # before reporting success; it is idempotent, so retries are free.
            t=0
            OK=0
            while [ ${'$'}t -lt 12 ]; do
              t=$((t+1))
              printf '%s\n' ${shellQuote(bootRecord)} >> "${'$'}C"
              if vpc_wait ${shellQuote("\"id\":\"$boot\"")} 3; then OK=1; break; fi
            done
            if [ ${'$'}OK -ne 1 ]; then echo no-channel; exit 1; fi
            sync
            echo started
        """.trimIndent()
    }

    /**
     * `pi --mode rpc` plus the provider and model the settings name, and the
     * project's direction as a system-prompt appendix: pi reads the file at
     * start, so every turn of this session carries it.
     */
    private fun rpcArgs(settings: AgentSettings, direction: String? = null): String = buildString {
        append("--mode rpc --no-session")
        if (settings.provider != Provider.LOCAL) append(" --provider ${settings.provider.piName}")
        if (settings.model.isNotBlank()) append(" --model ${shellQuote(settings.model)}")
        if (!direction.isNullOrBlank()) append(" --append-system-prompt ${shellQuote(direction)}")
        if (settings.extraArgs.isNotBlank()) append(" ").append(settings.extraArgs)
    }

    /** Shell function: does `events.jsonl` already contain `$1`? `$2` bounds the wait (ticks of 250 ms). */
    private val WAIT_FN = """
        vpc_wait() {
          n=${'$'}{2:-40}
          i=0
          while [ ${'$'}i -lt ${'$'}n ]; do
            if grep -q -- "${'$'}1" "${'$'}E" 2>/dev/null; then return 0; fi
            sleep 0.25
            i=$((i+1))
          done
          return 1
        }
    """.trimIndent()

    /**
     * Waits until the session answers a `get_state` probe, then appends
     * [record]. The probe is idempotent, so it can be retried; the record is
     * written only once the channel is proven, and then exactly once — a
     * retried prompt would run the agent twice.
     *
     * [jobFile] receives a plain word when the send couldn't happen
     * ("no-channel", "no-project"), so the app reports why instead of timing out.
     */
    private fun send(
        shared: String,
        slug: String,
        record: String,
        jobFile: String?,
        images: List<String>,
        probe: String,
    ): String {
        val dir = "$shared/${sessionDir(slug)}"
        val cmd = "$dir/cmd.jsonl"
        val err = "$dir/err.log"
        val probeRecord = line("id" to probe, "type" to "get_state")
        val guard = if (jobFile != null) """
            J="$jobFile"
            if [ ! -d "${'$'}H" ]; then echo no-project > "${'$'}J"; sync; exit 1; fi
        """.trimIndent() else ""
        val channel = if (jobFile != null) {
            "if [ \$OK -ne 1 ]; then echo no-channel > \"\$J\"; sync; exit 1; fi"
        } else {
            "if [ \$OK -ne 1 ]; then echo \"no-channel\" >> ${shellQuote(err)}; exit 1; fi"
        }
        return """
            export PATH=$PREFIX/bin:${'$'}PATH
            D="$dir"
            C="$cmd"
            E="$dir/events.jsonl"
            X="$err"
            H="${homeProject(slug)}"
            mkdir -p "${'$'}D"
            : >> "${'$'}E"
            $guard
            $WAIT_FN
            t=0
            OK=0
            while [ ${'$'}t -lt 6 ]; do
              t=$((t+1))
              printf '%s\n' ${shellQuote(probeRecord)} >> "${'$'}C"
              if vpc_wait ${shellQuote("\"id\":\"$probe\"")} 8; then OK=1; break; fi
            done
            $channel
            ${appendRecord(record, cmd, images, err)}
        """.trimIndent()
    }

    /** One `>>` append, with any PNGs read and base64'd in Termux and spliced in. */
    private fun appendRecord(record: String, target: String, images: List<String>, err: String): String =
        buildString {
            appendLine("LINE=${shellQuote(record)}")
            images.forEachIndexed { i, path ->
                appendLine("IMG_$i=${shellQuote(path)}")
                appendLine("if [ -s \"\$IMG_$i\" ]; then B64_$i=${'$'}(base64 -w0 \"\$IMG_$i\" | tr -d '\\r\\n'); else B64_$i=; echo \"missing image \$IMG_$i\" >> ${shellQuote(err)}; fi")
                appendLine("LINE=${'$'}{LINE/__VPCIMG${i}__/${'$'}{B64_$i}}")
            }
            append("printf '%s\\n' \"${'$'}LINE\" >> ${shellQuote(target)}")
        }

    /**
     * New task: one `prompt` record (with any screenshots as images).
     * [id] is echoed back in the response, so the app can tell which run it was.
     */
    fun scriptPrompt(
        shared: String,
        slug: String,
        job: String,
        message: String,
        images: List<String> = emptyList(),
        id: String = newId(),
    ): String {
        val jobFile = "$shared/${WorkspacePaths.job(slug, job)}"
        val record = promptLike("prompt", id, message, images)
        return send(shared, slug, record, jobFile, images, probe = "$id-probe")
    }

    /** Steering while a run is on: queued for the next turn, not an interruption. */
    fun scriptSteer(
        shared: String,
        slug: String,
        message: String,
        images: List<String> = emptyList(),
        id: String = newId(),
    ): String = send(shared, slug, promptLike("steer", id, message, images), jobFile = null, images, probe = "$id-probe")

    /** A follow-up: delivered once the agent has finished the current turn. */
    fun scriptFollowUp(
        shared: String,
        slug: String,
        message: String,
        images: List<String> = emptyList(),
        id: String = newId(),
    ): String = send(shared, slug, promptLike("follow_up", id, message, images), jobFile = null, images, probe = "$id-probe")

    /**
     * Swipe right: stop the current turn, then hand the agent [message] as the
     * new task. Both records go in one script, so an unrelated send cannot slip
     * in between the abort and the prompt.
     */
    fun scriptInterrupt(shared: String, slug: String, message: String, images: List<String> = emptyList()): String {
        val abort = line("id" to newId(), "type" to "abort")
        val prompt = promptLike("prompt", newId(), message, images)
        return send(shared, slug, abort, jobFile = null, images = emptyList(), probe = "abort-${newId()}") +
            "\n" + send(shared, slug, prompt, jobFile = null, images = images, probe = "interrupt-${newId()}")
    }

    /** Stop: drop queued instructions, then abort the turn. Pressing stop again kills the session. */
    fun scriptStop(shared: String, slug: String): String {
        val clear = line("id" to newId(), "type" to "clear_queue")
        val abort = line("id" to newId(), "type" to "abort")
        return """
            export PATH=$PREFIX/bin:${'$'}PATH
            D="$shared/${sessionDir(slug)}"
            C="${'$'}D/cmd.jsonl"
            mkdir -p "${'$'}D"
            : >> "${'$'}C"
            printf '%s\n' ${shellQuote(clear)} >> "${'$'}C"
            printf '%s\n' ${shellQuote(abort)} >> "${'$'}C"
        """.trimIndent()
    }

    /** Pause: abort the current turn only; queued instructions and the session survive. */
    fun scriptAbort(shared: String, slug: String): String {
        val abort = line("id" to newId(), "type" to "abort")
        return """
            export PATH=$PREFIX/bin:${'$'}PATH
            D="$shared/${sessionDir(slug)}"
            C="${'$'}D/cmd.jsonl"
            mkdir -p "${'$'}D"
            : >> "${'$'}C"
            printf '%s\n' ${shellQuote(abort)} >> "${'$'}C"
        """.trimIndent()
    }

    /** Asks the running loop for its state; the answer lands in events.jsonl. */
    fun scriptState(shared: String, slug: String): String {
        val record = line("id" to "state-${newId()}", "type" to "get_state")
        return """
            export PATH=$PREFIX/bin:${'$'}PATH
            D="$shared/${sessionDir(slug)}"
            C="${'$'}D/cmd.jsonl"
            mkdir -p "${'$'}D"
            : >> "${'$'}C"
            printf '%s\n' ${shellQuote(record)} >> "${'$'}C"
        """.trimIndent()
    }

    /** Ends the tmux session, and with it pi, tail and tee. */
    fun scriptSessionKill(slug: String): String = """
        export PATH=$PREFIX/bin:${'$'}PATH
        TMUX_TMPDIR=$PREFIX/var/run; export TMUX_TMPDIR
        tmux kill-session -t "${tmuxSession(slug)}" 2>/dev/null
        echo killed
    """.trimIndent()

    /**
     * Which of [slugs] still have a tmux session, printed as `live <slug>`.
     * Used to pick an agent session back up after the app process restarted:
     * the session outlives the app, and the strip should still show it.
     */
    fun scriptSessionList(slugs: List<String>): String {
        val checks = slugs.joinToString("\n") { slug ->
            "tmux has-session -t \"${tmuxSession(slug)}\" 2>/dev/null && echo \"live $slug\""
        }
        return """
            export PATH=$PREFIX/bin:${'$'}PATH
            TMUX_TMPDIR=$PREFIX/var/run; export TMUX_TMPDIR
            command -v tmux >/dev/null 2>&1 || exit 0
            $checks
            true
        """.trimIndent()
    }

    // endregion

    /**
     * One-shot run (claude-code, or a custom command): the older transport,
     * kept so those agents still work. pi goes through the RPC session.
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
        // Termux installs pi as a symlink to bundle/cli.js, whose interpreter line is
        // `#!/usr/bin/env node`. Termux has no /usr/bin/env, and the rewrite that
        // normally fixes that (termux-exec) is not loaded for RUN_COMMAND scripts, so
        // the bare `pi` name fails with "No such file or directory". Run it via node.
        val pi = "\"\${pi_cmd}\""
        val command = when (settings.kind) {
            AgentKind.PI -> buildString {
                // JSONL, so the app can show what the agent is doing while it works.
                append("$pi --mode json")
                if (settings.provider != Provider.LOCAL) append(" --provider ${settings.provider.piName}")
                if (settings.model.isNotBlank()) append(" --model ${shellQuote(settings.model)}")
                if (settings.extraArgs.isNotBlank()) append(" ").append(settings.extraArgs)
            }
            AgentKind.CLAUDE_CODE -> "claude -p --output-format stream-json --verbose --permission-mode acceptEdits" +
                (settings.extraArgs.takeIf { it.isNotBlank() }?.let { " $it" }.orEmpty())
            // Codex and Hermes take the prompt as their last argument, like claude.
            AgentKind.CODEX -> "codex exec --skip-git-repo-check --full-auto" +
                (settings.extraArgs.takeIf { it.isNotBlank() }?.let { " $it" }.orEmpty())
            AgentKind.HERMES -> "hermes --yolo -z" +
                (settings.extraArgs.takeIf { it.isNotBlank() }?.let { " $it" }.orEmpty())
            AgentKind.CUSTOM -> settings.extraArgs.ifBlank { "$pi --mode json" }
        }
        val env = buildString {
            append("export $keyEnv=${shellQuote(apiKey)}\n")
            if (baseUrl.isNotEmpty()) append("export OPENAI_BASE_URL=${shellQuote(baseUrl)}\n")
            append("export PATH=$PREFIX/bin:\$PATH\n")
            append(PI_RESOLVER)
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
            if [ ! -d "${'$'}H" ]; then echo no-project > "${'$'}J"; sync; exit 1; fi
            cd "${'$'}H" || { echo failed > "${'$'}J"; sync; exit 1; }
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
            sync
        """.trimIndent()
    }

    /** Tars the project into the shared folder without running the agent. */
    fun scriptExport(shared: String, slug: String, job: String): String {
        val home = homeProject(slug)
        return """
            J="$shared/${WorkspacePaths.job(slug, job)}"
            echo running > "${'$'}J"
            if [ ! -d "$home" ]; then echo no-project > "${'$'}J"; sync; exit 1; fi
            tar czf "$shared/${WorkspacePaths.export(slug)}" -C "$home" . 2>&1 | tee -a "$shared/${WorkspacePaths.log(slug)}"
            echo done > "${'$'}J"
            sync
        """.trimIndent()
    }

    /**
     * Stops the agent of [slug] and anything it started: for a pi session that
     * means clearing the queue and aborting ([scriptStop]); [scriptSessionKill]
     * closes the process itself.
     */
    fun scriptHalt(shared: String, slug: String): String {
        val pidFile = "$shared/${WorkspacePaths.pid(slug)}"
        return """
            PID=${'$'}(cat "$pidFile" 2>/dev/null)
            if [ -n "${'$'}PID" ]; then
              pkill -TERM -P "${'$'}PID" 2>/dev/null
              kill -TERM "${'$'}PID" 2>/dev/null
            fi
            pkill -TERM -f 'claude-code' 2>/dev/null
            echo halted > "$shared/${WorkspacePaths.job(slug, "halt")}"
            sync
            echo halted
        """.trimIndent()
    }

    /** What the setup screen reports: node, the agent, tmux, git. */
    fun scriptDoctor(): String = """
        export PATH=$PREFIX/bin:${'$'}PATH
        $PI_RESOLVER
        echo "node ${'$'}(node --version 2>/dev/null || echo missing)"
        echo "pi ${'$'}(${'$'}(pi_cmd) --version 2>/dev/null || echo missing)"
        echo "tmux ${'$'}(tmux -V 2>/dev/null | sed 's/^tmux //' || echo missing)"
        echo "claude ${'$'}(claude --version 2>/dev/null || echo missing)"
        echo "git ${'$'}(git --version 2>/dev/null || echo missing)"
    """.trimIndent()

    /** The command that sets Termux up, for the clipboard when the intent is blocked. */
    fun setupHint(): String =
        "mkdir -p ~/.termux && grep -q '^allow-external-apps=true' ~/.termux/termux.properties || " +
            "echo 'allow-external-apps=true' >> ~/.termux/termux.properties; termux-reload-settings"

    // region Phone control (vpc)

    /**
     * Installs `vpc` — the phone-control CLI — into Termux, and returns the
     * shell snippet that does it. `vpc` is a thin curl wrapper over the
     * loopback HTTP API that [CoderHostService] serves on 127.0.0.1:8790, so
     * pi can tap, swipe, type, read the UI tree, screenshot, launch apps and
     * check state entirely on-device. Idempotent: safe to run on every
     * session start. Emitted into the session-start script by [sessionStart].
     */
    fun vpcScript(): String = """
        VPC_DIR="${'$'}HOME/.termux/bin"
        VPC_PREFIX="${PREFIX}/bin"
        mkdir -p "${'$'}VPC_DIR"
        cat > "${'$'}VPC_DIR/vpc" <<'VPC_EOF'
        #!${PREFIX}/bin/sh
        # vpc - VoicePad phone control. Thin curl wrapper over the loopback
        # HTTP API served by VoicePad Coder on 127.0.0.1:8790.
        B="http://127.0.0.1:8790"
        cmd="${'$'}1"; shift
        case "${'$'}cmd" in
          ping)   curl -s "${'$'}B/ping";;
          ui)     curl -s "${'$'}B/ui";;
          shot)   curl -s "${'$'}B/shot";;
          state)  curl -s "${'$'}B/state";;
          tap)    curl -s "${'$'}B/tap?x=${'$'}1&y=${'$'}2";;
          swipe)  curl -s "${'$'}B/swipe?x1=${'$'}1&y1=${'$'}2&x2=${'$'}3&y2=${'$'}4&ms=${'$'}{5:-300}";;
          text)   curl -s -G --data-urlencode "q=${'$'}*" "${'$'}B/text";;
          key)    curl -s "${'$'}B/key?k=${'$'}1";;
          launch) curl -s "${'$'}B/launch?pkg=${'$'}1";;
          *) echo "vpc: tap X Y | swipe X1 Y1 X2 Y2 [ms] | text ... | key back|home|recents|power|enter | launch PKG | ui | shot | state | ping" >&2; exit 1;;
        esac
        echo
        VPC_EOF
        chmod 755 "${'$'}VPC_DIR/vpc"
        ln -sf "${'$'}VPC_DIR/vpc" "${'$'}VPC_PREFIX/vpc" 2>/dev/null || true
    """.trimIndent()

    /**
     * One paragraph describing the vpc tools, prepended to the agent's system
     * prompt by [sessionStart] so every turn of the session knows it can drive
     * the phone.
     */
    fun vpcToolList(): String =
        "You can drive the phone with the `vpc` command (already on PATH in Termux). " +
            "`vpc ui` prints the current screen's accessibility tree; `vpc shot` saves a screenshot PNG and prints its path; " +
            "`vpc tap X Y` taps a point; `vpc swipe X1 Y1 X2 Y2 [ms]` swipes; " +
            "`vpc text \"...\"` types into the focused field; `vpc key back|home|recents|power|enter` presses a key; " +
            "`vpc launch <package>` opens an app; `vpc state` reports whether the control service is reachable. " +
            "Use `vpc ui` to see what is on screen before acting, and read the screenshot after `vpc shot` to verify a visual change."

    /**
     * [vpcScript] followed by a smoke test that exercises the wrapper against
     * the live loopback API and writes the result into the shared workspace
     * (with `sync`), so the app can confirm phone control works end-to-end
     * from inside Termux. Used when phone control is switched on.
     */
    fun scriptVpcSmoke(shared: String): String = vpcScript() + "\n" + """
        export PATH=${PREFIX}/bin:${'$'}PATH
        OUT="$shared/logs/vpc-smoke.txt"
        {
          echo "ping=$(vpc ping 2>&1)"
          echo "state=$(vpc state 2>&1)"
          echo "ui_lines=$(vpc ui 2>&1 | wc -l)"
          echo "ui_first=$(vpc ui 2>&1 | head -2 | tr '\n' '|')"
          echo "curl=$(command -v curl 2>&1 || echo missing)"
        } > "${'$'}OUT"
        sync
    """.trimIndent()

    // endregion

    // region JSON

    private fun newId(): String = java.util.UUID.randomUUID().toString()

    private fun encode(obj: JsonObject): String = json.encodeToString(JsonObject.serializer(), obj)

    private fun line(vararg fields: Pair<String, String>): String =
        encode(buildJsonObject { fields.forEach { (key, value) -> put(key, value) } })

    /** A prompt, steer or follow_up record; images are placeholders the shell fills with base64. */
    private fun promptLike(type: String, id: String, message: String, images: List<String>): String =
        encode(buildJsonObject {
            put("id", id)
            put("type", type)
            put("message", message)
            if (images.isNotEmpty()) {
                putJsonArray("images") {
                    images.indices.forEach { i ->
                        addJsonObject {
                            put("type", "image")
                            put("data", "__VPCIMG${i}__")
                            put("mimeType", "image/png")
                        }
                    }
                }
            }
        })

    // endregion
}
