package com.maalsi.blackout.p2p

/**
 * Demo alert templates (CONTENT.md ALERT-1..3, English ≤ 180 chars).
 * `textRef` is the u16 carried in the 85-byte payload; receivers map it back
 * to the display text locally — no server, no payload text.
 *
 * TTL per RFC: 6 h (outage / normalization) or 12 h (shelter open).
 * severity: 0 = info, 1 = warning, 2 = critical. category: 1 = outage,
 * 2 = shelter, 3 = normalization.
 */
data class AlertTemplate(
    val textRef: Int,
    val title: String,
    val text: String,
    val ttlSec: Int,
    val severity: Int,
    val category: Int,
) {
    init {
        require(text.length <= 180) { "template exceeds 180 chars: ${textRef}" }
    }
}

object AlertTemplates {
    val ALL: List<AlertTemplate> = listOf(
        AlertTemplate(
            textRef = 1,
            title = "Grid outage confirmed",
            text = "Grid outage confirmed in your area. Follow \"How to respond\". Keep fridge closed.",
            ttlSec = 6 * 3600,
            severity = 2,
            category = 1,
        ),
        AlertTemplate(
            textRef = 2,
            title = "Shelter open nearby",
            text = "Shelter open nearby: City Hall Annex, 400 m. Offline route available.",
            ttlSec = 12 * 3600,
            severity = 1,
            category = 2,
        ),
        AlertTemplate(
            textRef = 3,
            title = "Normalization in progress",
            text = "Normalization in progress in your zone. Check official sources before moving.",
            ttlSec = 6 * 3600,
            severity = 0,
            category = 3,
        ),
    )

    fun byTextRef(textRef: Int): AlertTemplate? = ALL.firstOrNull { it.textRef == textRef }

    fun titleFor(textRef: Int): String = byTextRef(textRef)?.title ?: "MAALSI alert"

    fun textFor(textRef: Int): String = byTextRef(textRef)?.text
        ?: "Signed MAALSI alert received over the offline mesh."
}