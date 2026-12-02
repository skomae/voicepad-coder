package com.voicepad.app.coder

/**
 * What handling one utterance must do. Decided by [UtteranceRouter] from the
 * intent and the small amount of state that matters, so the whole routing
 * table is testable on the JVM without a Context, a workspace or a device.
 */
sealed interface UtteranceAction {
    /** A new project from these words (already sharpened, when a model wrote them). */
    data class CreateApp(val idea: String) : UtteranceAction

    /** Work in a repo; [target] null means "the focused project's own repo". */
    data class OpenRepo(val target: String?) : UtteranceAction

    /** Write a note into the project's notes, plus a screenshot when asked. */
    data class Observe(val note: String, val screenshot: Boolean) : UtteranceAction

    /** Grab the screen and file it with the focused project. */
    object Screenshot : UtteranceAction

    data class Build(val branch: String?) : UtteranceAction

    object Install : UtteranceAction

    object Halt : UtteranceAction

    /** The agent is mid-run: this utterance waits in the steering queue. */
    data class QueueSteering(val text: String) : UtteranceAction

    /**
     * More work for a session that already exists: the words go back to the
     * agent with its context intact, instead of becoming a note about the app.
     */
    data class FollowUp(val text: String) : UtteranceAction

    /** "what's it doing": answer from the run's own events. Starts nothing. */
    object Status : UtteranceAction

    /** No project is focused, so nothing can be observed, built or installed. */
    object NeedProject : UtteranceAction

    /** "stop" with nothing running. */
    object NothingRunning : UtteranceAction
}

/** The only state the routing table looks at. */
data class RoutingContext(
    val hasFocusedProject: Boolean = false,
    val hasRepo: Boolean = false,
    /** A run is live on the focused project (the agent owns the task). */
    val running: Boolean = false,
    /** A tmux session exists but is idle: it can take a follow-up. */
    val liveSession: Boolean = false,
    /** The coder is visibly observing an app: plain speech is a note about it. */
    val observing: Boolean = false,
)

/**
 * The routing table for [CoderController.handleUtterance].
 *
 * The one rule that shapes it: while a run is live, anything meant for the
 * agent becomes a steering item instead of a new prompt — that is what keeps
 * "the button is clipped" from throwing away the task in progress. Explicit
 * commands (stop) and explicit new work (a new app, another repo) still act
 * straight away.
 */
object UtteranceRouter {

    fun route(intent: VoiceIntent, context: RoutingContext, raw: String = ""): UtteranceAction {
        // The utterance as the listener should see it in the steering row.
        val words = raw.trim().ifBlank { intent.toString() }
        return when (intent) {
            is VoiceIntent.Halt ->
                if (context.running || context.liveSession) UtteranceAction.Halt else UtteranceAction.NothingRunning

            // A check-in reads, it never starts anything.
            is VoiceIntent.Status ->
                if (!context.hasFocusedProject) UtteranceAction.NeedProject
                else if (context.running || context.liveSession) UtteranceAction.Status
                else UtteranceAction.NothingRunning

            is VoiceIntent.NewApp -> UtteranceAction.CreateApp(intent.idea)

            is VoiceIntent.OpenRepo -> when {
                intent.target != null -> UtteranceAction.OpenRepo(intent.target)
                context.hasFocusedProject || context.hasRepo -> UtteranceAction.OpenRepo(null)
                else -> UtteranceAction.NeedProject
            }

            is VoiceIntent.Screenshot ->
                if (context.hasFocusedProject) UtteranceAction.Screenshot else UtteranceAction.NeedProject

            is VoiceIntent.Observe -> when {
                !context.hasFocusedProject -> UtteranceAction.NeedProject
                context.running -> UtteranceAction.QueueSteering(words)
                else -> UtteranceAction.Observe(intent.note, intent.screenshot)
            }

            is VoiceIntent.Build -> when {
                !context.hasFocusedProject -> UtteranceAction.NeedProject
                context.running -> UtteranceAction.QueueSteering(words)
                else -> UtteranceAction.Build(intent.branch)
            }

            is VoiceIntent.Install -> when {
                !context.hasFocusedProject -> UtteranceAction.NeedProject
                context.running -> UtteranceAction.QueueSteering(words)
                else -> UtteranceAction.Install
            }

            // Something said plainly. While the agent works it steers; once the
            // session is merely held, it is more work for the same session —
            // unless the coder is in Observe, where plain speech is a note.
            is VoiceIntent.Chat -> when {
                !context.hasFocusedProject -> UtteranceAction.NeedProject
                context.running -> UtteranceAction.QueueSteering(intent.text)
                context.liveSession && !context.observing -> UtteranceAction.FollowUp(intent.text)
                else -> UtteranceAction.Observe(intent.text, false)
            }
        }
    }
}

/**
 * Which words actually reach the agent for an idea: the model's brief when it
 * exists, came from the model, and the user hasn't said "use my words".
 */
object Ideas {
    fun toSend(draft: String, spec: Spec?, escaped: Boolean): String =
        spec?.takeIf { it.usedModel && !escaped }?.text ?: draft
}

/** The four states a project card can show, and nothing else. */
enum class ProjectPhase(val label: String) {
    DRAFT("draft"),
    RUNNING("agent running"),
    BUILT("built"),
    READY("waiting to install"),
    FAILED("failed"),
}

/**
 * Projects only carry a free-text [CoderProject.status]; the card needs one of
 * four chips. Derived here (pure) so the card and the list agree, and so the
 * mapping is testable.
 */
object ProjectStatuses {

    fun phase(busy: Boolean, status: String, hasApk: Boolean, built: Boolean): ProjectPhase = when {
        busy -> ProjectPhase.RUNNING
        hasApk -> ProjectPhase.READY
        built -> ProjectPhase.BUILT
        status.contains("fail", ignoreCase = true) ||
            status.contains("error", ignoreCase = true) ||
            status.contains("could not", ignoreCase = true) -> ProjectPhase.FAILED
        else -> ProjectPhase.DRAFT
    }

    /** True when [status] reads as "the agent finished a task here". */
    fun looksBuilt(status: String): Boolean =
        status.startsWith("Vibed", ignoreCase = true) ||
            status.startsWith("Built", ignoreCase = true) ||
            status.startsWith("Exported", ignoreCase = true) ||
            status.startsWith("Working in", ignoreCase = true) ||
            status.startsWith("Installed", ignoreCase = true) ||
            status.startsWith("installed", ignoreCase = false)
}
