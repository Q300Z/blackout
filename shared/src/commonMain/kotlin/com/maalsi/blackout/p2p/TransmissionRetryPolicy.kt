package com.maalsi.blackout.p2p

/**
 * P4d — automatic retry policy for locally-composed transmissions (private
 * message / alert) that failed because every mesh link was down at send time
 * (phone asleep: Wi-Fi Direct group torn down, BLE scan throttled by Doze…).
 *
 * Before P4d such a job died in the terminal FAILED state and the message was
 * silently lost unless the user noticed and pressed "Retry". The queue now
 * parks the job in the non-terminal WAITING state and asks this policy for the
 * next attempt delay; the engine's retry supervisor re-enqueues it when the
 * delay elapses — or immediately when the Wi-Fi Direct link comes back up.
 *
 * Pure policy (no coroutines, no clock): [nextDelayMs] returns the delay for
 * the next attempt or `null` when the retry budget is spent (the job then goes
 * to FAILED and stays manually retryable from the Transmissions screen).
 */
object TransmissionRetryPolicy {

    /**
     * Kinds that are auto-retried: user-visible, locally-composed work only.
     * RELAY self-heals through the epidemic (other peers rebroadcast the same
     * alert/message); PRESENCE is a handshake, not user data.
     */
    val retryableKinds: Set<TransmissionKind> =
        setOf(TransmissionKind.MESSAGE, TransmissionKind.ALERT)

    /** Exponential backoff base, in milliseconds (first retry delay). */
    const val BASE_DELAY_MS = 5_000L

    /** Upper bound for a single retry delay: 60 s. */
    const val MAX_DELAY_MS = 60_000L

    /**
     * Maximum number of automatic retries before giving up (job → FAILED).
     * With the backoff below (5 s, 10 s, 20 s, 40 s, then 60 s) this covers
     * roughly 9½ minutes of outage — long enough for a Doze episode, short
     * enough that a truly dead mesh surfaces as FAILED instead of spinning.
     */
    const val MAX_AUTO_RETRIES = 12

    /** Delay before attempt [attempt] (1-based): 5 s, 10 s, 20 s, 40 s, 60 s, 60 s… */
    fun delayMs(attempt: Int): Long {
        require(attempt >= 1) { "attempt must be >= 1" }
        val shift = (attempt - 1).coerceAtMost(4) // cap the shift → no overflow
        return (BASE_DELAY_MS shl shift).coerceAtMost(MAX_DELAY_MS)
    }

    /**
     * Delay before attempt [attempt] (1-based), or `null` when the attempt
     * budget is exhausted (the caller should fail the job for good).
     */
    fun nextDelayMs(attempt: Int): Long? =
        if (attempt in 1..MAX_AUTO_RETRIES) delayMs(attempt) else null
}