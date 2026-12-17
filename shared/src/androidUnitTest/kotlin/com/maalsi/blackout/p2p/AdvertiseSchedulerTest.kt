package com.maalsi.blackout.p2p

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Audit cause #8 — advertising duty-cycle ladder (pure logic). */
class AdvertiseSchedulerTest {

    @Test
    fun startsAtTheFastInterval() {
        val scheduler = AdvertiseScheduler()
        assertEquals(AdvertiseScheduler.FAST_INTERVAL_MS, scheduler.intervalMs(0))
        assertFalse(scheduler.isAtIdleInterval())
    }

    @Test
    fun walksDownOneStepPerIdleWindow() {
        val scheduler = AdvertiseScheduler()
        scheduler.onTraffic(0)
        assertEquals(100L, scheduler.intervalMs(1_999)) // below the first rung
        assertEquals(250L, scheduler.intervalMs(2_000)) // first rung
        assertEquals(250L, scheduler.intervalMs(3_999))
        assertEquals(1_000L, scheduler.intervalMs(4_000)) // second rung
        assertEquals(2_500L, scheduler.intervalMs(6_000)) // third rung = cap
        assertEquals(2_500L, scheduler.intervalMs(600_000)) // stays capped
        assertTrue(scheduler.isAtIdleInterval())
    }

    @Test
    fun trafficSnapsBackToFastAndRestartsTheClock() {
        val scheduler = AdvertiseScheduler()
        scheduler.onTraffic(0)
        scheduler.intervalMs(60_000) // walk all the way down
        assertTrue(scheduler.isAtIdleInterval())

        scheduler.onTraffic(60_000) // any traffic resets the ladder
        assertEquals(AdvertiseScheduler.FAST_INTERVAL_MS, scheduler.intervalMs(60_000))
        // The idle clock restarts from the traffic event, not from zero.
        assertEquals(1_000L, scheduler.intervalMs(64_000))
    }

    @Test
    fun intervalNeverRegressesWhileIdle() {
        val scheduler = AdvertiseScheduler()
        scheduler.onTraffic(0)
        var previous = scheduler.intervalMs(0)
        var t = 1_000L
        while (t <= 50_000L) {
            val current = scheduler.intervalMs(t)
            assertTrue(current >= previous, "interval regressed at t=$t")
            previous = current
            t += 997L
        }
    }
}