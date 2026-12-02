package com.voicepad.app.coder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The deck's routing: what "send", "cue" and "interrupt" mean against each kind
 * of agent. These are the rules the sheet's hint is built from, so a change here
 * changes what the user is told a button does.
 */
class PromptDeckTest {

    private val idle = DeckSession()

    @Test fun theOfferedAgentsArePiClaudeAndHermes() {
        // The UI offers exactly these three; codex and custom load but are hidden.
        assertEquals(listOf(AgentKind.HERMES, AgentKind.PI, AgentKind.CLAUDE_CODE), AgentKind.offered)
        assertTrue(AgentKind.offered.none { it == AgentKind.CODEX || it == AgentKind.CUSTOM })
    }

    private fun running(agent: AgentKind) = DeckSession(agent = agent, live = true, running = true)

    private fun liveIdle(agent: AgentKind) = DeckSession(agent = agent, live = true, running = false)

    // region takes

    @Test fun addTrimsAndKeepsOrder() {
        val one = PromptDeck.add(emptyList(), 1, "  add a dark mode  ", 10L, AgentKind.PI)
        val two = PromptDeck.add(one, 2, "and keep it sorted", 20L, AgentKind.PI)
        assertEquals(listOf("add a dark mode", "and keep it sorted"), two.map { it.text })
        assertEquals(TakeState.HELD, two.last().state)
        assertEquals(20L, two.last().at)
    }

    @Test fun blankSpeechAddsNothing() {
        val takes = PromptDeck.add(emptyList(), 1, "   ", 10L, AgentKind.PI)
        assertEquals(emptyList<Take>(), takes)
    }

    @Test fun oldestTakesFallOffTheEnd() {
        var takes = emptyList<Take>()
        repeat(PromptDeck.MAX_TAKES + 3) { i ->
            takes = PromptDeck.add(takes, i.toLong(), "take $i", i.toLong(), AgentKind.PI)
        }
        assertEquals(PromptDeck.MAX_TAKES, takes.size)
        assertEquals("take 3", takes.first().text)
    }

    @Test fun markLeavesOtherTakesAlone() {
        val takes = PromptDeck.add(PromptDeck.add(emptyList(), 1, "one", 1L, AgentKind.PI), 2, "two", 2L, AgentKind.PI)
        val marked = PromptDeck.mark(takes, 1, TakeState.SENT)
        assertEquals(TakeState.SENT, marked.first().state)
        assertEquals(TakeState.HELD, marked.last().state)
    }

    @Test fun retargetMovesOnlyUntouchedTakes() {
        val takes = PromptDeck.mark(
            PromptDeck.add(PromptDeck.add(emptyList(), 1, "one", 1L, AgentKind.PI), 2, "two", 2L, AgentKind.PI),
            1,
            TakeState.SENT,
        )
        val moved = PromptDeck.retarget(takes, AgentKind.CODEX)
        assertEquals(AgentKind.PI, moved.first().agent)
        assertEquals(AgentKind.CODEX, moved.last().agent)
    }

    // endregion

    // region routing

    @Test fun nothingRunningMeansEveryPressJustRuns() {
        for (action in DeckAction.entries) {
            for (target in AgentKind.entries) {
                assertEquals(
                    "$action → $target",
                    Delivery.PROMPT,
                    PromptDeck.route(action, idle, target),
                )
            }
        }
    }

    @Test fun piTakesAllThreeMidTurn() {
        assertEquals(Delivery.STEER, PromptDeck.route(DeckAction.SEND, running(AgentKind.PI), AgentKind.PI))
        assertEquals(Delivery.FOLLOW_UP, PromptDeck.route(DeckAction.CUE, running(AgentKind.PI), AgentKind.PI))
        assertEquals(Delivery.ABORT_AND_PROMPT, PromptDeck.route(DeckAction.INTERRUPT, running(AgentKind.PI), AgentKind.PI))
    }

    @Test fun piIdleSessionTakesTheNextPrompt() {
        val pi = liveIdle(AgentKind.PI)
        for (action in DeckAction.entries) {
            assertEquals(action.name, Delivery.PROMPT, PromptDeck.route(action, pi, AgentKind.PI))
        }
    }

    @Test fun oneShotAgentsQueueSendAndCueAndYieldToInterrupt() {
        for (agent in listOf(AgentKind.CLAUDE_CODE, AgentKind.CODEX, AgentKind.HERMES)) {
            val session = running(agent)
            assertEquals("$agent send", Delivery.HOLD, PromptDeck.route(DeckAction.SEND, session, agent))
            assertEquals("$agent cue", Delivery.HOLD, PromptDeck.route(DeckAction.CUE, session, agent))
            assertEquals("$agent interrupt", Delivery.CANCEL_AND_PROMPT, PromptDeck.route(DeckAction.INTERRUPT, session, agent))
        }
    }

