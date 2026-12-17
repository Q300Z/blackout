package com.maalsi.blackout.p2p

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
 * Audit cause #6 — dedup by X25519 fingerprint: BLE RPAs rotate, so the scan
 * "address" (deviceId) is NOT a stable identity — one device observed under
 * two RPAs used to produce two entries (duplicate rows in the DHT table,
 * duplicated DM candidates). Entries are now keyed by the X25519 fingerprint
 * of the key advertised in PRESENCE whenever it is known (mandatory in v2
 * signed records, optional in legacy ones), with a secondary deviceId →
 * fingerprint index:
 *  - scan-only observations (no key yet) stay keyed by deviceId;
 *  - when a PRESENCE reveals the fingerprint, the entry is migrated to the
 *    fingerprint key and every deviceId seen for it maps to that key;
 *  - a legacy record without x25519Pub keeps the deviceId fallback — it can
 *    never erase or split a known fingerprint identity.
 * A device presenting a DIFFERENT X25519 key under a known deviceId is a key
 * rotation/substitution signal: the newest key wins for that deviceId, the
 * old entry expires via TTL (TOFU pinning lives app-side in PeerKeyStore).
 *
 * Entries expire after [ttlMs] of silence (90 s, reuses MeshUiState.PEER_TTL_MS).
 *
 * Thread-safety: [Mutex] — the scan collector and the envelope handler run on
 * different coroutines.
 */
