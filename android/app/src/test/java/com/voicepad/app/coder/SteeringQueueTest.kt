package com.voicepad.app.coder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SteeringQueueTest {

    private var clock = 1_000L

    private fun queue(timeoutMillis: Long = 6_000L) = SteeringQueue(timeoutMillis) { clock }

    @Test fun addKeepsArrivalOrderAndHandsOutRisingIds() {
        val q = queue()
        clock = 1_000L
        val first = q.add("add a dark mode")
        clock = 1_400L
        val second = q.add("and keep the list sorted")
        clock = 1_500L
        val third = q.add("also a share button")

        assertTrue(first.id < second.id)
        assertTrue(second.id < third.id)
        assertEquals(listOf(first, second, third), q.pending())
        assertEquals(1_000L, first.addedAtMillis)
        assertEquals(1_400L, second.addedAtMillis)
    }

    @Test fun blankTextIsIgnored() {
        val q = queue()
        val blank = q.add("   ")
        assertTrue(q.pending().isEmpty())
        assertEquals(0L, blank.id)
        assertEquals("", blank.text)

        q.add("\n\t ")
        assertTrue(q.pending().isEmpty())
        assertTrue(q.isEmpty())
    }

    @Test fun textIsTrimmed() {
        val q = queue()
        val added = q.add("  make it faster  ")
        assertEquals("make it faster", added.text)
        assertEquals("make it faster", q.pending().single().text)
    }

    @Test fun remainingCountsDownAndNeverGoesNegative() {
        val q = queue(timeoutMillis = 6_000L)
        val item = q.add("go left instead")

        assertEquals(6_000L, q.remainingMillis(item.id))
        clock = 1_500L
        assertEquals(5_500L, q.remainingMillis(item.id))
        clock = 6_999L
        assertEquals(1L, q.remainingMillis(item.id))
        clock = 7_000L
        assertEquals(0L, q.remainingMillis(item.id))
        // Long past due but not polled yet: still 0, never negative.
        clock = 99_000L
        assertEquals(0L, q.remainingMillis(item.id))
    }

    @Test fun anItemExpiresExactlyAtTheTimeout() {
        val q = queue(timeoutMillis = 6_000L)
        val item = q.add("expire me")

        // One millisecond short: still pending, still deliverable by gesture.
        clock = 6_999L
        assertTrue(q.expireDue().isEmpty())
        assertEquals(1, q.pending().size)

        // remaining() hits 0 exactly when the wait is over.
        clock = 7_000L
        assertEquals(0L, q.remainingMillis(item.id))
        assertEquals(listOf(item), q.expireDue())
        assertTrue(q.pending().isEmpty())
        // Expiring removes it: it can't be delivered twice.
        assertTrue(q.expireDue().isEmpty())
        assertEquals(0L, q.remainingMillis(item.id))
    }

    @Test fun expireDueReturnsOnlyFinishedItemsInArrivalOrder() {
        val q = queue(timeoutMillis = 6_000L)
        clock = 1_000L
        val first = q.add("first")
        clock = 1_200L
        val second = q.add("second")
        clock = 3_000L
        val third = q.add("third")

        clock = 7_300L // first (6.3 s) and second (6.1 s) are due; third has 1.7 s left
        assertEquals(listOf(first, second), q.expireDue())
        assertEquals(listOf(third), q.pending())
        assertEquals(1_700L, q.remainingMillis(third.id))

        clock = 9_000L
        assertEquals(listOf(third), q.expireDue())
        assertTrue(q.isEmpty())
    }

    @Test fun dismissRemovesTheItemAndReportsIt() {
        val q = queue()
        val item = q.add("never mind")
        assertEquals(Outcome.Dismissed, q.dismiss(item.id))
        assertTrue(q.pending().isEmpty())
        // Dismissed means gone for good: no queued follow-up later.
        clock += 60_000L
        assertTrue(q.expireDue().isEmpty())
        assertEquals(0L, q.remainingMillis(item.id))
    }

    @Test fun submitNowRemovesTheItemAndReportsAnInterrupt() {
        val q = queue()
        val item = q.add("stop and do this instead")
        val other = q.add("keep me")
        assertEquals(Outcome.Immediate, q.submitNow(item.id))
        assertEquals(listOf(other), q.pending())
        // Only the submitted item left the queue; the other still expires normally.
        clock += 60_000L
        assertEquals(listOf(other), q.expireDue())
    }

    @Test fun unknownIdsAreHarmless() {
        val q = queue()
        assertEquals(0L, q.remainingMillis(404L))
        assertEquals(Outcome.Dismissed, q.dismiss(404L))
        assertEquals(Outcome.Immediate, q.submitNow(404L))
        assertTrue(q.isEmpty())
    }

    @Test fun flushAllReturnsEverythingInOrderThenNothing() {
        val q = queue()
        val a = q.add("one")
        val b = q.add("two")
        val c = q.add("three")
        assertEquals(listOf(a, b, c), q.flushAll())
        assertTrue(q.isEmpty())
        assertTrue(q.expireDue().isEmpty())
        assertTrue(q.flushAll().isEmpty())
        assertEquals(0L, q.remainingMillis(a.id))
    }

    @Test fun aShortTimeoutAppliesToEveryItem() {
        val q = queue(timeoutMillis = 1_000L)
        val item = q.add("quick")
        clock = 1_999L
        assertTrue(q.expireDue().isEmpty())
        assertEquals(1L, q.remainingMillis(item.id))
        clock = 2_000L
        assertEquals(listOf(item), q.expireDue())
    }

    @Test fun defaultTimeoutIsSixSeconds() {
        assertEquals(6_000L, SteeringQueue.DEFAULT_TIMEOUT_MILLIS)
        assertEquals(6_000L, queue().timeoutMillis)
    }

    @Test fun queuedIsOnlyForTheCallerToReport() {
        // The queue itself never returns Queued; it hands the items back.
        val q = queue()
        q.add("late thought")
        clock += 10_000L
        val expired = q.expireDue()
        assertEquals(1, expired.size)
        assertFalse(expired.isEmpty())
        assertTrue(Outcome.Queued in Outcome.entries)
    }
}
