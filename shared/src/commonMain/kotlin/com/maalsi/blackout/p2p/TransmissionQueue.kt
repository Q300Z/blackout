package com.maalsi.blackout.p2p

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** What a queued transmission carries. */
enum class TransmissionKind {
    /** Locally composed alert (admin composer / demo sender). */
    ALERT,

    /** Epidemic rebroadcast of a received alert (hop+1). */
    RELAY,

    /** Identity handshake — sent directly when idle, never shown in the UI. */
    PRESENCE,

    /** Private 1-à-1 message (P4b): encrypted TYPE_MESSAGE body, flood-relayed. */
    MESSAGE,
}

/** State machine (docs/P4A-PLAN.md §8): QUEUED → BROADCASTING i/n → DONE | FAILED.
 *  RELAY items stay in RELAYING while they rebroadcast (hop+1, ~12 s). */
enum class TransmissionState { QUEUED, BROADCASTING, RELAYING, DONE, FAILED }

/**
 * F7b — durability hook for the transmission queue. Jobs in a NON-terminal
 * state (QUEUED / BROADCASTING / RELAYING) are persisted through this hook so
 * an in-flight alert/message survives process death (crash, LMK, reboot —
 * paired with the BootCompletedReceiver). Terminal jobs (DONE/FAILED) are
 * NOT persisted: queue history is ephemeral UI state by design.
 *
 * Implementations live outside `shared` (they need a real store — the app
 * wires a file-based one). [save] receives the full list of non-terminal
 * jobs after every mutation; [load] is called once at startup.
 */
data class PersistedTransmission(
    val kind: TransmissionKind,
    val label: String,
    val envelope: ByteArray,
    val durationMs: Long,
) {
    override fun equals(other: Any?): Boolean =
        other is PersistedTransmission &&
            kind == other.kind && label == other.label &&
            envelope.contentEquals(other.envelope) && durationMs == other.durationMs

    override fun hashCode(): Int {
        var result = kind.hashCode()
        result = 31 * result + label.hashCode()
        result = 31 * result + envelope.contentHashCode()
        result = 31 * result + durationMs.hashCode()
        return result
    }
}

interface QueuePersistence {
    /** Jobs to resume after startup (empty when nothing was saved). */
    suspend fun load(): List<PersistedTransmission>

    /** Full snapshot of the current non-terminal jobs (oldest state first). */
    suspend fun save(jobs: List<PersistedTransmission>)
}

/** One queue entry as shown on the "Transmissions" screen. */
data class TransmissionItem(
    val id: Long,
    val kind: TransmissionKind,
    val label: String,
    val state: TransmissionState,
    val chunkDone: Int,
    val chunkTotal: Int,
    val startedAtMs: Long,
    val endedAtMs: Long?,
    val attempts: Int,
) {
    val isFinished: Boolean get() = state == TransmissionState.DONE || state == TransmissionState.FAILED
    val isSuccess: Boolean get() = state == TransmissionState.DONE
    val durationMs: Long? get() = if (endedAtMs != null) endedAtMs - startedAtMs else null
}

/** Internal payload of a queued job (kept in the queue for retry). */
class TransmissionJob(
    val id: Long,
    val kind: TransmissionKind,
    val label: String,
    val envelope: ByteArray,
    val durationMs: Long,
    var attempts: Int = 0,
    /** F7b: mirrors the visible item's state — drives the persistence filter. */
    var state: TransmissionState = TransmissionState.QUEUED,
)

/**
 * Asynchronous transmission queue: publishing an alert no longer blocks the
 * caller for ~30 s — items are enqueued and a single worker coroutine (owned
 * by GossipEngine) broadcasts them one at a time (half-duplex: one
 * advertiser), updating per-item chunk progress for the UI.
 *
 * Thread-safety: [Mutex] around the visible list + job store; the wakeup
 * channel is unlimited so the worker never drops a job.
 */
