package com.maalsi.blackout.data

/**
 * One private 1-à-1 message (P4b, SQLDelight `messages` table —
 * docs/P4B-PLAN.md §5).
 *
 * [direction]: [DIR_IN] = received over the mesh, [DIR_OUT] = sent by this
 * device. [readAtMs] is null while unread (IN only). ⚠️ Plaintext at rest
 * on the device — accepted limitation for the demo (documented P4B-PLAN §5).
 *
 * [peerFingerprint] is the 8-hex-char fingerprint of the peer's X25519
 * public key (stable identity, unlike the rotating BLE deviceId).
 */
data class MessageRecord(
    val id: Long,
    val peerFingerprint: String,
    val peerName: String,
    val direction: Int,
    val text: String,
    val sentAtMs: Long,
    val readAtMs: Long?,
    /**
     * F6: local transmission state. OUT: [STATUS_PENDING] while queued,
     * [STATUS_SENT] once broadcast done, [STATUS_FAILED] on failure,
     * [STATUS_WAITING_LINK] (P4d) while the transmission is parked waiting
     * for a mesh link to come back (auto-retried with backoff). IN is
     * always [STATUS_SENT] (it arrived); [STATUS_DELIVERED] upgrades OUT
     * once the peer emits its wire ACK.
     */
    val status: Int = STATUS_SENT,
) {
    companion object {
        const val DIR_IN: Int = 0
        const val DIR_OUT: Int = 1

        const val STATUS_PENDING: Int = 0
        const val STATUS_SENT: Int = 1
        const val STATUS_FAILED: Int = 2
        const val STATUS_WAITING_PEER: Int = 3
        const val STATUS_DELIVERED: Int = 4

        /** P4d: every link is down — the transmission is parked in WAITING and
         *  will be retried automatically (blinking "waiting" mark in the UI). */
        const val STATUS_WAITING_LINK: Int = 5
    }
}

/** One row of the conversation list: last message + unread badge per peer. */
data class ConversationSummary(
    val peerFingerprint: String,
    val peerName: String,
    val lastText: String,
    val lastSentAtMs: Long,
    val unreadCount: Int,
)

/**
 * Persistence contract for P4b private messages. Production implementation
 * is SQLDelight-backed (`SqlMessageStore` in androidMain); [InMemoryMessageStore]
 * serves unit tests and previews.
 */
interface MessageStore {
    /** Insert a message row. Returns the new row id. */
    suspend fun insertMessage(record: MessageRecord): Long

    /** One conversation thread, oldest first (clock-skew tolerated — demo). */
    suspend fun thread(peerFingerprint: String, limit: Int = 500): List<MessageRecord>

    /** Conversation list (latest message per peer), most recent first. */
    suspend fun conversations(limit: Int = 50): List<ConversationSummary>

    /** Unread IN messages for one peer. */
    suspend fun unreadCount(peerFingerprint: String): Int

    /** Mark all IN messages of a peer as read at [readAtMs]. */
    suspend fun markRead(peerFingerprint: String, readAtMs: Long)

    /**
     * F6: set the transmission status of one OUT row (PENDING → SENT|FAILED|DELIVERED),
     * driven by the transmission queue outcome or ACK. No-op for unknown ids.
     */
    suspend fun setStatus(id: Long, status: Int)

    /** Outbound rows for [peerFingerprint] matching [status], oldest first. */
    suspend fun outboxForPeer(peerFingerprint: String, status: Int): List<MessageRecord>

    /** Test/debug helper: wipe the table. */
    suspend fun clear()
}

/** In-memory [MessageStore] for unit tests — no SQLDelight/Android required. */
class InMemoryMessageStore : MessageStore {
    private val rows = mutableListOf<MessageRecord>()
    private var nextId = 1L

    override suspend fun insertMessage(record: MessageRecord): Long {
        val id = nextId++
        rows += record.copy(id = id)
        return id
    }

    override suspend fun thread(peerFingerprint: String, limit: Int): List<MessageRecord> =
        rows.filter { it.peerFingerprint == peerFingerprint }
            .sortedBy { it.sentAtMs }
            .takeLast(limit)

    override suspend fun conversations(limit: Int): List<ConversationSummary> =
        rows.groupBy { it.peerFingerprint }
            .map { (fp, msgs) ->
                val last = msgs.maxByOrNull { it.sentAtMs }!!
                ConversationSummary(
                    peerFingerprint = fp,
                    peerName = last.peerName,
                    lastText = last.text,
                    lastSentAtMs = last.sentAtMs,
                    unreadCount = msgs.count { it.direction == MessageRecord.DIR_IN && it.readAtMs == null },
                )
            }
            .sortedByDescending { it.lastSentAtMs }
            .take(limit)

    override suspend fun unreadCount(peerFingerprint: String): Int =
        rows.count {
            it.peerFingerprint == peerFingerprint &&
                it.direction == MessageRecord.DIR_IN && it.readAtMs == null
        }

    override suspend fun markRead(peerFingerprint: String, readAtMs: Long) {
        for (i in rows.indices) {
            val r = rows[i]
            if (r.peerFingerprint == peerFingerprint &&
                r.direction == MessageRecord.DIR_IN && r.readAtMs == null
            ) {
                rows[i] = r.copy(readAtMs = readAtMs)
            }
        }
    }

    override suspend fun setStatus(id: Long, status: Int) {
        val i = rows.indexOfFirst { it.id == id }
        if (i >= 0) rows[i] = rows[i].copy(status = status)
    }

    override suspend fun outboxForPeer(peerFingerprint: String, status: Int): List<MessageRecord> =
        rows.filter {
            it.peerFingerprint == peerFingerprint &&
                it.direction == MessageRecord.DIR_OUT &&
                it.status == status
        }.sortedWith(compareBy<MessageRecord> { it.sentAtMs }.thenBy { it.id })

    override suspend fun clear() {
        rows.clear()
    }
}