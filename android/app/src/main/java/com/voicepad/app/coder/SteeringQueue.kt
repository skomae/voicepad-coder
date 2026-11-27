package com.voicepad.app.coder

/**
 * What happened to a steering utterance.
 *
 * [Queued] is never returned by [SteeringQueue] itself: an item that expires
 * is handed back by [SteeringQueue.expireDue] and becomes a non-interrupting
 * follow-up. [Immediate] and [Dismissed] come from the two gestures.
 */
enum class Outcome { Dismissed, Immediate, Queued }

/** One utterance spoken while the agent was running. */
data class Steer(
    val id: Long,
    val text: String,
    val addedAtMillis: Long,
)

/**
 * Holds utterances spoken while the agent is mid-run, until one of three
 * things happens: the speaker swipes right ([submitNow], interrupt the run),
 * swipes left ([dismiss]), or the wait runs out ([expireDue] — delivered as a
 * queued follow-up, not an interruption).
 *
 * An item lives at most [timeoutMillis]. The UI polls [expireDue] (e.g. every
 * ~100 ms or on each frame) and turns what comes back into follow-ups; until
 * then [remainingMillis] says how long is left.
 *
 * Pure Kotlin and deliberately single-threaded: the clock is injectable for
 * tests, there are no Android imports, and every mutator removes what it
 * returns, so an utterance is delivered exactly once — whoever removes it
 * first (a swipe or a poll) owns it.
 */
class SteeringQueue(
    val timeoutMillis: Long = DEFAULT_TIMEOUT_MILLIS,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val items = ArrayList<Steer>()
    private var nextId = 1L

    /**
     * Enqueues [text] (trimmed) and returns the item. Blank text is ignored:
     * nothing is queued, and the returned [Steer] has id 0 so it can't be
     * mistaken for a pending one.
     */
    @Synchronized
    fun add(text: String): Steer {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return Steer(id = 0L, text = "", addedAtMillis = now())
        val steer = Steer(id = nextId++, text = trimmed, addedAtMillis = now())
        items += steer
        return steer
    }

    /** Everything still waiting, in the order it was spoken. */
    @Synchronized
    fun pending(): List<Steer> = items.toList()

    /**
     * How long [id] has left before it becomes a queued follow-up, never
     * negative and never more than [timeoutMillis]. 0 when the id isn't
     * pending (already dismissed, submitted, expired — or blank text).
     */
    @Synchronized
    fun remainingMillis(id: Long): Long {
        if (timeoutMillis <= 0L) return 0L
        val item = items.firstOrNull { it.id == id } ?: return 0L
        return (timeoutMillis - (now() - item.addedAtMillis)).coerceIn(0L, timeoutMillis)
    }

    /** Swipe left: the item is dropped without being sent. */
    @Synchronized
    fun dismiss(id: Long): Outcome {
        items.removeAll { it.id == id }
        return Outcome.Dismissed
    }

    /** Swipe right: the item is handed over for immediate interruption of the run. */
    @Synchronized
    fun submitNow(id: Long): Outcome {
        items.removeAll { it.id == id }
        return Outcome.Immediate
    }

    /**
     * Removes and returns the items whose wait is over — `now - addedAt >=
     * timeoutMillis`, so an item is due exactly when [remainingMillis] reaches
     * 0 — in the order they were spoken. Empty when nothing is due.
     */
    @Synchronized
    fun expireDue(): List<Steer> {
        if (items.isEmpty()) return emptyList()
        val at = now()
        val due = ArrayList<Steer>()
        val keep = ArrayList<Steer>(items.size)
        for (item in items) {
            if (at - item.addedAtMillis >= timeoutMillis) due += item else keep += item
        }
        if (due.isEmpty()) return emptyList()
        items.clear()
        items.addAll(keep)
        return due
    }

    /** Everything left, for app teardown (the caller sends it as a queued follow-up). */
    @Synchronized
    fun flushAll(): List<Steer> {
        if (items.isEmpty()) return emptyList()
        val all = items.toList()
        items.clear()
        return all
    }

    /** Nothing is pending. */
    @Synchronized
    fun isEmpty(): Boolean = items.isEmpty()

    companion object {
        /** Long enough to finish a thought, short enough not to hold the run up. */
        const val DEFAULT_TIMEOUT_MILLIS = 6_000L
    }
}
