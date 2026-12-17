package com.maalsi.blackout.data

import com.maalsi.blackout.data.db.BlackoutDb
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * SQLDelight-backed [MessageStore] (androidMain) — P4b private messages
 * (`messages` table, schema docs/P4B-PLAN.md §5). Plaintext at rest: the
 * device is trusted, accepted demo limitation.
 */
class SqlMessageStore(
    private val database: BlackoutDb,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) : MessageStore {

    private val queries
        get() = database.privateMessagesQueries

    override suspend fun insertMessage(record: MessageRecord): Long = withContext(dispatcher) {
        database.transactionWithResult {
            queries.insertMessage(
                peerFingerprint = record.peerFingerprint,
                peerName = record.peerName,
                direction = record.direction.toLong(),
                text = record.text,
                sentAtMs = record.sentAtMs,
                readAtMs = record.readAtMs,
                status = record.status.toLong(),
            )
            queries.lastRowId().executeAsOne()
        }
    }

    override suspend fun thread(peerFingerprint: String, limit: Int): List<MessageRecord> =
        withContext(dispatcher) {
            queries.selectThread(peerFingerprint, limit.toLong()).executeAsList().map { row ->
                MessageRecord(
                    id = row.id,
                    peerFingerprint = row.peerFingerprint,
                    peerName = row.peerName,
                    direction = row.direction.toInt(),
                    text = row.text,
                    sentAtMs = row.sentAtMs,
                    readAtMs = row.readAtMs,
                    status = row.status.toInt(),
                )
            }
        }

    override suspend fun conversations(limit: Int): List<ConversationSummary> =
        withContext(dispatcher) {
            queries.selectConversations(limit.toLong()).executeAsList().map { row ->
                ConversationSummary(
                    peerFingerprint = row.peerFingerprint,
                    peerName = row.peerName,
                    lastText = row.lastText,
                    lastSentAtMs = row.lastSentAtMs,
                    unreadCount = row.unreadCount.toInt(),
                )
            }
        }

    override suspend fun unreadCount(peerFingerprint: String): Int =
        withContext(dispatcher) {
            queries.unreadCount(peerFingerprint).executeAsOne().toInt()
        }

    override suspend fun markRead(peerFingerprint: String, readAtMs: Long): Unit =
        withContext(dispatcher) {
            queries.markRead(peerFingerprint = peerFingerprint, readAtMs = readAtMs)
        }

    override suspend fun setStatus(id: Long, status: Int): Unit = withContext(dispatcher) {
        queries.setStatusById(status = status.toLong(), id = id)
    }

    override suspend fun outboxForPeer(peerFingerprint: String, status: Int): List<MessageRecord> =
        withContext(dispatcher) {
            queries.selectOutByStatusForPeer(peerFingerprint, status.toLong()).executeAsList().map { row ->
                MessageRecord(
                    id = row.id,
                    peerFingerprint = row.peerFingerprint,
                    peerName = row.peerName,
                    direction = row.direction.toInt(),
                    text = row.text,
                    sentAtMs = row.sentAtMs,
                    readAtMs = row.readAtMs,
                    status = row.status.toInt(),
                )
            }
        }

    override suspend fun clear(): Unit = withContext(dispatcher) {
        queries.clearMessages()
    }
}