package com.maalsi.blackout.p2p

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Audit cause #6 — dedup by X25519 fingerprint. BLE RPAs rotate, so the scan
 * deviceId is not a stable identity: these tests pin down the fingerprint-keyed
 * store (migration, merge, rotation, legacy fallback, TTL cleanup of the
 * secondary index).
 */
class PeerRegistryTest {

    private val keyA = ByteArray(32) { 0x11 }
    private val keyB = ByteArray(32) { 0x22 }

    private fun record(name: String, x25519: ByteArray? = null) = PresenceRecord(
        name = name,
        role = PresenceRecord.ROLE_USER,
        versionMajor = 1,
        versionMinor = 0,
        versionPatch = 0,
        x25519Pub = x25519,
    )

    @Test
    fun sameFingerprintUnderTwoDeviceIdsCollapsesToOneEntry() = runTest {
        val registry = PeerRegistry(nowMs = { 0 })
        // Two RPAs of the same device, each revealing the same X25519 key.
        registry.applyPresence("RPA-A", record("ALICE", keyA))
        registry.applyPresence("RPA-B", record("ALICE", keyA))

        val peers = registry.peers()
        assertEquals(1, peers.size, "one device must not produce two entries")
        assertEquals("ALICE", peers[0].name)
        // Both deviceIds resolve through the secondary index.
        assertEquals("ALICE", registry.nameFor("RPA-A"))
        assertEquals("ALICE", registry.nameFor("RPA-B"))
        assertEquals("ALICE", registry.nameForFingerprint(x25519Fingerprint(keyA)))
    }

    @Test
    fun distinctFingerprintsStayDistinctEvenUnderSameDeviceId() = runTest {
        val registry = PeerRegistry(nowMs = { 0 })
        registry.applyPresence("RPA-A", record("ALICE", keyA))
        registry.applyPresence("RPA-A", record("BOB", keyB))

        assertEquals(2, registry.peers().size)
        // Key rotation/substitution: the newest key wins the deviceId mapping,
        // the old entry stays until TTL.
        assertEquals("BOB", registry.nameFor("RPA-A"))
        assertEquals("ALICE", registry.nameForFingerprint(x25519Fingerprint(keyA)))
        assertEquals("BOB", registry.nameForFingerprint(x25519Fingerprint(keyB)))
    }

    @Test
    fun scanOnlyAndLegacyEntriesStayKeyedByDeviceId() = runTest {
        val registry = PeerRegistry(nowMs = { 0 })
        registry.touchFromScan("RPA-A", -50)
        registry.applyPresence("RPA-A", record("ALICE")) // legacy: no key

        assertEquals(1, registry.peers().size)
        assertEquals("ALICE", registry.nameFor("RPA-A"))
        assertNull(registry.peers()[0].x25519Pub)
    }

    @Test
    fun lateFingerprintMigratesScanEntryToTheKey() = runTest {
        val registry = PeerRegistry(nowMs = { 0 })
        registry.touchFromScan("RPA-A", -50)
        // PRESENCE later reveals the key: the entry migrates to the fingerprint.
        registry.applyPresence("RPA-A", record("ALICE", keyA))

        assertEquals(1, registry.peers().size)
        assertEquals("ALICE", registry.nameFor("RPA-A")) // via the secondary index
        assertEquals("ALICE", registry.nameForFingerprint(x25519Fingerprint(keyA)))
    }

    @Test
    fun newRpaOfAKnownDeviceMergesWhenPresenceRevealsTheKey() = runTest {
        val registry = PeerRegistry(nowMs = { 0 })
        registry.applyPresence("RPA-A", record("ALICE", keyA))
        // Same device under a fresh RPA: the scan creates a temporary
        // scan-only entry (no identity at scan time)...
        registry.touchFromScan("RPA-B", -60)
        assertEquals(2, registry.peers().size)
        // ...until PRESENCE reveals the key and collapses it into the
        // fingerprint entry (the newest deviceId is kept as display hint).
        registry.applyPresence("RPA-B", record("ALICE", keyA))

        val peers = registry.peers()
        assertEquals(1, peers.size)
        assertEquals("RPA-B", peers[0].deviceId)
        assertEquals("ALICE", registry.nameFor("RPA-B"))
    }

    @Test
    fun scanUnderAKnownDeviceIdRefreshesTheFingerprintEntry() = runTest {
        val registry = PeerRegistry(nowMs = { 0 })
        registry.applyPresence("RPA-A", record("ALICE", keyA))
        // RPA rotation of a KNOWN peer: the scan refreshes the fingerprint
        // entry instead of duplicating it.
        registry.touchFromScan("RPA-A", -60)

        val peers = registry.peers()
        assertEquals(1, peers.size)
        assertEquals(-60, peers[0].rssi)
        assertEquals("ALICE", registry.nameFor("RPA-A"))
    }

    @Test
    fun legacyRecordNeverErasesAKnownFingerprint() = runTest {
        val registry = PeerRegistry(nowMs = { 0 })
        registry.applyPresence("RPA-A", record("ALICE", keyA))
        registry.applyPresence("RPA-A", record("ALICE")) // legacy, same deviceId

        val peers = registry.peers()
        assertEquals(1, peers.size)
        assertNotNull(peers[0].x25519Pub, "a legacy record must not erase the key")
        assertEquals("ALICE", peers[0].name)
    }

    @Test
    fun staleEntriesExpireWithTtlAndCleanTheSecondaryIndex() = runTest {
        var now = 0L
        val registry = PeerRegistry(nowMs = { now })
        registry.applyPresence("RPA-A", record("ALICE", keyA))
        now = 120_000 // Alice goes silent past the 90 s TTL
        registry.applyPresence("RPA-B", record("BOB", keyB))

        val peers = registry.peers()
        assertEquals(1, peers.size)
        assertEquals("BOB", peers[0].name)
        // The pruned entry's deviceId mappings are gone with it.
        assertNull(registry.nameFor("RPA-A"))
    }

    @Test
    fun clearWipesEntriesAndIndex() = runTest {
        val registry = PeerRegistry(nowMs = { 0 })
        registry.applyPresence("RPA-A", record("ALICE", keyA))
        registry.clear()

        assertEquals(0, registry.size())
        assertTrue(registry.peers().isEmpty())
        assertNull(registry.nameFor("RPA-A"))
    }
}