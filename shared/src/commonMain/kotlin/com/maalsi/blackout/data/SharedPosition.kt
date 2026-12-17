package com.maalsi.blackout.data

/**
 * One position point received from (or meant for) a peer. [fingerprint] is
 * the X25519 key fingerprint of the reporting device, [tsEpochSec] the
 * timestamp carried in the marker (seconds since the epoch).
 *
 * [typed] (security fix #4) is true when the report arrived through a LEGACY
 * `[LOC]lat,lon,ts` marker (no v2 version token) — the admin "Shared
 * positions" view renders a discreet "typed" badge on those points.
 *
 * Lives in `shared` (was app-only) so the retention rules are unit-testable.
 */
data class SharedPosition(
    val fingerprint: String,
    val lat: Double,
    val lon: Double,
    val tsEpochSec: Long,
    val name: String?,
    val typed: Boolean = false,
)

/** Retention window bounds shared by [retained] (see TracerStore). */
const val TRACER_MAX_AGE_MS: Long = 24 * 60 * 60_000L
const val TRACER_MAX_FUTURE_SKEW_MS: Long = 60 * 60_000L

/** Security fix #4: hard cap on stored positions — newest-first LRU eviction. */
const val TRACER_MAX_ENTRIES: Int = 100

/**
 * Retention filter for a list of [SharedPosition]s, applied on every read
 * and write by the app-side TracerStore:
 *  1. purge entries older than 24 h (or stamped more than 1 h in the future —
 *     peer clocks are untrusted input);
 *  2. hard cap: keep the [TRACER_MAX_ENTRIES] NEWEST entries (LRU eviction by
 *     timestamp), so a misbehaving peer can never grow the store unbounded.
 */
fun List<SharedPosition>.retained(
    nowMs: Long,
    maxAgeMs: Long = TRACER_MAX_AGE_MS,
    maxFutureSkewMs: Long = TRACER_MAX_FUTURE_SKEW_MS,
    maxEntries: Int = TRACER_MAX_ENTRIES,
): List<SharedPosition> = filter { entry ->
    val tsMs = entry.tsEpochSec * 1_000L
    nowMs - tsMs in -maxFutureSkewMs..maxAgeMs
}.sortedByDescending { it.tsEpochSec }.take(maxEntries)