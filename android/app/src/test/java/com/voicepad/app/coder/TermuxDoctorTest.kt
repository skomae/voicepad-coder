package com.voicepad.app.coder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TermuxDoctorTest {

    private val ready = """
        probe abc123
        boot ok
        ext ok
        node v20.11.0
        tmux 3.4
        git 2.43.0
        pi present
        piver ok 1.6.1
        storage ok
    """.trimIndent()

    @Test
    fun parsesTheFullLadderWhenEverythingIsReady() {
        val report = TermuxDoctor.report(
            installed = true,
            permissionGranted = true,
            probe = ready,
            hasWorkspace = true,
            transport = "intent",
        )
        assertEquals(8, report.steps.size)
        assertTrue(report.steps.all { it.status == DoctorStatus.OK })
        assertEquals(
            listOf("installed", "permission", "transport", "boot", "ext", "toolchain", "pi", "storage"),
            report.steps.map { it.id },
        )
    }

    @Test
    fun aDeadTransportIsAFailedRungWithTheLineThatFixesIt() {
        val report = TermuxDoctor.report(
            installed = true,
            permissionGranted = true,
            probe = ready,
            hasWorkspace = true,
            transport = "off · the ROM blocks Termux's service",
            daemonCommand = "tmux new -d -s vpc-daemon bash /sdcard/x/bin/vpc-daemon.sh",
        )
        val step = report.steps.first { it.id == TermuxDoctor.RUNG_TRANSPORT }
        assertEquals(DoctorStatus.FAIL, step.status)
        assertEquals("tmux new -d -s vpc-daemon bash /sdcard/x/bin/vpc-daemon.sh", step.command)
        assertTrue(step.fix!!.contains("start the bridge"))
    }

    @Test
    fun workspaceWriteAccessIsItsOwnRung() {
        val probe = ready.replace("storage ok", "storage blocked")
        val report = TermuxDoctor.report(installed = true, permissionGranted = true, probe = probe, hasWorkspace = true)
        assertEquals(DoctorStatus.FAIL, report.steps.first { it.id == "storage" }.status)
    }

    @Test
    fun notInstalledStopsAtTheFirstRung() {
        val report = TermuxDoctor.report(installed = false, permissionGranted = false, probe = null, hasWorkspace = true)
        assertEquals(1, report.steps.size)
        assertEquals("installed", report.steps.first().id)
        assertEquals(DoctorStatus.FAIL, report.steps.first().status)
        assertEquals(FixKind.OPEN_FDROID, report.steps.first().fixKind)
    }

    @Test
    fun externalAppsBlockedIsDetected() {
        val report = TermuxDoctor.report(true, true, "probe x\nboot ok\next blocked", true)
        val ext = report.steps.first { it.id == "ext" }
        assertEquals(DoctorStatus.FAIL, ext.status)
        assertEquals(FixKind.OPEN_TERMUX, ext.fixKind)
    }

    @Test
    fun missingToolchainIsListedAndSelfFixable() {
        val lines = """
            probe x
            boot ok
            ext ok
            node missing
            tmux missing
            git 2.43.0
            pi missing
            piver broken
        """.trimIndent()
        val report = TermuxDoctor.report(true, true, lines, true)
        val toolchain = report.steps.first { it.id == "toolchain" }
        assertEquals(DoctorStatus.FAIL, toolchain.status)
        assertEquals(FixKind.SELF_FIX, toolchain.fixKind)
        assertTrue(toolchain.detail.contains("node"))
        assertTrue(toolchain.detail.contains("tmux"))
    }

    @Test
    fun deniedPermissionIsItsOwnRungWithAReRequestFix() {
        val report = TermuxDoctor.report(installed = true, permissionGranted = false, probe = null, hasWorkspace = true)
        val permission = report.steps.first { it.id == "permission" }
        assertEquals(DoctorStatus.FAIL, permission.status)
        assertEquals(FixKind.REQUEST_PERMISSION, permission.fixKind)
        // the deeper rungs point at the same fix rather than a vague "couldn't reach"
        assertEquals(FixKind.REQUEST_PERMISSION, report.steps.first { it.id == "boot" }.fixKind)
    }

    @Test
    fun noAnswerWhenChannelIsBlockedIsAFailureNotUnknown() {
        val report = TermuxDoctor.report(installed = true, permissionGranted = true, probe = null, hasWorkspace = true)
        assertEquals(DoctorStatus.FAIL, report.steps.first { it.id == "boot" }.status)
        assertEquals(DoctorStatus.FAIL, report.steps.first { it.id == "pi" }.status)
        assertEquals("no answer from Termux", report.steps.first { it.id == "pi" }.detail)
    }

    @Test
    fun probeScriptWritesANonceAndEndsWithSync() {
        val script = TermuxDoctor.probeScript("/storage/emulated/0/Documents/VoicePadCoder", "nonce-42")
        assertTrue(script, script.contains("probe nonce-42"))
        assertTrue(script, script.contains("tee"))
        assertTrue(script, script.contains("logs/doctor.txt"))
        assertTrue("probe must end with sync so SAF sees the flushed bytes", script.trimEnd().endsWith("sync"))
        assertTrue(script, script.contains("storage ok") || script.contains("storage blocked"))
    }

    @Test
    fun probeWritesAtomicallySoTheAppNeverParsesAHalfWrittenFile() {
        val script = TermuxDoctor.probeScript("/storage/emulated/0/Documents/VoicePadCoder", "nonce-42")
        // tee to a temp file, then an atomic rename into place — the nonce is on
        // the first line, so a mid-write read must never be parseable.
        assertTrue(script, script.contains("doctor.txt.tmp"))
        val tee = script.indexOf("| tee")
        val mv = script.indexOf("mv ")
        assertTrue("rename must come after the tee", tee >= 0 && mv > tee)
    }

    @Test
    fun installScriptWritesADoneMarkerAndSync() {
        val script = TermuxDoctor.installScript("/storage/emulated/0/Documents/VoicePadCoder")
        assertTrue(script, script.contains("vpc-install-done"))
        assertTrue(script, script.contains("install.log"))
        assertTrue(script, script.trimEnd().endsWith("sync"))
    }

    @Test
    fun usageRidesOnMessageUpdate() {
        val event = AgentEvents.parse(
            """{"type":"message_update","usage":{"input":100,"output":7},"assistantMessageEvent":{"type":"text_delta","contentIndex":0,"delta":"ok"}}""",
        )!!
        assertEquals(100L, event.usage?.input)
        assertEquals(7L, event.usage?.output)
    }
}
