package com.maalsi.blackout.data

/**
 * A verified P2P alert as stored in the inbox (SQLDelight `alerts_inbox`).
 * [payload] is the exact 85-byte signed body (see p2p/AlertPayloadCodec).
 */
data class ReceivedAlert(
    val alertId: Long,
    val issuedAt: Long,
    val ttlSec: Int,
    val severity: Int,
    val category: Int,
    val langId: Int,
    val textRef: Int,
    val payload: ByteArray,
    val receivedAt: Long,
    val hops: Int,
) {
    override fun equals(other: Any?): Boolean =
        this === other || (other is ReceivedAlert && alertId == other.alertId &&
            receivedAt == other.receivedAt && payload.contentEquals(other.payload))

    override fun hashCode(): Int = 31 * alertId.hashCode() + payload.contentHashCode()
}

/**
 * Persistence contract for the P2P inbox. The production implementation is
 * SQLDelight-backed ([com.maalsi.blackout.data.SqlAlertStore] in androidMain,
 * circular buffer capped at 512 entries); [InMemoryAlertStore] is used by unit
 * tests and previews.
 */
interface AlertStore {
    /** Insert unless [alert.alertId] is already present. Returns true when inserted. */
    suspend fun insertAlert(alert: ReceivedAlert): Boolean

    /** Dedup check against the `seen_alerts` table. */
    suspend fun isSeen(alertId: Long): Boolean

    /** Mark an alertId as processed (exactly-once semantics). */
    suspend fun markSeen(alertId: Long, atEpochSeconds: Long)

    /** Inbox, most recent first. */
    suspend fun inbox(limit: Int = 100): List<ReceivedAlert>

    /** Test/debug helper: wipe inbox + dedup table. */
    suspend fun clear()
}

/** In-memory [AlertStore] for unit tests — no SQLDelight/Android required. */
class InMemoryAlertStore : AlertStore {
    private val alerts = linkedMapOf<Long, ReceivedAlert>()
    private val seen = mutableSetOf<Long>()

    override suspend fun insertAlert(alert: ReceivedAlert): Boolean {
        if (alerts.containsKey(alert.alertId)) return false
        alerts[alert.alertId] = alert
        return true
    }

    override suspend fun isSeen(alertId: Long): Boolean = alertId in seen

    override suspend fun markSeen(alertId: Long, atEpochSeconds: Long) {
        seen += alertId
    }

    override suspend fun inbox(limit: Int): List<ReceivedAlert> =
        alerts.values.reversed().take(limit)

    override suspend fun clear() {
        alerts.clear()
        seen.clear()
    }
}