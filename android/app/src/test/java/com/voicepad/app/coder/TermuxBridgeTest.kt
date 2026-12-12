package com.voicepad.app.coder

import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The session transport is shell text the app sends to Termux, so these tests
 * pin the parts that matter: the pipeline shape (stdin kept open, JSONL to a
 * file the app can poll), that records are appended rather than rewritten, and
 * that interrupt/stop land in the right order.
 */
class TermuxBridgeTest {

    private val shared = "/storage/emulated/0/Documents/VoicePadCoder"
    private val settings = AgentSettings(kind = AgentKind.PI, provider = Provider.DEEPSEEK, model = "deepseek-chat")

    @Test fun attachCommandNamesTheTmuxSession() {
        val command = TermuxBridge.attachCommand("notes")
        assertTrue(command, command.contains("tmux attach -t vpc-notes"))
        assertTrue(command, command.contains("/data/data/com.termux/files/usr/bin"))
    }

    @Test fun sessionStartPipesTheCommandFileIntoPiRpcAndTeesTheEvents() {
        val script = TermuxBridge.scriptSessionStart(shared, "notes", settings, "sk-test")

        assertTrue(script, script.contains("tmux new-session -d -s \"\$N\""))
        assertTrue(script, script.contains("vpc-notes"))
        // stdin must stay open (a closed stdin ends RPC) and must not replay old prompts
        assertTrue(script, script.contains("tail -n 0 -f"))
        assertTrue(script, script.contains("--mode rpc --no-session"))
        assertTrue(script, script.contains("--provider deepseek"))
        assertTrue(script, script.contains("--model 'deepseek-chat'"))
        // the app polls this file; stderr goes elsewhere
        assertTrue(script, script.contains("tee -a"))
        assertTrue(script, script.contains("sessions/notes/events.jsonl"))
        assertTrue(script, script.contains("2>>"))
        assertTrue(script, script.contains("sessions/notes/err.log"))
        // the key is exported, never put on the command line
        assertTrue(script, script.contains("export DEEPSEEK_API_KEY='sk-test'"))
        assertTrue(!script.contains("--api-key"))
    }

    /**
     * tmux runs a pane's command with its `default-shell`, inherited from the
     * user's login shell. On a fish Termux the bash pipeline is a syntax error:
     * the pane dies with no output at all, which looks exactly like a dead
     * agent. So the app pins bash on its own server, holding it with a keeper
     * session because set-option needs a live server.
     */
    @Test fun thePaneShellIsPinnedToBashSoTheLoginShellCannotBreakThePipeline() {
        val script = TermuxBridge.scriptSessionStart(shared, "notes", settings, "sk-test")
        assertTrue(script, script.contains("tmux new-session -d -s vpc-keepalive"))
        assertTrue(
            script,
            script.contains("tmux set-option -g default-shell \"/data/data/com.termux/files/usr/bin/bash\""),
        )
        assertTrue(script, script.contains("tmux kill-session -t vpc-keepalive"))
        // the pane's bash is a fresh shell: the pipeline's names must be exported
        assertTrue(script, script.contains("export D C E X R N H PI"))
        // the pipeline still goes in as shell text, after the shell is pinned
        assertTrue(script, script.contains("( : > "))
    }

    @Test fun sessionStartLeavesARunningSessionAlone() {
        val script = TermuxBridge.scriptSessionStart(shared, "notes", settings, "sk-test")
        assertTrue(script, script.contains("tmux has-session -t \"\$N\""))
        assertTrue(script, script.contains("echo running; exit 0"))
        // Only the keepalive keeper may be killed here, never the project session.
        assertTrue(!script.contains("tmux kill-session -t \"\$N\""))
    }

    @Test fun restartKillsTheOldLoopFirst() {
        val script = TermuxBridge.scriptSessionRestart(shared, "notes", settings, "sk-test")
        assertTrue(script, script.contains("tmux kill-session -t \"\$N\""))
    }

    @Test fun sessionStartsWithTheProjectsDirectionAsASystemPromptAppendix() {
        listOf(
            TermuxBridge.scriptSessionStart(shared, "notes", settings, "sk-test"),
            TermuxBridge.scriptSessionRestart(shared, "notes", settings, "sk-test"),
        ).forEach { script ->
            // Absolute: tmux's shell expands the command itself, so $HOME is not ours.
            assertTrue(script, script.contains("--append-system-prompt"))
            assertTrue(
                script,
                script.contains("/data/data/com.termux/files/home/voicepad-coder/notes/docs/direction.md"),
            )
            // The file is copied in (and created if empty) before pi starts, so
            // the flag never points at a missing file.
            assertTrue(script, script.contains("mkdir -p \"\$H/docs\""))
            assertTrue(script, script.contains("staging/notes/docs/direction.md"))
        }
    }