class PeerRegistry(
    private val nowMs: () -> Long,
    private val ttlMs: Long = 90_000,
) {
    data class Entry(
        /** Most recently observed deviceId (RPA) — a display hint, not an identity. */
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

    /**
     * Entry store. Key = X25519 fingerprint (8 hex chars) whenever the peer's
     * key is known, else the deviceId (scan-only / legacy records).
     */
    private val entries = mutableMapOf<String, Entry>()

    /** Secondary index: every deviceId seen for a peer → its entry key. */
    private val deviceIdIndex = mutableMapOf<String, String>()

    /** Horodatage de la dernière publication du flux lors d'un scan (anti-tempête 10-30 Hz). */
    private var lastScanPublishAtMs = 0L

    private val _peersFlow = MutableStateFlow<List<Entry>>(emptyList())

    /** Flux réactif des pairs actifs triés par dernière détection décroissante. */
    val peersFlow: StateFlow<List<Entry>> = _peersFlow.asStateFlow()

    /** Publie la liste des pairs non expirés dans [_peersFlow] (appelant sous [mutex]). */
    private fun publishLocked(now: Long = nowMs()) {
        lastScanPublishAtMs = now
        _peersFlow.value = entries.values
            .filter { now - it.lastSeenAt <= ttlMs }
            .sortedByDescending { it.lastSeenAt }
    }

    /** Scan feed: refresh liveness/signal; keep any known identity fields. */
    suspend fun touchFromScan(deviceId: String, rssi: Int) {
        mutex.withLock {
            val now = nowMs()
            // A deviceId already mapped to a fingerprint entry updates THAT
            // entry (RPA rotation of a known peer); otherwise key = deviceId.
            val key = deviceIdIndex[deviceId] ?: deviceId
            val existing = entries[key]
            val isNew = existing == null
            entries[key] = if (existing != null) {
                existing.copy(deviceId = deviceId, lastSeenAt = now, rssi = rssi)
            } else {
                Entry(deviceId, name = null, role = PresenceRecord.ROLE_USER,
                    versionMajor = 0, versionMinor = 0, versionPatch = 0,
                    lastSeenAt = now, rssi = rssi)
            }
            deviceIdIndex[deviceId] = key
            if (isNew || now - lastScanPublishAtMs >= 1_000L) {
                publishLocked(now)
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
     *
     * Audit cause #6: when [record] carries an X25519 key, the entry key is
     * the fingerprint — an existing legacy entry for the same deviceId is
     * migrated, and the same key seen under another deviceId merges into the
     * same entry instead of duplicating it.
     */
    suspend fun applyPresence(deviceId: String, record: PresenceRecord, verified: Boolean = false) {
        mutex.withLock {
            val now = nowMs()
            val fingerprint = record.x25519Pub?.let { x25519Fingerprint(it) }
            val key = resolveKeyLocked(deviceId, fingerprint)
            val signed = record.pubKeyEd25519 != null
            val existing = entries[key]
            entries[key] = if (existing != null) {
                existing.copy(
                    deviceId = deviceId,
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
            deviceIdIndex[deviceId] = key
            publishLocked(now)
        }
    }

    /**
     * Audit cause #6 — resolve (and migrate) the entry key for a PRESENCE
     * seen from [deviceId]. Caller must hold [mutex].
     *
     * - no fingerprint (legacy record): keep the deviceId key (or whatever
     *   the index already maps it to — a known fingerprint is never split);
     * - fingerprint == mapped key: plain update;
     * - mapped key is a LEGACY entry: migrate it to the fingerprint key;
     * - mapped key is another fingerprint: key rotation/substitution — the
     *   newest key wins for this deviceId (the old entry expires via TTL);
     * - unmapped deviceId: key by fingerprint (merges when the fingerprint
     *   was already seen under another deviceId).
     */
    private fun resolveKeyLocked(deviceId: String, fingerprint: String?): String {
        val mapped = deviceIdIndex[deviceId]
        if (fingerprint == null) return mapped ?: deviceId
        if (mapped == null || mapped == fingerprint) return fingerprint
        val mappedEntry = entries[mapped]
        if (mappedEntry == null || mappedEntry.x25519Pub == null) {
            // Legacy entry observed under this deviceId → migrate to fingerprint.
            if (mappedEntry != null && !entries.containsKey(fingerprint)) {
                entries[fingerprint] = mappedEntry
            }
            entries.remove(mapped)
            // Every deviceId pointing at the old key follows the migration.
            for (alias in deviceIdIndex.keys.filter { deviceIdIndex[it] == mapped }) {
                deviceIdIndex[alias] = fingerprint
            }
            return fingerprint
        }
        // A DIFFERENT fingerprint was pinned for this deviceId (rotation):
        // the newest key wins, the old entry stays until TTL.
        return fingerprint
    }

    /** Supprime les entrées expirées de [entries] et [deviceIdIndex] sous [mutex]. */
    private fun pruneExpiredLocked(now: Long): Int {
        var removed = 0
        val iterator = entries.entries.iterator()
        while (iterator.hasNext()) {
            val expired = iterator.next()
            if (now - expired.value.lastSeenAt > ttlMs) {
                val staleKey = expired.key
                iterator.remove()
                deviceIdIndex.values.removeAll { it == staleKey }
                removed++
            }
        }
        return removed
    }

    /** Purge explicitement les pairs expirés et publie le flux si au moins une entrée a été retirée. */
    suspend fun pruneExpired(): Int {
        val now = nowMs()
        return mutex.withLock {
            val removed = pruneExpiredLocked(now)
            if (removed > 0) {
                publishLocked(now)
            }
            removed
        }
    }

    /** Live entries (pruned), most recently seen first. */
    suspend fun peers(): List<Entry> {
        val now = nowMs()
        return mutex.withLock {
            if (pruneExpiredLocked(now) > 0) {
                publishLocked(now)
            }
            entries.values.sortedByDescending { it.lastSeenAt }
        }
    }

    /** Display name for a deviceId (via the secondary index), or null when
     *  unknown (caller falls back to a truncated deviceId). */
    suspend fun nameFor(deviceId: String): String? =
        mutex.withLock { entries[deviceIdIndex[deviceId] ?: deviceId]?.name }

    /** Display name for a peer identified by its X25519 fingerprint (stable
     *  identity — survives RPA rotation), or null when unknown. */
    suspend fun nameForFingerprint(fingerprint: String): String? =
        mutex.withLock { entries[fingerprint]?.name }

    suspend fun size(): Int = mutex.withLock { entries.size }

    /** Drop a scan-only entry mapped to [deviceId] (e.g. self-advert loopback). */
    suspend fun removeScanEntry(deviceId: String) {
        mutex.withLock {
            val key = deviceIdIndex.remove(deviceId) ?: return
            if (entries[key]?.x25519Pub == null) {
                entries.remove(key)
                publishLocked()
            }
        }
    }

    suspend fun clear() = mutex.withLock {
        entries.clear()
        deviceIdIndex.clear()
        lastScanPublishAtMs = 0L
        _peersFlow.value = emptyList()
    }
}