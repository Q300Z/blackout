package com.maalsi.blackout.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Security fix #4 — "[LOC]" tracer marker: v2 build/parse round-trip, legacy
 * comma markers still parsed (tagged unversioned → "typed" badge in the admin
 * view), and the hardened validation for untrusted mesh input (geographic
 * range, finite values, exact field count, single line).
 */
class TracerMarkerTest {

    @Test
    fun buildAlwaysEmitsV2Format() {
        assertEquals(
            "[LOC]v2|48.858|2.347|1766000000",
            TracerMarker.build(48.858, 2.347, 1_766_000_000L),
        )
    }

    @Test
    fun v2RoundTripPreservesCoordinatesAndTimestamp() {
        val text = TracerMarker.build(-33.8688, 151.2093, 42L)
        val pos = assertNotNull(TracerMarker.parse(text))
        assertTrue(pos.versioned, "v2 markers must be tagged versioned")
        assertEquals(-33.8688, pos.lat)
        assertEquals(151.2093, pos.lon)
        assertEquals(42L, pos.tsEpochSec)
    }

    @Test
    fun legacyCommaMarkerStillParsedAsUnversioned() {
        val pos = assertNotNull(TracerMarker.parse("[LOC]48.858,2.347,1766000000"))
        assertFalse(pos.versioned, "legacy markers must be tagged unversioned (typed badge)")
        assertEquals(48.858, pos.lat)
        assertEquals(2.347, pos.lon)
        assertEquals(1_766_000_000L, pos.tsEpochSec)
    }

    @Test
    fun rejectsNonMarkerText() {
        assertNull(TracerMarker.parse(null))
        assertNull(TracerMarker.parse(""))
        assertNull(TracerMarker.parse("hello [LOC]48,2,1"))
        assertNull(TracerMarker.parse("[LOC]"))
    }

    @Test
    fun rejectsOutOfRangeCoordinatesInBothGenerations() {
        assertNull(TracerMarker.parse("[LOC]v2|91|2|1"))
        assertNull(TracerMarker.parse("[LOC]v2|-91|2|1"))
        assertNull(TracerMarker.parse("[LOC]v2|48|181|1"))
        assertNull(TracerMarker.parse("[LOC]48,181,1"))
    }

    @Test
    fun rejectsNonNumericFields() {
        assertNull(TracerMarker.parse("[LOC]v2|abc|2|1"))
        assertNull(TracerMarker.parse("[LOC]v2|48|2|not-a-ts"))
        // Kotlin's toDoubleOrNull ACCEPTS "NaN"/"Infinity" — the isFinite()
        // check in coerce() must catch them.
        assertNull(TracerMarker.parse("[LOC]v2|NaN|2|1"))
        assertNull(TracerMarker.parse("[LOC]v2|Infinity|2|1"))
    }

    @Test
    fun rejectsWrongFieldCounts() {
        assertNull(TracerMarker.parse("[LOC]v2|48|2"))         // v2: 2 fields
        assertNull(TracerMarker.parse("[LOC]v2|48|2|1|extra")) // v2: 4 fields
        assertNull(TracerMarker.parse("[LOC]48,2"))            // legacy: 2 fields
        assertNull(TracerMarker.parse("[LOC]48,2,1,4"))        // legacy: 4 fields
    }

    @Test
    fun rejectsMultilinePayloads() {
        assertNull(TracerMarker.parse("[LOC]v2|48|2|1\n[LOC]v2|49|3|2"))
        assertNull(TracerMarker.parse("[LOC]48,2,1\r"))
    }

    @Test
    fun boundaryCoordinatesAreAccepted() {
        assertNotNull(TracerMarker.parse("[LOC]v2|90|-180|0"))
        assertNotNull(TracerMarker.parse("[LOC]v2|-90|180|0"))
    }

    @Test
    fun buildTracerEmitsTrcV2Format() {
        assertEquals(
            "[TRC]v2|48.858|2.347|1766000000",
            TracerMarker.buildTracer(48.858, 2.347, 1_766_000_000L),
        )
    }

    @Test
    fun tracerV2RoundTripSetsIsTracerAndVersioned() {
        val tracerText = TracerMarker.buildTracer(49.3827, 1.0747, 1_797_498_566L)
        val pos = assertNotNull(TracerMarker.parse(tracerText))
        assertTrue(pos.isTracer)
        assertTrue(pos.versioned)
        assertEquals(49.3827, pos.lat)
        assertEquals(1.0747, pos.lon)
        assertEquals(1_797_498_566L, pos.tsEpochSec)
        assertTrue(TracerMarker.isTracerTelemetry(tracerText))

        val manualText = TracerMarker.build(49.3827, 1.0747, 1_797_498_566L)
        val manualPos = assertNotNull(TracerMarker.parse(manualText))
        assertFalse(manualPos.isTracer)
        assertFalse(TracerMarker.isTracerTelemetry(manualText))
        assertFalse(TracerMarker.isTracerTelemetry("[LOC]48.858,2.347,1766000000"))
    }

    @Test
    fun rejectsInvalidTracerPayloads() {
        assertNull(TracerMarker.parse("[TRC]v2|48|2"))
        assertNull(TracerMarker.parse("[TRC]v2|48|2|1|extra"))
        assertNull(TracerMarker.parse("[TRC]v2|91|2|1"))
        assertNull(TracerMarker.parse("[TRC]v2|48|181|1"))
        assertNull(TracerMarker.parse("[TRC]v2|NaN|2|1"))
        assertNull(TracerMarker.parse("[TRC]v2|48|2|1\n[TRC]v2|49|3|2"))
    }
}