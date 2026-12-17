package com.maalsi.blackout.p2p

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Review §7 point 6 — terminal-job eviction. Jobs hold their whole envelope;
 * on a chatty mesh the epidemic RELAY items alone would grow the store
 * unbounded. These tests pin the policy: age-based expiry of DONE/FAILED,
 * cap-based eviction of the OLDEST terminal jobs first, active jobs never
 * evicted, visible list kept consistent, retry still working.
 */
class TransmissionQueueTest {

    private var now = 0L

    private fun queue() = TransmissionQueue(nowMs = { now })

    @Test
    fun terminalJobsExpireAfterTheRetentionWindow() = runTest {
        val queue = queue()
        val old = queue.enqueue(TransmissionKind.ALERT, "old", ByteArray(4), 1_000)
        queue.complete(old)
        assertTrue(old in queue.retainedJobs())

        // Past the retention window: the next mutation evicts the stale job.
        now = TransmissionQueue.TERMINAL_RETENTION_MS + 1
        queue.enqueue(TransmissionKind.ALERT, "new", ByteArray(4), 1_000)

        assertFalse(old in queue.retainedJobs())
        assertEquals(1, queue.retainedJobs().size)
    }

    @Test
    fun evictedTerminalJobsLeaveTheVisibleList() = runTest {
        val queue = queue()
        val id = queue.enqueue(TransmissionKind.ALERT, "old", ByteArray(4), 1_000)
        queue.complete(id)
        assertTrue(queue.items.value.any { it.id == id })

        now = TransmissionQueue.TERMINAL_RETENTION_MS + 1
        queue.enqueue(TransmissionKind.ALERT, "new", ByteArray(4), 1_000)

        assertTrue(queue.items.value.none { it.id == id }, "UI and store stay consistent")
    }

    @Test
    fun activeJobsSurviveTheCapEvenWhenExceeded() = runTest {
        val queue = queue()
        // 150 QUEUED jobs: over the cap, but none is terminal — nothing may
        // be evicted (they hold work that has not run yet).
        repeat(150) { queue.enqueue(TransmissionKind.ALERT, "job-$it", ByteArray(4), 1_000) }
        assertEquals(150, queue.retainedJobs().size)
    }

    @Test
    fun capEvictsOldestTerminalJobsFirstAndKeepsActiveOnes() = runTest {
        val queue = queue()
        // 60 terminal + 60 active jobs → 120 > MAX_JOBS (100).
        val terminal = (1..60).map {
            queue.enqueue(TransmissionKind.RELAY, "relay-$it", ByteArray(4), 1_000)
        }
        terminal.forEach { queue.complete(it) }
        val active = (1..60).map {
            queue.enqueue(TransmissionKind.ALERT, "alert-$it", ByteArray(4), 1_000)
        }

        val retained = queue.retainedJobs()
        assertEquals(TransmissionQueue.MAX_JOBS, retained.size)
        assertTrue(retained.containsAll(active), "active jobs are never evicted")
        // The 20 oldest terminal jobs went first; the rest survive.
        assertTrue(terminal.take(20).none { it in retained })
        assertTrue(terminal.last() in retained)
    }

    @Test
    fun retryStillWorksForRetainedFailedJobs() = runTest {
        val queue = queue()
        val id = queue.enqueue(TransmissionKind.ALERT, "x", ByteArray(4), 1_000)
        queue.fail(id)

        assertTrue(queue.retry(id))
        val job = queue.take()
        assertEquals(TransmissionState.QUEUED, job.state)
        assertEquals(1, job.attempts)
    }
}