package com.voicepad.app.coder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    // region pi RPC session events (docs/json.md)

    @Test fun rpcTextDeltaStreamsAsText() {
        val event = AgentEvents.parse(
            """{"type":"message_update","usage":{"input":100,"output":1},"assistantMessageEvent":{"type":"text_delta","contentIndex":0,"delta":"Hello "}}"""
        )!!
        assertEquals(AgentEvent.Kind.TEXT, event.kind)
        assertEquals("Hello ", event.title)
    }

    @Test fun streamedDeltasJoinIntoOneLine() {
        val events = AgentEvents.parseAll(
            """
            {"type":"message_update","assistantMessageEvent":{"type":"text_start","contentIndex":0}}
            {"type":"message_update","assistantMessageEvent":{"type":"text_delta","contentIndex":0,"delta":"Now I'll add "}}
            {"type":"message_update","assistantMessageEvent":{"type":"text_delta","contentIndex":0,"delta":"a LazyColumn."}}
            {"type":"tool_execution_start","toolCallId":"c1","toolName":"edit","args":{"path":"app/src/main/java/dev/vibed/notes/MainActivity.kt"}}
            """.trimIndent()
        )
        assertEquals(2, events.size)
        assertEquals("Now I'll add a LazyColumn.", events[0].title)
        assertEquals(AgentEvent.Kind.TEXT, events[0].kind)
        assertEquals(AgentEvent.Kind.TOOL, events[1].kind)
        assertEquals("edit MainActivity.kt", events[1].title)
    }

    @Test fun thinkingDeltaIsThinking() {
        val event = AgentEvents.parse(
            """{"type":"message_update","assistantMessageEvent":{"type":"thinking_delta","contentIndex":0,"delta":"The list needs a key."}}"""
        )!!
        assertEquals(AgentEvent.Kind.THINKING, event.kind)
        assertEquals("The list needs a key.", event.title)
    }

    @Test fun toolcallEndNamesTheToolAndFile() {
        val event = AgentEvents.parse(
            """{"type":"message_update","assistantMessageEvent":{"type":"toolcall_end","contentIndex":1,"toolCall":{"type":"toolCall","id":"call_1","name":"write","arguments":{"path":"app/src/main/java/dev/vibed/notes/MainActivity.kt"}}}}"""
        )!!
        assertEquals(AgentEvent.Kind.TOOL, event.kind)
        assertEquals("write MainActivity.kt", event.title)
    }

    @Test fun toolExecutionEndIsAResultOrAnError() {
        val ok = AgentEvents.parse(
            """{"type":"tool_execution_end","toolCallId":"c1","toolName":"bash","result":{"content":[{"type":"text","text":"BUILD SUCCESSFUL"}],"details":{}},"isError":false,"durationMs":1200}"""
        )!!
        assertEquals(AgentEvent.Kind.RESULT, ok.kind)
        assertTrue(ok.title.contains("BUILD SUCCESSFUL"))

        val bad = AgentEvents.parse(
            """{"type":"tool_execution_end","toolCallId":"c2","toolName":"bash","result":{"content":[{"type":"text","text":"error: unresolved reference"}],"details":{}},"isError":true}"""
        )!!
        assertEquals(AgentEvent.Kind.ERROR, bad.kind)
        assertTrue(bad.title.contains("unresolved"))
    }

    @Test fun rpcResponseFailureIsAnError() {
        val event = AgentEvents.parse(
            """{"id":"p1","type":"response","command":"prompt","success":false,"error":"No API key found for deepseek."}"""
        )!!
        assertEquals(AgentEvent.Kind.ERROR, event.kind)
        assertTrue(event.title.contains("No API key"))
    }

    @Test fun rpcResponseForGetStateSaysWhatIsHappening() {
        val event = AgentEvents.parse(
            """{"id":"state","type":"response","command":"get_state","success":true,"data":{"model":{"provider":"deepseek","id":"deepseek-chat"},"isStreaming":false,"messageCount":4}}"""
        )!!
        assertEquals(AgentEvent.Kind.STATUS, event.kind)
        assertTrue(event.title.contains("idle"))
        assertTrue(event.title.contains("deepseek"))
    }

    @Test fun rpcResponseForPromptSaysHowItWasTaken() {
        val started = AgentEvents.parse(
            """{"id":"p1","type":"response","command":"prompt","success":true,"data":{"disposition":"started"}}"""
        )!!
        assertEquals(AgentEvent.Kind.STATUS, started.kind)
        assertEquals("prompt started", started.title)

        val queued = AgentEvents.parse(
            """{"type":"response","command":"steer","success":true,"data":{"disposition":"queued"}}"""
        )!!
        assertEquals("steering queued", queued.title)
    }

    @Test fun agentSettledEndsTheRun() {
        val finished = """{"type":"agent_settled","aborted":false}"""
        assertEquals("finished", AgentEvents.parse(finished)!!.title)
        assertTrue(AgentEvents.settled(finished))
        assertFalse(AgentEvents.settledAborted(finished))

        val aborted = """{"type":"agent_settled","aborted":true}"""
        assertEquals("aborted", AgentEvents.parse(aborted)!!.title)
        assertTrue(AgentEvents.settled(aborted))
        assertTrue(AgentEvents.settledAborted(aborted))

        assertFalse(AgentEvents.settled("""{"type":"agent_end","messages":[],"willRetry":false}"""))
        assertFalse(AgentEvents.settled("not json"))
    }

    @Test fun queueUpdatesOnlyShowWhenSomethingIsQueued() {
        assertNull(AgentEvents.parse("""{"type":"queue_update","steering":[],"followUp":[]}"""))
        val queued = AgentEvents.parse("""{"type":"queue_update","steering":["look at the header"],"followUp":[]}""")!!
        assertEquals(AgentEvent.Kind.STATUS, queued.kind)
        assertTrue(queued.title.contains("1 steering"))
    }

    @Test fun bookkeepingEventsStayOutOfTheFeed() {
        assertNull(AgentEvents.parse("""{"type":"turn_start"}"""))
        assertNull(AgentEvents.parse("""{"type":"message_start","message":{"role":"assistant","content":[]}}"""))
        assertNull(AgentEvents.parse("""{"type":"tool_execution_update","toolCallId":"c1","toolName":"bash","partialResult":{}}"""))
    }

    @Test fun retriesAndCompactionAreStatuses() {
        val retry = AgentEvents.parse("""{"type":"auto_retry_start","attempt":1,"maxAttempts":3,"delayMs":2000,"errorMessage":"529 overloaded"}""")!!
        assertEquals(AgentEvent.Kind.STATUS, retry.kind)
        assertTrue(retry.title.contains("1/3"))
        assertTrue(retry.title.contains("529"))

        val done = AgentEvents.parse("""{"type":"auto_retry_end","success":false,"finalError":"gave up after 3 tries"}""")!!
        assertEquals(AgentEvent.Kind.ERROR, done.kind)

        assertEquals(AgentEvent.Kind.STATUS, AgentEvents.parse("""{"type":"compaction_start","reason":"threshold"}""")!!.kind)
    }

    @Test fun providerFailureInATurnEndIsAnError() {
        // The exact shape pi 1.6.1 emitted on the device when the API key was rejected.
        val event = AgentEvents.parse(
            """{"type":"turn_end","message":{"role":"assistant","content":[],"provider":"deepseek","model":"deepseek-chat","stopReason":"error","errorMessage":"401: {\"message\":\"Authentication Fails\"}"},"toolResults":[]}"""
        )!!
        assertEquals(AgentEvent.Kind.ERROR, event.kind)
        assertTrue(event.title.contains("401"))

        assertNull(AgentEvents.parse("""{"type":"turn_end","message":{"role":"assistant","stopReason":"stop"},"toolResults":[]}"""))
        val settled = AgentEvents.parse("""{"type":"agent_settled","aborted":false}""")!!
        assertEquals(AgentEvent.Kind.STATUS, settled.kind)
    }

    // endregion
}
