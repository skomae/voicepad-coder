package com.voicepad.app.coder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TermuxDoctorTest {

    @Test
    fun parsesTheFullLadderWhenEverythingIsReady() {
        val lines = """
            boot ok
            ext ok
            node v20.11.0
            tmux 3.4
            git 2.43.0
            pi present
            piver ok 1.6.1
            storage ok
        """.trimIndent()
        val report = TermuxDoctor.parse(lines, installed = true)
        assertEquals(6, report.steps.size)
        assertTrue(report.steps.all { it.status == DoctorStatus.OK })
    }

    @Test
    fun workspaceWriteAccessIsItsOwnRung() {
        val lines = """
            boot ok
            ext ok
            node v20.11.0
            tmux 3.4
            git 2.43.0
            pi present
            piver ok 1.6.1
            storage blocked
        """.trimIndent()
        val report = TermuxDoctor.parse(lines, installed = true)
        val storage = report.steps.first { it.id == "storage" }
        assertEquals(DoctorStatus.FAIL, storage.status)
    }

    @Test
    fun notInstalledStopsAtTheFirstRung() {
        val report = TermuxDoctor.parse("", installed = false)
        assertEquals(1, report.steps.size)
        assertEquals("installed", report.steps.first().id)
        assertEquals(DoctorStatus.FAIL, report.steps.first().status)
        assertEquals(FixKind.OPEN_FDROID, report.steps.first().fixKind)
    }

    @Test
    fun externalAppsBlockedIsDetected() {
        val report = TermuxDoctor.parse("boot ok\next blocked", installed = true)
        val ext = report.steps.first { it.id == "ext" }
        assertEquals(DoctorStatus.FAIL, ext.status)
        assertEquals(FixKind.OPEN_TERMUX, ext.fixKind)
    }

    @Test
    fun missingToolchainIsListedAndSelfFixable() {
        val lines = """
            boot ok
            ext ok
            node missing
            tmux missing
            git 2.43.0
            pi missing
            piver broken
        """.trimIndent()
        val report = TermuxDoctor.parse(lines, installed = true)
        val toolchain = report.steps.first { it.id == "toolchain" }
        assertEquals(DoctorStatus.FAIL, toolchain.status)
        assertEquals(FixKind.SELF_FIX, toolchain.fixKind)
        assertTrue(toolchain.detail.contains("node"))
        assertTrue(toolchain.detail.contains("tmux"))
    }

    @Test
    fun unreachableChannelMarksDeeperStepsUnknown() {
        val report = TermuxDoctor.parse("", installed = true)
        assertEquals(DoctorStatus.UNKNOWN, report.steps.first { it.id == "boot" }.status)
        assertEquals(DoctorStatus.UNKNOWN, report.steps.first { it.id == "pi" }.status)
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
