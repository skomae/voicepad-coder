package com.voicepad.app.coder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentEventsTest {

    @Test fun toolCallShowsTheFileItWrites() {
        val event = AgentEvents.parse(
            """{"type":"tool_execution_start","toolName":"write","args":{"path":"app/src/main/java/com/voicepad/coder/apps/notes/MainActivity.kt"}}"""
        )!!
        assertEquals(AgentEvent.Kind.TOOL, event.kind)
        assertEquals("write MainActivity.kt", event.title)
    }

    @Test fun bashToolShowsTheCommand() {
        val event = AgentEvents.parse(
            """{"type":"tool_execution_start","toolName":"bash","args":{"command":"./gradlew assembleDebug 2>&1 | tail -20"}}"""
        )!!
        assertEquals(AgentEvent.Kind.TOOL, event.kind)
        assertTrue(event.title.startsWith("bash "))
        assertTrue(event.title.contains("./gradlew"))
    }

    @Test fun nestedAssistantTextBecomesOneLine() {
        val event = AgentEvents.parse(
            """{"type":"message_update","delta":{"text":"Now I'll add a LazyColumn with the items.\nAnd a FAB."}}"""
        )!!
        assertEquals(AgentEvent.Kind.TEXT, event.kind)
        assertEquals("Now I'll add a LazyColumn with the items.", event.title)
    }

    @Test fun claudeStyleToolUseIsUnderstood() {
        val event = AgentEvents.parse(
            """{"type":"assistant","message":{"content":[{"type":"tool_use","name":"Edit","input":{"file_path":"/data/x/MainActivity.kt"}}]}}"""
        )!!
        assertEquals(AgentEvent.Kind.TOOL, event.kind)
        assertTrue(event.title.startsWith("Edit"))
    }

    @Test fun errorsAndPlainLines() {
        val error = AgentEvents.parse("""{"type":"error","message":"429 rate limited"}""")!!
        assertEquals(AgentEvent.Kind.ERROR, error.kind)
        assertTrue(error.title.contains("429"))

        val plain = AgentEvents.parse("== 12:01:02 pi · DeepSeek/deepseek-chat")!!
        assertEquals(AgentEvent.Kind.STATUS, plain.kind)

        assertNull(AgentEvents.parse("   "))
    }

    @Test fun headlinePrefersTheNewestTool() {
        val events = AgentEvents.parseAll(
            """
            {"type":"message_update","delta":{"text":"Looking at the project"}}
            {"type":"tool_execution_start","toolName":"read","args":{"path":"app/build.gradle.kts"}}
            {"type":"message_update","delta":{"text":"I will change the theme"}}
            """.trimIndent()
        )
        assertEquals("read build.gradle.kts", AgentEvents.headline(events))
        assertEquals("Reading the project", AgentEvents.phase(events, ""))
    }

    @Test fun phaseNamesWhatIsHappening() {
        val write = AgentEvents.parseAll("""{"type":"tool_execution_start","toolName":"write","args":{"path":"a/b.kt"}}""")
        assertEquals("Writing the app", AgentEvents.phase(write, ""))
        assertEquals("Pushing to GitHub", AgentEvents.phase(emptyList(), "Pushing to GitHub"))
        assertNotNull(AgentEvents.phase(emptyList(), ""))
    }
}
