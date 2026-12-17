package com.maalsi.blackout.p2p

/**
 * Audit fix 1 — restart supervision policy for the inbound scan flow.
 *
 * When [BleTransport.inbound] ends (platform stopped the scan, flow
 * completed, transient error), the engine re-arms it with an exponential
 * backoff: 1 s → 2 s → 4 s … capped at [MAX_DELAY_MS]. A scan that stayed
 * healthy for [HEALTHY_RESET_MS] of real advertisement traffic resets the
 * ladder, so a one-off blip after a long healthy run retries quickly again.
 *
 * Pure functions, unit-tested in `ScanBackoffTest`.
 */
object ScanBackoff {

    /** First retry delay (and the base of the doubling ladder). */
    const val BASE_DELAY_MS = 1_000L

    /** Upper bound of the backoff ladder. */
    const val MAX_DELAY_MS = 30_000L

    /** This much healthy traffic resets the failure ladder to zero. */
    const val HEALTHY_RESET_MS = 60_000L

    /**
     * Fixed retry interval for [ScanUnavailableException] (scan refused:
     * permissions, Bluetooth off, location services off…). The platform
     * state will not fix itself in a second, so no exponential ladder —
     * just a calm 10 s re-check with a visible status.
     */
    const val SCAN_UNAVAILABLE_RETRY_MS = 10_000L

    /** Delay before retry number [failures] (1-based): 1 s, 2 s, 4 s … ≤ 30 s. */
    fun delayMs(failures: Int): Long {
        if (failures <= 1) return BASE_DELAY_MS
        val shift = (failures - 1).coerceAtMost(20) // guard against overflow
        val candidate = BASE_DELAY_MS shl shift
        return if (candidate in 1 until MAX_DELAY_MS) candidate else MAX_DELAY_MS
    }

    /**
     * Failure count after the scan flow ended: reset to zero when at least
     * [HEALTHY_RESET_MS] passed since the last inbound advertisement
     * (healthy run), otherwise grow the ladder by one.
     */
    fun failuresAfterScanEnd(previousFailures: Int, lastActivityMs: Long, nowMs: Long): Int =
        if (nowMs - lastActivityMs >= HEALTHY_RESET_MS) 0 else previousFailures + 1
}