    @Test fun promptRecordIsAppendedWithIdAndMessage() {
        val script = TermuxBridge.scriptPrompt(shared, "notes", "job7", "Build a list\nwith two lines", id = "cmd-1")

        assertTrue(script, script.contains("\"id\":\"cmd-1\""))
        assertTrue(script, script.contains("\"type\":\"prompt\""))
        assertTrue(script, script.contains("Build a list\\nwith two lines"))
        assertTrue(script, script.contains(">> "))
        // the job marker is what the app watches for a send that could not happen
        assertTrue(script, script.contains("/jobs/notes-job7"))
        assertTrue(script, script.contains("no-channel"))
        // the probe that proves the channel is attached is a get_state
        assertTrue(script, script.contains("\"type\":\"get_state\""))
    }

    @Test fun screenshotsTravelAsBase64Images() {
        val script = TermuxBridge.scriptPrompt(
            shared,
            "notes",
            "job7",
            "the header is clipped",
            images = listOf("/storage/emulated/0/Pictures/vpc-shot.png"),
            id = "cmd-2",
        )
        assertTrue(script, script.contains("\"images\":[{"))
        assertTrue(script, script.contains("__VPCIMG0__"))
        assertTrue(script, script.contains("base64 -w0"))
        assertTrue(script, script.contains("\"mimeType\":\"image/png\""))
        assertTrue(script, script.contains("/storage/emulated/0/Pictures/vpc-shot.png"))
    }

    @Test fun steeringIsItsOwnRecord() {
        val script = TermuxBridge.scriptSteer(shared, "notes", "use a darker header", id = "steer-1")
        assertTrue(script, script.contains("\"type\":\"steer\""))
        assertTrue(script, script.contains("use a darker header"))
        assertTrue(script, script.contains("\"id\":\"steer-1\""))
    }

    @Test fun interruptAbortsBeforeItPrompts() {
        val script = TermuxBridge.scriptInterrupt(shared, "notes", "make it green instead")
        val abort = script.indexOf("\"type\":\"abort\"")
        val prompt = script.indexOf("\"type\":\"prompt\"")
        assertTrue("abort record missing", abort >= 0)
        assertTrue("prompt record missing", prompt >= 0)
        assertTrue("abort must come first", abort < prompt)
    }

    @Test fun stopClearsTheQueueBeforeAborting() {
        val script = TermuxBridge.scriptStop(shared, "notes")
        val clear = script.indexOf("\"type\":\"clear_queue\"")
        val abort = script.indexOf("\"type\":\"abort\"")
        assertTrue(clear >= 0)
        assertTrue(abort >= 0)
        assertTrue("clear_queue must come first", clear < abort)
    }

    @Test fun killEndsTheTmuxSession() {
        val script = TermuxBridge.scriptSessionKill("notes")
        assertTrue(script, script.contains("tmux kill-session -t \"vpc-notes\""))
    }

    @Test fun appReadFilesAreFlushedWithSync() {
        // The app reads these back through SAF, which only sees bytes FUSE has
        // flushed to the backing store — every writer ends with an explicit sync.
        assertTrue(TermuxBridge.scriptPrompt(shared, "notes", "job9", "hi").contains("sync"))
        assertTrue(TermuxBridge.scriptVibe(shared, "notes", "job9", settings, "sk-test", "hi").contains("sync"))
        assertTrue(TermuxBridge.scriptExport(shared, "notes", "job9").contains("sync"))
        assertTrue(TermuxBridge.scriptSessionStart(shared, "notes", settings, "sk-test").contains("sync"))
    }

    @Test fun importOnlyRunsWhenTheSessionIsIdle() {
        val script = TermuxBridge.scriptImportIdle(shared, "notes")
        assertTrue(script, script.contains("tmux has-session -t \"vpc-notes\""))
        assertTrue(script, script.indexOf("has-session") < script.indexOf("rm -rf"))
    }

    @Test fun doctorReportsTmuxAndPi() {
        val script = TermuxBridge.scriptDoctor()
        assertTrue(script, script.contains("tmux -V"))
        assertTrue(script, script.contains("(pi_cmd) --version"))
        assertTrue(script, script.contains("node --version"))
    }

    @Test fun sessionPathsLiveUnderSessionsPerSlug() {
        assertTrue(TermuxBridge.sessionEvents("notes") == "sessions/notes/events.jsonl")
        assertTrue(TermuxBridge.sessionCmd("notes") == "sessions/notes/cmd.jsonl")
        assertTrue(TermuxBridge.sessionErr("notes") == "sessions/notes/err.log")
    }
}
