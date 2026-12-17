package com.maalsi.blackout.p2p

/**
 * Audit cause #8 — advertising duty cycle.
 *
 * The mesh advertising set used to run permanently at the LOW_LATENCY
 * 100 ms interval, even on a device sitting idle in a pocket: every device
 * burned radio on the busiest possible cadence 24/7. This policy backs the
 * controller-side advertising interval off when the mesh is idle and snaps
 * back to fast advertising on any traffic:
 *
 *   100 ms → 250 ms → 1 s → 2.5 s  (capped),
 *   reset to 100 ms on the first inbound chunk or broadcast after idle.
 *
 * The ladder advances one step per [ADVANCE_IDLE_MS] of silence since the
 * last traffic (inbound advertisement, own broadcast, or PRESENCE burst),
 * so a busy mesh never leaves the fast interval and an idle device reaches
 * its minimum duty cycle ~6 s after its last heard peer.
 *
 * The interval is applied by the transport to the RUNNING advertising set
 * ([BleTransport.applyAdvertisingIntervalMs]); the set itself is never
 * stopped — a peer scanning at any time still discovers this device (worst
 * case one advertisement per 2.5 s, well inside the 15 s PRESENCE interval).
 *
 * Pure logic, unit-tested in `AdvertiseSchedulerTest`.
 */
class AdvertiseScheduler(
    private val stepsMs: LongArray = DEFAULT_STEPS_MS,
    private val advanceIdleMs: Long = ADVANCE_IDLE_MS,
) {
    private var stepIndex = 0
    private var lastTrafficMs = 0L

    /** Any traffic (inbound chunk, broadcast start/end): reset to fast. */
    fun onTraffic(nowMs: Long) {
        stepIndex = 0
        lastTrafficMs = nowMs
    }

    /**
     * Current advertising interval for [nowMs]: the fast interval while
     * idle time is below the first rung, then one step up per [advanceIdleMs]
     * of continued silence, capped at the slowest interval. Monotonic between
     * traffic events (an interval never regresses while idle).
     */
    fun intervalMs(nowMs: Long): Long {
        val idle = nowMs - lastTrafficMs
        while (stepIndex + 1 < stepsMs.size && idle >= (stepIndex + 1) * advanceIdleMs) {
            stepIndex++
        }
        return stepsMs[stepIndex]
    }

    /** True when the policy currently sits at the slowest (idle) interval. */
    fun isAtIdleInterval(): Boolean = stepIndex == stepsMs.size - 1

    companion object {
        /** Fast interval (matches the LOW_LATENCY 160 × 0.625 ms advertising set). */
        const val FAST_INTERVAL_MS = 100L

        /** Slowest interval an idle device advertises at. */
        const val IDLE_INTERVAL_MS = 2_500L

        /** Idle time between two ladder rungs. */
        const val ADVANCE_IDLE_MS = 2_000L

        /** The backoff ladder: 100 ms → 250 ms → 1 s → 2.5 s. */
        val DEFAULT_STEPS_MS = longArrayOf(FAST_INTERVAL_MS, 250L, 1_000L, IDLE_INTERVAL_MS)
    }
}