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

    // ---- P4d — WAITING (parked) state & automatic retry ----

    @Test
    fun scheduleRetryParksJobAsNonTerminalWaiting() = runTest {
        val queue = queue()
        val id = queue.enqueue(TransmissionKind.MESSAGE, "x", ByteArray(4), 1_000)
        assertTrue(queue.scheduleRetry(id, retryAtMs = 10_000))

        val item = queue.items.value.first { it.id == id }
        assertEquals(TransmissionState.WAITING, item.state)
        assertEquals(10_000L, item.retryAtMs)
        // attempts counts ACTUAL send attempts — parking must not bump it
        // (the engine asks for delay(attempts + 1) = next attempt's delay).
        assertEquals(0, item.attempts)
        assertFalse(item.isFinished)
    }

    @Test
    fun scheduleRetryRejectsTerminalJobs() = runTest {
        val queue = queue()
        val id = queue.enqueue(TransmissionKind.ALERT, "x", ByteArray(4), 1_000)
        queue.fail(id)
        assertFalse(queue.scheduleRetry(id, retryAtMs = 10_000))
    }

    @Test
    fun waitingJobsAreRetriedOnlyWhenBackoffElapses() = runTest {
        val queue = queue()
        val id = queue.enqueue(TransmissionKind.MESSAGE, "x", ByteArray(4), 1_000)
        queue.scheduleRetry(id, retryAtMs = 10_000)

        // Too early: nothing re-enqueued.
        now = 9_999
        assertEquals(0, queue.retryDueWaiting(force = false))

        // Due: re-enqueued as QUEUED with attempts bumped (one send made).
        now = 10_000
        assertEquals(1, queue.retryDueWaiting(force = false))
        val job = queue.take()
        assertEquals(TransmissionState.QUEUED, job.state)
        assertEquals(1, job.attempts)
    }

    @Test
    fun forcedRetryIgnoresBackoffWhenTheLinkComesBack() = runTest {
        val queue = queue()
        val id = queue.enqueue(TransmissionKind.MESSAGE, "x", ByteArray(4), 1_000)
        queue.scheduleRetry(id, retryAtMs = 10_000)

        // Wi-Fi Direct link is back before the backoff elapsed → retry now.
        now = 0
        assertEquals(1, queue.retryDueWaiting(force = true))
        assertEquals(TransmissionState.QUEUED, queue.take().state)
    }

    @Test
    fun manualRetryWorksFromWaitingState() = runTest {
        val queue = queue()
        val id = queue.enqueue(TransmissionKind.ALERT, "x", ByteArray(4), 1_000)
        queue.scheduleRetry(id, retryAtMs = 10_000)

        assertTrue(queue.retry(id))
        assertEquals(1, queue.take().attempts)
    }

    @Test
    fun waitingJobsSurviveProcessDeathViaPersistence() = runTest {
        var saved: List<PersistedTransmission> = emptyList()
        val persistence = object : QueuePersistence {
            override suspend fun load(): List<PersistedTransmission> = saved
            override suspend fun save(jobs: List<PersistedTransmission>) {
                saved = jobs
            }
        }
        val queue = TransmissionQueue(nowMs = { now }, persistence = persistence)
        val id = queue.enqueue(TransmissionKind.MESSAGE, "x", ByteArray(4), 1_000)
        queue.scheduleRetry(id, retryAtMs = 10_000)

        // WAITING is non-terminal → it is in the persisted snapshot.
        assertEquals(1, saved.size)
        assertEquals(TransmissionKind.MESSAGE, saved[0].kind)

        // A fresh process restores it and re-enters the channel as QUEUED
        // (immediate retry at startup; retryAtMs is re-derived from there).
        val restarted = TransmissionQueue(nowMs = { now }, persistence = persistence)
        restarted.restore()
        assertEquals(TransmissionState.QUEUED, restarted.take().state)
    }
}