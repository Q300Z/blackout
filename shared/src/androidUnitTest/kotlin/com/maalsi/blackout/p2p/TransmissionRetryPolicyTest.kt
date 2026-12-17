package com.maalsi.blackout.p2p

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * P4d — pure retry policy for WAITING (parked) transmissions. Pins the
 * backoff sequence (5 s → 10 s → 20 s → 40 s → 60 s cap), the retry budget
 * (null after MAX_AUTO_RETRIES → the job fails for good and stays manually
 * retryable), and the set of kinds that are auto-retried.
 */
class TransmissionRetryPolicyTest {

    @Test
    fun backoffGrowsExponentiallyThenCapsAtSixtySeconds() {
        assertEquals(5_000L, TransmissionRetryPolicy.delayMs(1))
        assertEquals(10_000L, TransmissionRetryPolicy.delayMs(2))
        assertEquals(20_000L, TransmissionRetryPolicy.delayMs(3))
        assertEquals(40_000L, TransmissionRetryPolicy.delayMs(4))
        assertEquals(60_000L, TransmissionRetryPolicy.delayMs(5))
        // Never beyond the cap, even for far-out attempts (no overflow).
        assertEquals(60_000L, TransmissionRetryPolicy.delayMs(50))
        assertEquals(60_000L, TransmissionRetryPolicy.delayMs(1_000))
    }

    @Test
    fun nextDelayIsNullOnceTheRetryBudgetIsSpent() {
        // Last allowed retry: attempt 12.
        assertEquals(60_000L, TransmissionRetryPolicy.nextDelayMs(12))
        assertNull(TransmissionRetryPolicy.nextDelayMs(13))
        assertNull(TransmissionRetryPolicy.nextDelayMs(99))
    }

    @Test
    fun onlyUserVisibleKindsAreAutoRetried() {
        // MESSAGE / ALERT: locally-composed, user-visible → auto-retry.
        assertTrue(TransmissionKind.MESSAGE in TransmissionRetryPolicy.retryableKinds)
        assertTrue(TransmissionKind.ALERT in TransmissionRetryPolicy.retryableKinds)
        // RELAY self-heals through the epidemic; PRESENCE is a handshake.
        assertTrue(TransmissionKind.RELAY !in TransmissionRetryPolicy.retryableKinds)
        assertTrue(TransmissionKind.PRESENCE !in TransmissionRetryPolicy.retryableKinds)
    }
}