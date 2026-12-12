package com.voicepad.app.coder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

/**
 * The job queue and the transport chooser, both pure: no device, no Termux.
 * These encode the two rules that cost a session to learn — a probe's silence
 * means the intent path is dead, and a job envelope must survive any script.
 */
class TransportTest {

    // ---- the chooser ----------------------------------------------------

    @Test fun autoPrefersTheDaemonAndFallsBackToTheIntent() {
        // A live daemon answers with files, which is readable; use it.
        assertEquals(Carrying.QUEUE, TermuxTransport.choose(Transport.AUTO, intentBlocked = false, daemonAlive = true))
        assertEquals(Carrying.INTENT, TermuxTransport.choose(Transport.AUTO, intentBlocked = false, daemonAlive = false))
    }

    @Test fun autoSaysOffWhenTheIntentIsBlockedAndNothingIsListening() {
        // This is the OPPO: startService "succeeds", nothing runs, no daemon.
        assertEquals(Carrying.NONE, TermuxTransport.choose(Transport.AUTO, intentBlocked = true, daemonAlive = false))
    }

    @Test fun aBlockedIntentNeverWinsBackSilently() {
        // Even with the intent pinned, a probe that never answered is not a carrier.
        assertEquals(Carrying.NONE, TermuxTransport.choose(Transport.INTENT, intentBlocked = true, daemonAlive = false))
        assertEquals(Carrying.INTENT, TermuxTransport.choose(Transport.INTENT, intentBlocked = false, daemonAlive = false))
    }

    @Test fun queuePinnedWithoutADaemonIsOffNotIntent() {
        assertEquals(Carrying.NONE, TermuxTransport.choose(Transport.QUEUE, intentBlocked = false, daemonAlive = false))
        assertEquals(Carrying.QUEUE, TermuxTransport.choose(Transport.QUEUE, intentBlocked = true, daemonAlive = true))
    }

    // ---- liveness -------------------------------------------------------

    @Test fun theHeartbeatIsAliveUntilTenSecondsOfSilence() {
        assertTrue(JobQueue.alive(0))
        assertTrue(JobQueue.alive(JobQueue.HEARTBEAT_STALE_MS))
        assertFalse(JobQueue.alive(JobQueue.HEARTBEAT_STALE_MS + 1))
        assertFalse(JobQueue.alive(null))
    }

    // ---- the envelope ---------------------------------------------------

    @Test fun anEnvelopeCarriesAnyScriptUnchanged() {
        // Newlines, quotes, $, backticks and unicode: base64 has no opinion.
        val script = "printf '%s\\n' \"don't\" \$(date) `uptime` — 中文\ncd /tmp && ls"
        val line = JobQueue.envelope(script, "probe", 1700000000000)
        assertTrue(line.startsWith("{\"script_b64\":\""))
        assertTrue(line.contains("\"tag\":\"probe\""))
        assertTrue(line.contains("\"ts\":1700000000000"))
        val b64 = line.substringAfter("{\"script_b64\":\"").substringBefore("\"")
        assertEquals(script, String(Base64.getDecoder().decode(b64)))
    }

    @Test fun onlyTheLabelReachesTheDaemon() {
        assertEquals("prompt", JobQueue.safeTag("prompt"))
        assertEquals("run-with-quotes", JobQueue.safeTag("run \"with\" quotes"))
        assertEquals("job", JobQueue.safeTag("   "))
        assertEquals("a-b", JobQueue.safeTag("a/b"))
        assertTrue(JobQueue.safeTag("x".repeat(80)).length <= 24)
    }

    // ---- reading the answer back ---------------------------------------

    @Test fun exitCodesParseOrReadAsMissing() {
        assertEquals(0, JobQueue.parseExit("0\n"))
        assertEquals(2, JobQueue.parseExit(" 2 "))
        assertEquals(-1, JobQueue.parseExit("-1"))
        assertNull(JobQueue.parseExit(""))
        assertNull(JobQueue.parseExit(null))
    }

    @Test fun theDaemonCommandNeedsARealFolder() {
        assertNull(JobQueue.daemonCommand(null))
        assertNull(JobQueue.daemonCommand("  "))
        assertEquals(
            "tmux new -d -s vpc-daemon bash /storage/emulated/0/Documents/VoicePadCoder/bin/vpc-daemon.sh",
            JobQueue.daemonCommand("/storage/emulated/0/Documents/VoicePadCoder"),
        )
    }
}
