package com.maalsi.blackout.p2p

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * DHT-lite peer registry (docs/P4A-PLAN.md §7) — the local gossip-maintained
 * view of devices on the mesh: name, address as seen at scan, role, app
 * version. Fed by three sources:
 *  1. scan feed (deviceId + rssi, no identity),
 *  2. PRESENCE records (name / role / app version),
 *  3. sender names of received alerts (future extension).
 *
 * Entries expire after [ttlMs] of silence (90 s, reuses MeshUiState.PEER_TTL_MS)
 * and are deduplicated by deviceId. ⚠️ BLE RPAs rotate: the displayed
 * "address" is the deviceId seen at scan time and is NOT stable — the name
 * stays the primary identity (stable node-ID via key fingerprint is a noted
 * extension).
 *
 * Thread-safety: [Mutex] — the scan collector and the envelope handler run on
 * different coroutines.
 */
class PeerRegistry(
    private val nowMs: () -> Long,
    private val ttlMs: Long = 90_000,
) {
    data class Entry(
        val deviceId: String,
        val name: String?,
        val role: Int,
        val versionMajor: Int,
        val versionMinor: Int,
        val versionPatch: Int,
        val lastSeenAt: Long,
        val rssi: Int,
        /** P4b: X25519 public key advertised via PRESENCE (null = legacy record). */
        val x25519Pub: ByteArray? = null,
        /**
         * Security fix #1: Ed25519 public key advertised via a v2 signed
         * PRESENCE (null = the peer never signed, or sent a legacy record).
         */
        val ed25519Pub: ByteArray? = null,
        /**
         * Security fix #1: true when the last v2 PRESENCE from this deviceId
         * carried a VALID Ed25519 signature. Legacy/unsigned records never
         * claim verification (and downgrade a previously verified peer —
         * a silent format rollback is exactly the substitution signal the
         * UI surfaces).
         */
        val verified: Boolean = false,
    ) {
        val appVersion: String get() = "$versionMajor.$versionMinor.$versionPatch"
        val isAdmin: Boolean get() = role == PresenceRecord.ROLE_ADMIN

        override fun equals(other: Any?): Boolean =
            this === other || (other is Entry &&
                deviceId == other.deviceId && name == other.name && role == other.role &&
                versionMajor == other.versionMajor && versionMinor == other.versionMinor &&
                versionPatch == other.versionPatch && lastSeenAt == other.lastSeenAt &&
                rssi == other.rssi && x25519Pub.contentEquals(other.x25519Pub) &&
                ed25519Pub.contentEquals(other.ed25519Pub) && verified == other.verified)

        override fun hashCode(): Int {
            var result = deviceId.hashCode()
            result = 31 * result + (name?.hashCode() ?: 0)
            result = 31 * result + role
            result = 31 * result + versionMajor
            result = 31 * result + versionMinor
            result = 31 * result + versionPatch
            result = 31 * result + lastSeenAt.hashCode()
            result = 31 * result + rssi
            result = 31 * result + (x25519Pub?.contentHashCode() ?: 0)
            result = 31 * result + (ed25519Pub?.contentHashCode() ?: 0)
            result = 31 * result + verified.hashCode()
            return result
        }
    }

    private val mutex = Mutex()
    private val entries = mutableMapOf<String, Entry>()

    /** Scan feed: refresh liveness/signal; keep any known identity fields. */
    suspend fun touchFromScan(deviceId: String, rssi: Int) {
        mutex.withLock {
            val now = nowMs()
            val existing = entries[deviceId]
            entries[deviceId] = if (existing != null) {
                existing.copy(lastSeenAt = now, rssi = rssi)
            } else {
                Entry(deviceId, name = null, role = PresenceRecord.ROLE_USER,
                    versionMajor = 0, versionMinor = 0, versionPatch = 0,
                    lastSeenAt = now, rssi = rssi)
            }
        }
    }

    /**
     * PRESENCE record: upgrade the entry with name / role / app version / key.
     *
     * [verified] is the caller's Ed25519 verdict for v2 records (true only
     * when the signature checked out). Merge semantics (security fix #1):
     *  - key fields: a legacy record (no key) must not erase a known key;
     *  - verification: a v2 record sets it from [verified]; a legacy record
     *    DOWNGRADES to unverified — a verified peer silently reverting to
     *    unsigned presence is a substitution signal, never trusted silently.
     */
    suspend fun applyPresence(deviceId: String, record: PresenceRecord, verified: Boolean = false) {
        mutex.withLock {
            val now = nowMs()
            val existing = entries[deviceId]
            val signed = record.pubKeyEd25519 != null
            entries[deviceId] = if (existing != null) {
                existing.copy(
                    name = record.name,
                    role = record.role,
                    versionMajor = record.versionMajor,
                    versionMinor = record.versionMinor,
                    versionPatch = record.versionPatch,
                    // A legacy record (no key) must not erase a known key.
                    x25519Pub = record.x25519Pub ?: existing.x25519Pub,
                    ed25519Pub = record.pubKeyEd25519 ?: existing.ed25519Pub,
                    verified = if (signed) verified else false,
                    lastSeenAt = now,
                )
            } else {
                Entry(deviceId, name = record.name, role = record.role,
                    versionMajor = record.versionMajor, versionMinor = record.versionMinor,
                    versionPatch = record.versionPatch, lastSeenAt = now, rssi = 0,
                    x25519Pub = record.x25519Pub,
                    ed25519Pub = record.pubKeyEd25519,
                    verified = signed && verified)
            }
        }
    }

    /** Live entries (pruned), most recently seen first. */
    suspend fun peers(): List<Entry> {
        val now = nowMs()
        return mutex.withLock {
            val iterator = entries.entries.iterator()
            while (iterator.hasNext()) {
                if (now - iterator.next().value.lastSeenAt > ttlMs) iterator.remove()
            }
            entries.values.sortedByDescending { it.lastSeenAt }
        }
    }

    /** Display name for a deviceId, or null when unknown (caller falls back
     *  to a truncated deviceId). */
    suspend fun nameFor(deviceId: String): String? =
        mutex.withLock { entries[deviceId]?.name }

    suspend fun size(): Int = mutex.withLock { entries.size }

    suspend fun clear() = mutex.withLock { entries.clear() }
}