class TransmissionQueue(
    private val nowMs: () -> Long,
    /** F7b: optional durability — non-terminal jobs survive process death. */
    private val persistence: QueuePersistence? = null,
) {

    private val mutex = Mutex()
    private val channel = Channel<TransmissionJob>(Channel.UNLIMITED)
    private val _items = MutableStateFlow<List<TransmissionItem>>(emptyList())

    /**
     * F7b — resume non-terminal jobs saved by a previous process (call once,
     * before the worker loop starts). Restored jobs get FRESH ids and re-enter
     * the channel as QUEUED; a BROADCASTING job interrupted mid-flight is
     * simply re-broadcast (idempotent at the dedup layer: alert dedup by
     * alertId, message dedup by msgId).
     */
    suspend fun restore() {
        val persisted = persistence?.load() ?: return
        for (p in persisted.take(MAX_JOBS)) {
            enqueue(p.kind, p.label, p.envelope, p.durationMs)
        }
    }

    /** Visible queue (newest first), capped at [MAX_VISIBLE]. */
    val items: StateFlow<List<TransmissionItem>> = _items.asStateFlow()

    private val jobs = mutableMapOf<Long, TransmissionJob>()
    private var nextId = 1L

    /** True while the worker is broadcasting an item (advertiser busy). */
    @Volatile
    var busy: Boolean = false
        private set

    /** Enqueue without blocking the caller's work. Returns the item id
     *  (for progress updates). */
    suspend fun enqueue(kind: TransmissionKind, label: String, envelope: ByteArray, durationMs: Long): Long {
        val id: Long
        val job: TransmissionJob
        mutex.withLock {
            id = nextId++
            job = TransmissionJob(id, kind, label, envelope, durationMs)
            jobs[id] = job
            evictOldJobsLocked()
            val item = TransmissionItem(
                id = id, kind = kind, label = label,
                state = TransmissionState.QUEUED, chunkDone = 0, chunkTotal = 0,
                startedAtMs = nowMs(), endedAtMs = null, attempts = 0,
            )
            _items.value = (listOf(item) + _items.value).take(MAX_VISIBLE)
        }
        channel.trySend(job)
        persistSnapshot()
        return id
    }

    /** Worker: suspends until the next job is available. */
    suspend fun take(): TransmissionJob = channel.receive()

    /** Mark an item as actively broadcasting (ALERT) or relaying (RELAY). */
    suspend fun start(job: TransmissionJob) {
        busy = true
        val state = if (job.kind == TransmissionKind.RELAY) TransmissionState.RELAYING
        else TransmissionState.BROADCASTING
        job.state = state
        update(job.id) { it.copy(state = state, attempts = job.attempts) }
    }

    suspend fun progress(id: Long, chunkDone: Int, chunkTotal: Int) {
        update(id) { it.copy(chunkDone = chunkDone, chunkTotal = chunkTotal) }
    }

    suspend fun complete(id: Long) {
        busy = false
        val now = nowMs()
        mutex.withLock { jobs[id]?.state = TransmissionState.DONE }
        update(id) { it.copy(state = TransmissionState.DONE, endedAtMs = now) }
        persistSnapshot()
    }

    suspend fun fail(id: Long) {
        busy = false
        mutex.withLock { jobs[id]?.state = TransmissionState.FAILED }
        update(id) { it.copy(state = TransmissionState.FAILED, endedAtMs = nowMs()) }
        persistSnapshot()
    }

    /** Re-enqueue a FAILED item (retry), attempts bumped. Returns false when
     *  the id is unknown or not FAILED. */
    suspend fun retry(id: Long): Boolean {
        val job = mutex.withLock { jobs[id] } ?: return false
        val canRetry = mutex.withLock {
            _items.value.firstOrNull { it.id == id }?.state == TransmissionState.FAILED
        }
        if (!canRetry) return false
        job.attempts += 1
        job.state = TransmissionState.QUEUED
        val item = TransmissionItem(
            id = job.id, kind = job.kind, label = job.label,
            state = TransmissionState.QUEUED, chunkDone = 0, chunkTotal = 0,
            startedAtMs = nowMs(), endedAtMs = null, attempts = job.attempts,
        )
        channel.trySend(job)
        update(id) { item }
        persistSnapshot()
        return true
    }

    private suspend fun update(id: Long, transform: (TransmissionItem) -> TransmissionItem) {
        mutex.withLock {
            _items.value = _items.value.map { if (it.id == id) transform(it) else it }
        }
    }

    /**
     * F7b — snapshot the NON-terminal jobs to [persistence] (no-op when the
     * hook is null). Called after every mutation that can change the pending
     * set: enqueue, retry, complete, fail. Failures of the hook itself must
     * never break the queue.
     */
    private suspend fun persistSnapshot() {
        val hook = persistence ?: return
        val snapshot = mutex.withLock {
            jobs.values
                .filter { it.state != TransmissionState.DONE && it.state != TransmissionState.FAILED }
                .map { PersistedTransmission(it.kind, it.label, it.envelope, it.durationMs) }
        }
        try {
            hook.save(snapshot)
        } catch (_: Exception) {
            // Durability is best-effort; the mesh must never stall on disk I/O.
        }
    }

    /**
     * Evict the oldest non-visible jobs once the store exceeds [MAX_JOBS]:
     * jobs hold their whole envelope (ByteArray), and on a chatty mesh the
     * epidemic RELAY items alone would grow the map unbounded. Jobs still
     * visible in the UI (≤ [MAX_VISIBLE]) are never evicted, so retry keeps
     * working for anything the user can see. Callers must hold [mutex].
     */
    private fun evictOldJobsLocked() {
        if (jobs.size <= MAX_JOBS) return
        val visibleIds = _items.value.map { it.id }.toSet()
        for (id in jobs.keys.filter { it !in visibleIds }.sorted()) {
            if (jobs.size <= MAX_JOBS) break
            jobs.remove(id)
        }
    }

    companion object {
        /** Keep the queue UI short: newest 20 items. */
        const val MAX_VISIBLE = 20

        /** Hard cap on retained jobs (envelope payloads); oldest evicted first. */
        const val MAX_JOBS = 100
    }
}