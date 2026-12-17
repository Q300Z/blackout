package com.maalsi.blackout.data

import com.maalsi.blackout.data.db.BlackoutDb
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * SQLDelight-backed [AlertStore] (androidMain). The `alerts_inbox` table acts as
 * a circular buffer: every insert is followed by a purge keeping the 512 newest
 * entries (see Alerts.sq `purgeInbox`).
 */
class SqlAlertStore(
    private val database: BlackoutDb,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) : AlertStore {

    private val queries
        get() = database.alertsQueries

    override suspend fun insertAlert(alert: ReceivedAlert): Boolean = withContext(dispatcher) {
        var inserted = false
        database.transaction {
            val known = queries.isSeen(alert.alertId).executeAsOne()
            queries.insertAlert(
                alertId = alert.alertId,
                issuedAt = alert.issuedAt,
                ttlSec = alert.ttlSec.toLong(),
                severity = alert.severity.toLong(),
                category = alert.category.toLong(),
                langId = alert.langId.toLong(),
                textRef = alert.textRef.toLong(),
                payload = alert.payload,
                receivedAt = alert.receivedAt,
                hops = alert.hops.toLong(),
            )
            queries.purgeInbox()
            inserted = !known
        }
        inserted
    }

    override suspend fun isSeen(alertId: Long): Boolean = withContext(dispatcher) {
        queries.isSeen(alertId).executeAsOne()
    }

    override suspend fun markSeen(alertId: Long, atEpochSeconds: Long): Unit =
        withContext(dispatcher) {
            queries.markSeen(alertId = alertId, seenAt = atEpochSeconds)
        }

    override suspend fun inbox(limit: Int): List<ReceivedAlert> = withContext(dispatcher) {
        queries.selectInbox(limit.toLong()).executeAsList().map { row ->
            ReceivedAlert(
                alertId = row.alertId,
                issuedAt = row.issuedAt,
                ttlSec = row.ttlSec.toInt(),
                severity = row.severity.toInt(),
                category = row.category.toInt(),
                langId = row.langId.toInt(),
                textRef = row.textRef.toInt(),
                payload = row.payload,
                receivedAt = row.receivedAt,
                hops = row.hops.toInt(),
            )
        }
    }

    override suspend fun clear(): Unit = withContext(dispatcher) {
        database.transaction {
            queries.clearAll()
            queries.clearSeen()
        }
    }

    // --- P4a alert history ---

    override suspend fun upsertHistory(record: AlertHistoryRecord): Unit =
        withContext(dispatcher) {
            queries.upsertHistory(
                alertId = record.alertId,
                issuedAt = record.issuedAt,
                revision = record.revision.toLong(),
                severity = record.severity.toLong(),
                category = record.category.toLong(),
                textRef = record.textRef.toLong(),
                text = record.text,
                senderName = record.senderName,
                durationMin = record.durationMin?.toLong(),
                status = record.status,
                updatedAt = record.updatedAt,
            )
        }

    override suspend fun history(limit: Int): List<AlertHistoryRecord> =
        withContext(dispatcher) {
            queries.selectHistory(limit.toLong()).executeAsList().map { it.toRecord() }
        }

    override suspend fun historyByAlertId(alertId: Long): AlertHistoryRecord? =
        withContext(dispatcher) {
            queries.selectHistoryByAlertId(alertId).executeAsOneOrNull()?.toRecord()
        }

    override suspend fun setHistoryStatus(alertId: Long, status: String, updatedAt: Long): Unit =
        withContext(dispatcher) {
            queries.setHistoryStatus(
                status = status,
                alertId = alertId,
                updatedAt = updatedAt,
            )
        }

    override suspend fun resolveAllActive(updatedAt: Long): Unit =
        withContext(dispatcher) {
            queries.resolveAllActiveHistory(
                resolvedStatus = AlertHistoryRecord.STATUS_RESOLVED,
                activeStatus = AlertHistoryRecord.STATUS_ACTIVE,
                updatedAt = updatedAt,
            )
        }

    private fun com.maalsi.blackout.data.db.Alert_history.toRecord() = AlertHistoryRecord(
        alertId = alertId,
        issuedAt = issuedAt,
        revision = revision.toInt(),
        severity = severity.toInt(),
        category = category.toInt(),
        textRef = textRef.toInt(),
        text = text,
        senderName = senderName,
        durationMin = durationMin?.toInt(),
        status = status,
        updatedAt = updatedAt,
    )
}