    @Test fun aDifferentAgentNeverSteersTheLiveOne() {
        val pi = running(AgentKind.PI)
        for (action in DeckAction.entries) {
            assertNotEquals(Delivery.STEER, PromptDeck.route(action, pi, AgentKind.CODEX))
            assertNotEquals(Delivery.FOLLOW_UP, PromptDeck.route(action, pi, AgentKind.CODEX))
            assertNotEquals(Delivery.ABORT_AND_PROMPT, PromptDeck.route(action, pi, AgentKind.CODEX))
        }
        assertEquals(Delivery.HOLD, PromptDeck.route(DeckAction.SEND, pi, AgentKind.CODEX))
        assertEquals(Delivery.CANCEL_AND_PROMPT, PromptDeck.route(DeckAction.INTERRUPT, pi, AgentKind.CODEX))
    }

    @Test fun aDeadSessionRoutesLikeNoSession() {
        val stale = DeckSession(agent = AgentKind.PI, live = false, running = false)
        assertEquals(Delivery.PROMPT, PromptDeck.route(DeckAction.INTERRUPT, stale, AgentKind.PI))
        assertEquals(Delivery.PROMPT, PromptDeck.route(DeckAction.SEND, stale, AgentKind.PI))
    }

    // endregion

    // region presentation

    @Test fun sentMeansSentAndQueuedMeansQueued() {
        assertEquals(TakeState.SENT, PromptDeck.stateFor(Delivery.PROMPT))
        assertEquals(TakeState.SENT, PromptDeck.stateFor(Delivery.STEER))
        assertEquals(TakeState.SENT, PromptDeck.stateFor(Delivery.ABORT_AND_PROMPT))
        assertEquals(TakeState.SENT, PromptDeck.stateFor(Delivery.CANCEL_AND_PROMPT))
        assertEquals(TakeState.CUED, PromptDeck.stateFor(Delivery.FOLLOW_UP))
        assertEquals(TakeState.CUED, PromptDeck.stateFor(Delivery.HOLD))
    }

    @Test fun theEffectSaysWhatThePressDoes() {
        assertEquals("runs now", PromptDeck.effect(DeckAction.SEND, idle, AgentKind.PI))
        assertEquals("said into the running turn", PromptDeck.effect(DeckAction.SEND, running(AgentKind.PI), AgentKind.PI))
        assertEquals("after this turn", PromptDeck.effect(DeckAction.CUE, running(AgentKind.PI), AgentKind.PI))
        assertEquals("stops the turn, then runs this", PromptDeck.effect(DeckAction.INTERRUPT, running(AgentKind.PI), AgentKind.PI))
        assertEquals("queued until the run ends", PromptDeck.effect(DeckAction.SEND, running(AgentKind.CODEX), AgentKind.CODEX))
        assertEquals(
            "stops codex, then runs this",
            PromptDeck.effect(DeckAction.INTERRUPT, running(AgentKind.CODEX), AgentKind.CODEX),
        )
    }

    @Test fun theHintNamesTheAgentAndWhatItCanTake() {
        val hint = PromptDeck.hint(AgentKind.PI, idle)
        assertEquals(true, hint.contains("pi"))
        assertEquals(true, PromptDeck.hint(AgentKind.CODEX, idle).contains("one prompt at a time"))
        assertEquals(true, PromptDeck.hint(AgentKind.PI, running(AgentKind.PI)).contains("steers"))
        assertEquals(true, PromptDeck.hint(AgentKind.CODEX, running(AgentKind.PI)).contains("queue"))
    }

    @Test fun onlyPiIsSteerable() {
        assertEquals(true, AgentKind.PI.steerable)
        for (agent in listOf(AgentKind.CLAUDE_CODE, AgentKind.CODEX, AgentKind.HERMES, AgentKind.CUSTOM)) {
            assertEquals("$agent", false, agent.steerable)
        }
    }

    @Test fun everyDeckAgentHasAShortChipName() {
        for (agent in listOf(AgentKind.HERMES, AgentKind.PI, AgentKind.CLAUDE_CODE, AgentKind.CODEX)) {
            assertEquals(true, agent.short.isNotBlank())
        }
        assertEquals("hermes", AgentKind.HERMES.short)
        assertEquals("claude", AgentKind.CLAUDE_CODE.short)
    }

    // endregion
}
