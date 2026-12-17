package com.maalsi.blackout.data

/**
 * "[LOC]" tracer marker — the structured prefix carried INSIDE the encrypted
 * TYPE_MESSAGE plaintext (no new wire type, no PRESENCE format change).
 *
 * Two marker generations coexist (security fix #4):
 *
 *  - **v2 (current)** — pipe-delimited with an explicit version token:
 *    `[LOC]v2|<lat>|<lon>|<timestampEpochSec>` (e.g. `[LOC]v2|48.858|2.347|1766000000`).
 *  - **legacy (v1)** — comma-delimited, no version: `[LOC]<lat>,<lon>,<ts>`.
 *    Still PARSED (old builds keep reporting) but tagged `versioned = false`,
 *    which the admin "Shared positions" view renders as a discreet "typed"
 *    badge — a position without the v2 marker was typed/pasted by hand.
 *
 * [build] always emits the v2 format. Parsing accepts both, with the same
 * hardened validation (geographic range, finite values, no extra lines —
 * the marker arrives from a peer over the mesh and is untrusted input).
 *
 * Lives in `shared` (was app-only) so the format is unit-testable: the app
 * module has no test source set.
 */
object TracerMarker {
    const val PREFIX: String = "[LOC]"
    const val TRACER_PREFIX: String = "[TRC]"

    /** v2 marker head — pipe-delimited, explicit version token. */
    private const val V2_HEAD: String = "[LOC]v2|"
    private const val TRACER_V2_HEAD: String = "[TRC]v2|"

    /** One parsed position report; [versioned] false = legacy v1 marker. */
    data class Position(
        val lat: Double,
        val lon: Double,
        val tsEpochSec: Long,
        /** True for `[LOC]v2|…` / `[TRC]v2|…` markers, false for legacy comma markers. */
        val versioned: Boolean,
        /** True uniquement pour la télémétrie automatique du Tracer (`[TRC]v2|…`). */
        val isTracer: Boolean = false,
    )

    /** Build the v2 marker payload for [lat]/[lon] at [tsEpochSec]. */
    fun build(lat: Double, lon: Double, tsEpochSec: Long): String =
        "$V2_HEAD$lat|$lon|$tsEpochSec"

    /** Construit le marqueur v2 de télémétrie automatique du Tracer. */
    fun buildTracer(lat: Double, lon: Double, tsEpochSec: Long): String =
        "$TRACER_V2_HEAD$lat|$lon|$tsEpochSec"

    /** Indique si [text] correspond à un ping de télémétrie Tracer automatique. */
    fun isTracerTelemetry(text: String?): Boolean = parse(text)?.isTracer == true

    /**
     * Parse a decrypted message text — tracer v2, v2 pipe format or legacy comma format.
     * Returns null when the text is not a valid position report.
     */
    fun parse(text: String?): Position? {
        if (text == null) return null
        if (text.contains('\n') || text.contains('\r')) return null
        // tracer v2: [TRC]v2|lat|lon|ts
        if (text.startsWith(TRACER_V2_HEAD)) {
            val parts = text.removePrefix(TRACER_V2_HEAD).split('|')
            if (parts.size != 3) return null
            val pos = coerce(parts[0], parts[1], parts[2]) ?: return null
            return pos.copy(versioned = true, isTracer = true)
        }
        if (!text.startsWith(PREFIX)) return null
        // v2: [LOC]v2|lat|lon|ts
        if (text.startsWith(V2_HEAD)) {
            val parts = text.removePrefix(V2_HEAD).split('|')
            if (parts.size != 3) return null
            val pos = coerce(parts[0], parts[1], parts[2]) ?: return null
            return pos.copy(versioned = true, isTracer = false)
        }
        // Legacy v1: [LOC]lat,lon,ts
        val parts = text.removePrefix(PREFIX).split(',')
        if (parts.size != 3) return null
        val pos = coerce(parts[0], parts[1], parts[2]) ?: return null
        return pos.copy(versioned = false, isTracer = false)
    }

    /** Shared range/format validation for both marker generations. */
    private fun coerce(latRaw: String, lonRaw: String, tsRaw: String): Position? {
        val lat = latRaw.trim().toDoubleOrNull() ?: return null
        val lon = lonRaw.trim().toDoubleOrNull() ?: return null
        if (!lat.isFinite() || lat !in -90.0..90.0) return null
        if (!lon.isFinite() || lon !in -180.0..180.0) return null
        val ts = tsRaw.trim().toLongOrNull() ?: return null
        return Position(lat = lat, lon = lon, tsEpochSec = ts, versioned = false)
    }
}