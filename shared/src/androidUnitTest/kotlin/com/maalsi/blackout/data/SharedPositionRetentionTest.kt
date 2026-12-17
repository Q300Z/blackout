package com.maalsi.blackout.data

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Security fix #4 — tracer retention ([List.retained]): purge entries older
 * than 24 h (and stamps more than 1 h in the future — peer clocks are
 * untrusted input), then hard-cap at the 100 NEWEST entries (LRU eviction by
 * timestamp) so a misbehaving peer can never grow the store unbounded.
 */
class SharedPositionRetentionTest {

    private val now = 1_766_000_000_000L // ms since epoch

    private fun pos(id: Int, tsMs: Long) = SharedPosition(
        fingerprint = "fp-$id",
        lat = 48.0,
        lon = 2.0,
        tsEpochSec = tsMs / 1_000L,
        name = null,
    )

    @Test
    fun purgesEntriesOlderThan24h() {
        val fresh = pos(1, now - 60_000)                 // 1 min old → kept
        val boundary = pos(2, now - TRACER_MAX_AGE_MS)   // exactly 24 h → kept (inclusive)
        val stale = pos(3, now - TRACER_MAX_AGE_MS - 1)  // 24 h + 1 ms → purged
        val week = pos(4, now - 7 * 24 * 3600_000L)      // a week old → purged
        val kept = listOf(fresh, boundary, stale, week).retained(now)
        assertEquals(listOf("fp-1", "fp-2"), kept.map { it.fingerprint })
    }

    @Test
    fun purgesFarFutureTimestamps() {
        val ok = pos(1, now + 30 * 60_000L) // 30 min skew → within budget, kept
        // NB: timestamps are stored in whole seconds, so the rejection case
        // must exceed the skew budget by at least 1 s to survive truncation.
        val far = pos(2, now + TRACER_MAX_FUTURE_SKEW_MS + 1_000)
        val kept = listOf(ok, far).retained(now)
        assertEquals(listOf("fp-1"), kept.map { it.fingerprint })
    }

    @Test
    fun capsAt100NewestEntries() {
        val many = (1..150).map { pos(it, now - it * 1_000L) } // 150 entries, 1 s apart
        val kept = many.retained(now)
        assertEquals(TRACER_MAX_ENTRIES, kept.size)
        assertEquals("fp-1", kept.first().fingerprint)   // newest kept
        assertEquals("fp-100", kept.last().fingerprint)  // oldest kept (fp-101..150 evicted)
    }

    @Test
    fun outputIsSortedNewestFirst() {
        val list = listOf(
            pos(1, now - 5_000),
            pos(2, now - 1_000),
            pos(3, now - 3_000),
        )
        assertEquals(
            listOf("fp-2", "fp-3", "fp-1"),
            list.retained(now).map { it.fingerprint },
        )
    }

    @Test
    fun emptyListStaysEmpty() {
        assertEquals(emptyList(), emptyList<SharedPosition>().retained(now))
    }

    @Test
    fun customBoundsAreRespected() {
        val p = pos(1, now - 10_000)
        assertEquals(0, listOf(p).retained(now, maxAgeMs = 5_000).size)
        assertEquals(1, listOf(p).retained(now, maxAgeMs = 20_000).size)
        assertEquals(0, listOf(p).retained(now, maxEntries = 0).size)
    }
}