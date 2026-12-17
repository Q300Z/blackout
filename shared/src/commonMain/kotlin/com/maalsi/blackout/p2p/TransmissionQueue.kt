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
 *  RELAY items stay in RELAYING while they rebroadcast (hop+1, ~12 s).
 *  P4d: a user-visible job that failed because every link was down (phone
 *  asleep, Wi-Fi Direct group gone, BLE throttled) goes QUEUED → WAITING
 *  (non-terminal → persisted) and is re-enqueued when its backoff elapses or
 *  the Wi-Fi Direct link comes back up. */
enum class TransmissionState { QUEUED, BROADCASTING, RELAYING, WAITING, DONE, FAILED }

/** Terminal states: the job is finished and its envelope can be evicted. */
val TransmissionState.isTerminal: Boolean
    get() = this == TransmissionState.DONE || this == TransmissionState.FAILED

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
    /** P4d: wall-clock of the next automatic retry (WAITING state only, 0 otherwise). */
    val retryAtMs: Long = 0,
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
    /** Review §7.6: when the job reached a terminal state (0 = still active)
     *  — drives the age-based eviction of DONE/FAILED jobs. */
    var endedAtMs: Long = 0,
    /** Identifiant source à exclure lors d'un relai (évite la boucle de réémission). */
    val excludeSourceId: String? = null,
    /** P4d: wall-clock of the next automatic retry while WAITING (0 otherwise). */
    var retryAtMs: Long = 0,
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
        if (persisted.isEmpty()) return
        val restoredJobs = mutableListOf<TransmissionJob>()
        mutex.withLock {
            val now = nowMs()
            for (p in persisted.take(MAX_JOBS)) {
                restoredJobs += enqueueLocked(p.kind, p.label, p.envelope, p.durationMs, null, now)
            }
        }
        for (job in restoredJobs) {
            channel.trySend(job)
        }
        persistSnapshot()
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
    suspend fun enqueue(
        kind: TransmissionKind,
        label: String,
        envelope: ByteArray,
        durationMs: Long,
        excludeSourceId: String? = null,
    ): Long {
        val job = mutex.withLock {
            enqueueLocked(kind, label, envelope, durationMs, excludeSourceId, nowMs())
        }
        channel.trySend(job)
        persistSnapshot()
        return job.id
    }

    /** Insère un job dans le store et publie l'élément visible associé (appelant sous [mutex]). */
    private fun enqueueLocked(
        kind: TransmissionKind,
        label: String,
        envelope: ByteArray,
        durationMs: Long,
        excludeSourceId: String?,
        now: Long,
    ): TransmissionJob {
        val id = nextId++
        val job = TransmissionJob(id, kind, label, envelope, durationMs, excludeSourceId = excludeSourceId)
        jobs[id] = job
        evictOldJobsLocked()
        val item = TransmissionItem(
            id = id, kind = kind, label = label,
            state = TransmissionState.QUEUED, chunkDone = 0, chunkTotal = 0,
            startedAtMs = now, endedAtMs = null, attempts = 0,
        )
        _items.value = (listOf(item) + _items.value).take(MAX_VISIBLE)
        return job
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
        mutex.withLock { jobs[id]?.apply { state = TransmissionState.DONE; endedAtMs = now } }
        update(id) { it.copy(state = TransmissionState.DONE, endedAtMs = now) }
        persistSnapshot()
    }

    suspend fun fail(id: Long) {
        busy = false
        val now = nowMs()
        mutex.withLock { jobs[id]?.apply { state = TransmissionState.FAILED; endedAtMs = now } }
        update(id) { it.copy(state = TransmissionState.FAILED, endedAtMs = now) }
        persistSnapshot()
    }

    /**
     * P4d — park a failed user-visible transmission in WAITING (non-terminal,
     * therefore persisted: it survives process death) and re-enqueue it once
     * [retryAtMs] has elapsed — or immediately when [retryDueWaiting] is
     * called with `force` because the Wi-Fi Direct link just came back up.
     * Returns false when the id is unknown or already terminal.
     */
    suspend fun scheduleRetry(id: Long, retryAtMs: Long): Boolean {
        busy = false
        val updated = mutex.withLock {
            val job = jobs[id] ?: return@withLock false
            if (job.state.isTerminal) return@withLock false
            // NB: attempts is NOT bumped here — it counts actual send attempts
            // (bumped by [retry] when the job is re-enqueued). The engine asks
            // the policy for delay(attempts + 1) = delay of the NEXT attempt.
            job.state = TransmissionState.WAITING
            job.retryAtMs = retryAtMs
            job.endedAtMs = 0
            val item = TransmissionItem(
                id = job.id, kind = job.kind, label = job.label,
                state = TransmissionState.WAITING, chunkDone = 0, chunkTotal = 0,
                startedAtMs = nowMs(), endedAtMs = null, attempts = job.attempts,
                retryAtMs = retryAtMs,
            )
            _items.value = _items.value.map { if (it.id == id) item else it }
            true
        }
        if (updated) persistSnapshot()
        return updated
    }

    /**
     * P4d — re-enqueue WAITING jobs whose backoff elapsed, or ALL WAITING
     * jobs when [force] (the Wi-Fi Direct link just came back: retry now
     * instead of waiting for the backoff). Returns the number re-enqueued.
     */
    suspend fun retryDueWaiting(force: Boolean): Int {
        val dueIds = mutex.withLock {
            jobs.values
                .filter {
                    it.state == TransmissionState.WAITING &&
                        (force || it.retryAtMs in 1..nowMs())
                }
                .map { it.id }
        }
        var requeued = 0
        for (id in dueIds) {
            if (retry(id)) requeued++
        }
        return requeued
    }

    /** Re-enqueue a FAILED or WAITING item (manual retry / supervisor),
     *  attempts bumped. Returns false when the id is unknown or not retryable. */
    suspend fun retry(id: Long): Boolean {
        val jobToRetry = mutex.withLock {
            val job = jobs[id] ?: return false
            val state = _items.value.firstOrNull { it.id == id }?.state
            val canRetry = state == TransmissionState.FAILED || state == TransmissionState.WAITING
            if (!canRetry) return false
            job.attempts += 1
            job.state = TransmissionState.QUEUED
            job.endedAtMs = 0
            job.retryAtMs = 0
            val item = TransmissionItem(
                id = job.id, kind = job.kind, label = job.label,
                state = TransmissionState.QUEUED, chunkDone = 0, chunkTotal = 0,
                startedAtMs = nowMs(), endedAtMs = null, attempts = job.attempts,
            )
            _items.value = _items.value.map { if (it.id == id) item else it }
            job
        }
        channel.trySend(jobToRetry)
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
     * Review §7 point 6 — terminal-job eviction. Jobs hold their whole
     * envelope (ByteArray); on a chatty mesh the epidemic RELAY items alone
     * would grow the map unbounded. Policy:
     *  - DONE/FAILED jobs older than [TERMINAL_RETENTION_MS] are evicted
     *    (age-based), and their visible item goes with them so the UI and the
     *    retry path stay consistent;
     *  - beyond [MAX_JOBS] retained jobs, the OLDEST terminal jobs are evicted
     *    first (cap-based);
     *  - ACTIVE jobs (QUEUED / BROADCASTING / RELAYING) are NEVER evicted —
     *    they hold work that has not run yet; the queue drains one advertiser
     *    at a time, so the active set stays small in practice.
     * Callers must hold [mutex].
     */
    private fun evictOldJobsLocked() {
        val now = nowMs()
        // 1) Age-based: terminal jobs past the retention window.
        val expiredTerminal = jobs.values
            .filter { it.state.isTerminal && now - it.endedAtMs > TERMINAL_RETENTION_MS }
        if (expiredTerminal.isNotEmpty()) {
            evictLocked(expiredTerminal)
        }
        // 2) Cap-based: oldest terminal jobs first, never active ones.
        if (jobs.size > MAX_JOBS) {
            val oldestTerminal = jobs.values
                .filter { it.state.isTerminal }
                .sortedBy { it.endedAtMs }
            evictLocked(oldestTerminal.take(jobs.size - MAX_JOBS))
        }
    }

    /** Remove [victims] from the job store and from the visible list. */
    private fun evictLocked(victims: List<TransmissionJob>) {
        if (victims.isEmpty()) return
        val victimIds = victims.map { it.id }.toSet()
        for (id in victimIds) jobs.remove(id)
        _items.value = _items.value.filterNot { it.id in victimIds }
    }

    /**
     * Test hook (review §7.6): ids of the jobs currently retained, oldest
     * first — lets unit tests assert the eviction policy without reaching
     * into the private store.
     */
    suspend fun retainedJobs(): List<Long> = mutex.withLock { jobs.keys.sorted() }

    companion object {
        /** Keep the queue UI short: newest 20 items. */
        const val MAX_VISIBLE = 20

        /** Hard cap on retained jobs (envelope payloads); oldest terminal evicted first. */
        const val MAX_JOBS = 100

        /** Review §7.6: DONE/FAILED jobs are evicted after 24 h. */
        const val TERMINAL_RETENTION_MS = 24 * 3_600_000L
    }
}