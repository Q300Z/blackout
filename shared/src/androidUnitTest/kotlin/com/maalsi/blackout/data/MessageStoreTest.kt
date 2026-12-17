package com.maalsi.blackout.data

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Unit tests for [InMemoryMessageStore] (P4b private-message persistence —
 * the SQLDelight-backed SqlMessageStore must honour the same contract).
 */
class MessageStoreTest {

    private val store = InMemoryMessageStore()

    private fun record(
        peer: String = "aabbccdd",
        name: String = "ALICE",
        direction: Int = MessageRecord.DIR_IN,
        text: String = "hi",
        sentAtMs: Long = 0,
        readAtMs: Long? = null,
    ) = MessageRecord(
        id = 0, // the store assigns the real id
        peerFingerprint = peer,
        peerName = name,
        direction = direction,
        text = text,
        sentAtMs = sentAtMs,
        readAtMs = readAtMs,
    )

    @Test
    fun insertMessageAssignsIncrementalIds() = runTest {
        assertEquals(1L, store.insertMessage(record(text = "one")))
        assertEquals(2L, store.insertMessage(record(text = "two")))
        assertEquals(3L, store.insertMessage(record(text = "three")))
        // The returned id is the one stored on the row.
        assertEquals(2L, store.thread("aabbccdd").single { it.text == "two" }.id)
    }

    @Test
    fun threadFiltersByPeerAndSortsOldestFirst() = runTest {
        store.insertMessage(record(peer = "A", text = "second", sentAtMs = 200))
        store.insertMessage(record(peer = "A", text = "first", sentAtMs = 100))
        store.insertMessage(record(peer = "B", text = "other", sentAtMs = 150))

        val thread = store.thread("A")
        assertEquals(listOf("first", "second"), thread.map { it.text })
        assertEquals(100L, thread[0].sentAtMs)
        // Peer B is isolated from peer A's thread.
        assertEquals(listOf("other"), store.thread("B").map { it.text })
        assertEquals(emptyList(), store.thread("C"))
    }

    @Test
    fun threadLimitKeepsTheLastNMessages() = runTest {
        repeat(5) { store.insertMessage(record(peer = "A", text = "m$it", sentAtMs = it.toLong())) }
        assertEquals(listOf("m3", "m4"), store.thread("A", limit = 2).map { it.text })
        // A limit ≥ the thread size returns everything.
        assertEquals(5, store.thread("A", limit = 50).size)
    }

    @Test
    fun conversationsGiveOneSummaryPerPeerMostRecentFirst() = runTest {
        store.insertMessage(record(peer = "A", text = "a1", sentAtMs = 100))
        store.insertMessage(record(peer = "B", text = "b1", sentAtMs = 300))
        store.insertMessage(record(peer = "A", text = "a2", sentAtMs = 200))

        val conversations = store.conversations()
        assertEquals(2, conversations.size)
        // Most recent conversation first.
        assertEquals("B", conversations[0].peerFingerprint)
        assertEquals("b1", conversations[0].lastText)
        assertEquals(300L, conversations[0].lastSentAtMs)
        // lastText = the LATEST message of the thread, not the first inserted.
        assertEquals("A", conversations[1].peerFingerprint)
        assertEquals("a2", conversations[1].lastText)
        assertEquals(200L, conversations[1].lastSentAtMs)
    }

    @Test
    fun unreadCountCountsOnlyUnreadInboundMessages() = runTest {
        store.insertMessage(record(peer = "A", direction = MessageRecord.DIR_IN, readAtMs = null)) // unread IN
        store.insertMessage(record(peer = "A", direction = MessageRecord.DIR_IN, readAtMs = 50))   // read IN
        store.insertMessage(record(peer = "A", direction = MessageRecord.DIR_OUT))                 // OUT: never counted
        store.insertMessage(record(peer = "B", direction = MessageRecord.DIR_IN, readAtMs = null)) // other peer

        assertEquals(1, store.unreadCount("A"))
        assertEquals(1, store.unreadCount("B"))
        assertEquals(0, store.unreadCount("C")) // unknown peer
    }

    @Test
    fun markReadOnlyTouchesUnreadInboundRows() = runTest {
        store.insertMessage(record(peer = "A", direction = MessageRecord.DIR_IN, sentAtMs = 10))
        store.insertMessage(record(peer = "A", direction = MessageRecord.DIR_IN, sentAtMs = 20))
        store.insertMessage(record(peer = "A", direction = MessageRecord.DIR_OUT, sentAtMs = 30))
        store.insertMessage(record(peer = "B", direction = MessageRecord.DIR_IN, sentAtMs = 40))
        assertEquals(2, store.unreadCount("A"))

        store.markRead("A", readAtMs = 999)

        assertEquals(0, store.unreadCount("A"))
        val threadA = store.thread("A")
        // Both unread IN rows stamped with readAtMs.
        assertEquals(999L, threadA[0].readAtMs)
        assertEquals(999L, threadA[1].readAtMs)
        // OUT rows stay null (markRead must not fabricate read receipts for sent messages).
        assertNull(threadA[2].readAtMs)
        // Other peers are untouched.
        assertEquals(1, store.unreadCount("B"))
        assertNull(store.thread("B").single().readAtMs)
    }

    @Test
    fun clearWipesEverything() = runTest {
        store.insertMessage(record(peer = "A"))
        store.insertMessage(record(peer = "B"))
        assertEquals(2, store.conversations().size)

        store.clear()

        assertTrue(store.conversations().isEmpty())
        assertTrue(store.thread("A").isEmpty())
        assertEquals(0, store.unreadCount("A"))
        assertEquals(0, store.unreadCount("B"))
    }
}