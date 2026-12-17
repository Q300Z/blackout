package com.maalsi.blackout.p2p

import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Audit fix 1 — pure backoff policy ([ScanBackoff]) plus the engine's scan
 * supervision loop: an inbound flow that fails or completes must be re-armed
 * (the "Galaxy emits but never receives" failure mode), with a visible
 * "scan unavailable" status and a calm fixed retry interval.
 *
 * Timing notes: the engine runs on [kotlinx.coroutines.test.TestScope.backgroundScope]
 * (like GossipEngineTest) so its loops never block test completion, and every
 * assertion uses a small margin past the expected virtual-time instant so the
 * test does not depend on whether [advanceTimeBy] runs tasks scheduled exactly
 * at the target time.
 */
class ScanBackoffTest {

    // ---- pure policy ----

    @Test
    fun `delayMs doubles from 1s and caps at 30s`() {
        assertEquals(1_000L, ScanBackoff.delayMs(1))
        assertEquals(2_000L, ScanBackoff.delayMs(2))
        assertEquals(4_000L, ScanBackoff.delayMs(3))
        assertEquals(8_000L, ScanBackoff.delayMs(4))
        assertEquals(16_000L, ScanBackoff.delayMs(5))
        assertEquals(30_000L, ScanBackoff.delayMs(6)) // 32s would exceed the cap
        assertEquals(30_000L, ScanBackoff.delayMs(50))
    }

    @Test
    fun `delayMs clamps non-positive failure counts to the base delay`() {
        assertEquals(1_000L, ScanBackoff.delayMs(0))
        assertEquals(1_000L, ScanBackoff.delayMs(-3))
    }

    @Test
    fun `failuresAfterScanEnd resets to zero after 60s of healthy traffic`() {
        // 60 s elapsed since the last inbound advertisement → healthy run.
        assertEquals(0, ScanBackoff.failuresAfterScanEnd(previousFailures = 5, lastActivityMs = 0, nowMs = 60_000))
        // Just under the threshold → the ladder grows.
        assertEquals(6, ScanBackoff.failuresAfterScanEnd(previousFailures = 5, lastActivityMs = 0, nowMs = 59_999))
    }

    // ---- engine supervision loop ----

    private fun engine(transport: FakeTransport) =
        GossipEngine(
            transport = transport,
            store = com.maalsi.blackout.data.InMemoryAlertStore(),
            verifier = DemoSigningKeys.PINNED_V2_VERIFIER,
            nowSeconds = { 0L },
            // Constant clock: failuresAfterScanEnd never sees a healthy gap,
            // so the backoff ladder keeps growing — exactly what these tests
            // need to observe it step by step.
            nowMs = { 0L },
            onAlert = {},
            localDevice = { LocalDevice(name = "TEST-SELF") },
            // PRESENCE off: sentChunks stays empty, supervision is the only
            // traffic in these tests.
            config = GossipConfig(presenceIntervalMs = 3_600_000),
        )

    @Test
    fun `scan unavailable exception surfaces a visible status and retries every 10s`() = runTest {
        val transport = FakeTransport()
        transport.failWith = ScanUnavailableException("Bluetooth adapter is off")
        val engine = engine(transport)
        engine.start(backgroundScope)
        advanceTimeBy(500) // let the first collect attempt fail

        val health = engine.health.value
        assertFalse(health.scanRunning, "scan must not stay marked running while waiting")
        assertNotNull(health.lastScanError)
        assertTrue(
            health.lastScanError!!.startsWith("scan unavailable:"),
            "expected visible 'scan unavailable' reason, got: ${health.lastScanError}",
        )
        assertTrue(health.lastScanError!!.contains("Bluetooth adapter is off"))
        assertEquals(1, transport.inboundAttempts)

        // Fixed calm interval: one retry at 10 s, still refused.
        advanceTimeBy(10_001)
        assertEquals(2, transport.inboundAttempts)

        // … and again at 20 s (no exponential ladder for state failures).
        advanceTimeBy(10_001)
        assertEquals(3, transport.inboundAttempts)
    }

    @Test
    fun `completed scan flow is re-armed with exponential backoff`() = runTest {
        val transport = FakeTransport()
        val engine = engine(transport)
        engine.start(backgroundScope)
        advanceTimeBy(1_500) // scan armed at t=0, no traffic yet
        assertEquals(1, transport.inboundAttempts)

        // Platform stopped the scan (flow completes like a closed channel).
        transport.closeInbound()
        // t=1500: collect completes → failures=1 → 1 s backoff → re-arm at
        // t=2500. The margin (+1) guarantees boundary tasks have run.
        advanceTimeBy(1_001)
        assertEquals(2, transport.inboundAttempts)

        // The re-armed scan completes immediately too (channel stays closed):
        // failures=2 → backoff grew to 2 s → next attempt lands at t=4500.
        // Advancing only to t=4001 must NOT produce a new attempt — that gap
        // is the exponential ladder proving itself (a stuck-at-1 s loop would
        // have retried at t=3500).
        advanceTimeBy(1_500)
        assertEquals(2, transport.inboundAttempts)

        advanceTimeBy(501) // t=4502: the 2 s backoff has elapsed
        assertEquals(3, transport.inboundAttempts)
    }

    @Test
    fun `chunks received counter and health mirror the inbound flow`() = runTest {
        val transport = FakeTransport()
        val engine = engine(transport)
        engine.start(backgroundScope)
        advanceTimeBy(100)
        assertEquals(0L, engine.health.value.chunksReceived)

        transport.emit(RawAdvert(sourceId = "TEST-PEER", rssi = -50, data = byteArrayOf(1, 2, 3)))
        advanceTimeBy(100)
        assertEquals(1L, engine.health.value.chunksReceived)
        assertTrue(engine.health.value.scanRunning, "scan stays armed between adverts")
    }
}