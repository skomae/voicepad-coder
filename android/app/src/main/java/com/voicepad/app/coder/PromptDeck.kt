package com.voicepad.app.coder

/**
 * The prompt deck: every finished utterance becomes one take with its own
 * buttons, so nothing has to be gathered up in a text field and sent in one go.
 *
 * Pure Kotlin, no Android imports, so the routing rules can be tested without a
 * phone: [route] is the whole decision of what "send", "cue" and "interrupt"
 * mean against whatever is running right now.
 */

/** A button under a take. */
enum class DeckAction(val label: String) {
    SEND("send"),
    CUE("cue"),
    INTERRUPT("interrupt"),
}

/** Where a take stands once a button was pressed. */
enum class TakeState(val label: String) {
    /** Waiting for a decision. */
    HELD(""),
    /** Handed to the agent. */
    SENT("sent"),
    /** Waiting for the current turn (or run) to end. */
    CUED("cued"),
    /** Thrown away. */
    DROPPED("dropped"),
}

/** One transcribed instruction, with the agent it was spoken for. */
data class Take(
    val id: Long,
    val text: String,
    val at: Long,
    val agent: AgentKind,
    val state: TakeState = TakeState.HELD,
)

/** What pressing a button actually does. */
enum class Delivery {
    /** Hand it to the agent now (starting it when nothing is running). */
    PROMPT,

    /** pi only: say it to the running turn without interrupting it. */
    STEER,

    /** pi only: deliver it after the current turn, in the same session. */
    FOLLOW_UP,

    /** pi only: abort the turn, then run this instead. */
    ABORT_AND_PROMPT,

    /** One-shot agents: kill the run, then run this instead. */
    CANCEL_AND_PROMPT,

    /** Nothing can take it mid-run: hold it until the run ends. */
    HOLD,
}

/**
 * Who is on the other end right now.
 *
 * [agent] is the agent a live session belongs to (null: no session), [live] is
 * true when that session exists at all (pi: a tmux session; the others: nothing
 * to keep alive between prompts), and [running] is true only while a turn is
 * actually being worked on.
 */
data class DeckSession(
    val agent: AgentKind? = null,
    val live: Boolean = false,
    val running: Boolean = false,
)

object PromptDeck {

    /** How many takes the sheet keeps before the oldest fall off. */
    const val MAX_TAKES = 40

    /** One new take, trimmed. Blank speech adds nothing. */
    fun add(takes: List<Take>, id: Long, said: String, at: Long, agent: AgentKind): List<Take> {
        val text = said.trim()
        if (text.isEmpty()) return takes
        val next = takes + Take(id, text, at, agent)
        return if (next.size > MAX_TAKES) next.takeLast(MAX_TAKES) else next
    }

    /** Marks one take; unknown ids change nothing. */
    fun mark(takes: List<Take>, id: Long, state: TakeState): List<Take> =
        takes.map { if (it.id == id) it.copy(state = state) else it }

    /** Forgets one take. */
    fun drop(takes: List<Take>, id: Long): List<Take> = takes.filterNot { it.id == id }

    /** Re-targets the takes that haven't been acted on, when the deck's agent changes. */
    fun retarget(takes: List<Take>, agent: AgentKind): List<Take> =
        takes.map { if (it.state == TakeState.HELD) it.copy(agent = agent) else it }

    /**
     * Where [action] lands for [target] against [session].
     *
     * pi's RPC session is the only one that can be spoken into: `steer` folds
     * into the running turn, `follow_up` waits for it, `abort` ends it. Every
     * other agent is one process per prompt, so a take said while one is
     * running has nowhere to go but a queue.
     */
    fun route(action: DeckAction, session: DeckSession, target: AgentKind): Delivery {
        val same = session.live && session.agent == target
        val injectable = same && target.steerable
        return when (action) {
            // Nothing to interrupt is not an error: it just goes now.
            DeckAction.INTERRUPT -> when {
                !session.running -> Delivery.PROMPT
                injectable -> Delivery.ABORT_AND_PROMPT
                else -> Delivery.CANCEL_AND_PROMPT
            }
            DeckAction.SEND -> when {
                !session.running -> Delivery.PROMPT
                injectable -> Delivery.STEER
                else -> Delivery.HOLD
            }
            DeckAction.CUE -> when {
                !session.running -> Delivery.PROMPT
                injectable -> Delivery.FOLLOW_UP
                else -> Delivery.HOLD
            }
        }
    }

    /** How a take reads once [delivery] happened. */
    fun stateFor(delivery: Delivery): TakeState = when (delivery) {
        Delivery.PROMPT, Delivery.STEER, Delivery.ABORT_AND_PROMPT, Delivery.CANCEL_AND_PROMPT -> TakeState.SENT
        Delivery.FOLLOW_UP, Delivery.HOLD -> TakeState.CUED
    }

    /** What a press will do, said before it is pressed. One clause, no promises. */
    fun effect(action: DeckAction, session: DeckSession, target: AgentKind): String =
        when (route(action, session, target)) {
            Delivery.PROMPT -> "runs now"
            Delivery.STEER -> "said into the running turn"
            Delivery.FOLLOW_UP -> "after this turn"
            Delivery.ABORT_AND_PROMPT -> "stops the turn, then runs this"
            Delivery.CANCEL_AND_PROMPT -> "stops ${session.agent?.short ?: "the run"}, then runs this"
            Delivery.HOLD -> "queued until the run ends"
        }

    /**
     * The line under the agent chips: what this agent can take, in one sentence,
     * so the buttons are understood before the first press.
     */
    fun hint(target: AgentKind, session: DeckSession): String = when {
        session.running && session.agent == target && target.steerable ->
            "${target.short} is working: send steers it mid-turn, cue waits for the turn."
        session.running && session.agent == target ->
            "${target.short} is working: takes queue until it finishes."
        session.running ->
            "${session.agent?.short ?: "The agent"} is working: takes for ${target.short} queue until it ends."
        target.steerable -> "${target.short} keeps one session per repo — send, cue and interrupt all land in it."
        else -> "${target.short} runs one prompt at a time; send and cue both wait for the run to end."
    }
}
