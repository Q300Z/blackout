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
 * A row of the P4a `alert_history` table (docs/P4A-PLAN.md §5): one row per
 * alertId, upserted on creation and on each admin revision.
 * [status] is one of "active" | "resolved" | "expired".
 */
data class AlertHistoryRecord(
    val alertId: Long,
    val issuedAt: Long,
    val revision: Int,
    val severity: Int,
    val category: Int,
    val textRef: Int,
    val text: String?,
    val senderName: String?,
    val durationMin: Int?,
    val status: String,
    val updatedAt: Long,
) {
    companion object {
        const val STATUS_ACTIVE = "active"
        const val STATUS_RESOLVED = "resolved"
        const val STATUS_EXPIRED = "expired"
    }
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

    // --- P4a alert history ---

    /** Upsert a history row by alertId (a revision updates the row in place). */
    suspend fun upsertHistory(record: AlertHistoryRecord)

    /** History, most recently issued first. */
    suspend fun history(limit: Int = 200): List<AlertHistoryRecord>

    /** One history row, or null when unknown. */
    suspend fun historyByAlertId(alertId: Long): AlertHistoryRecord?

    /** Update only the status (resolve/expire actions). */
    suspend fun setHistoryStatus(alertId: Long, status: String, updatedAt: Long)

    /** Mark every currently active history row as resolved (e.g. on Normalization). */
    suspend fun resolveAllActive(updatedAt: Long)
}

/** In-memory [AlertStore] for unit tests — no SQLDelight/Android required. */
class InMemoryAlertStore : AlertStore {
    private val alerts = linkedMapOf<Long, ReceivedAlert>()
    private val seen = mutableSetOf<Long>()
    private val historyRows = mutableMapOf<Long, AlertHistoryRecord>()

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
        historyRows.clear()
    }

    override suspend fun upsertHistory(record: AlertHistoryRecord) {
        historyRows[record.alertId] = record
    }

    override suspend fun history(limit: Int): List<AlertHistoryRecord> =
        historyRows.values.sortedByDescending { it.issuedAt }.take(limit)

    override suspend fun historyByAlertId(alertId: Long): AlertHistoryRecord? =
        historyRows[alertId]

    override suspend fun setHistoryStatus(alertId: Long, status: String, updatedAt: Long) {
        historyRows[alertId]?.let {
            historyRows[alertId] = it.copy(status = status, updatedAt = updatedAt)
        }
    }

    override suspend fun resolveAllActive(updatedAt: Long) {
        historyRows.entries.forEach { (id, row) ->
            if (row.status == AlertHistoryRecord.STATUS_ACTIVE) {
                historyRows[id] = row.copy(
                    status = AlertHistoryRecord.STATUS_RESOLVED,
                    updatedAt = updatedAt,
                )
            }
        }
    }
}