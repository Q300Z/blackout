package com.maalsi.blackout.p2p

/**
 * Rôle local dans un groupe Wi-Fi Direct.
 */
enum class WifiRole {
    IDLE,
    GROUP_OWNER,
    CLIENT,
}

/**
 * Candidat à l'élection du Group Owner (GO) Wi-Fi Direct.
 */
data class Candidate(
    val fingerprint: String,
    val isAdmin: Boolean,
)

/**
 * Logique pure et déterministe d'élection du Group Owner (GO) Wi-Fi Direct.
 *
 * Règles de priorité :
 * 1. Aucun groupe n'est formé si aucun pair n'est présent (économie de batterie).
 * 2. Les nœuds administrateurs (`isAdmin == true`) priment sur les utilisateurs standard.
 * 3. À rôle égal, l'empreinte lexicographiquement la plus élevée l'emporte.
 */
object WifiGroupElection {

    /** Durée d'inactivité par défaut avant dissolution d'un GO sans client (3 minutes). */
    const val DEFAULT_IDLE_TIMEOUT_MS: Long = 180_000L

    private val candidateComparator: Comparator<Candidate> =
        compareBy<Candidate>({ it.isAdmin }, { it.fingerprint })

    /**
     * Élit le Group Owner déterministe parmi [self] et [peers].
     *
     * @return `null` si [peers] est vide (personne ne devient GO seul), sinon le candidat gagnant.
     */
    fun electGroupOwner(self: Candidate, peers: List<Candidate>): Candidate? {
        if (peers.isEmpty()) return null
        return (listOf(self) + peers).maxWith(candidateComparator)
    }

    /**
     * Retourne `true` si [candidate] a une priorité strictement supérieure à [other]
     * (les nœuds administrateurs priment, puis départage lexicographique sur `fingerprint`).
     */
    fun isHigherPriority(candidate: Candidate, other: Candidate): Boolean =
        candidateComparator.compare(candidate, other) > 0

    /**
     * Indique si le GO local ([self]) doit céder la propriété du groupe à l'émetteur
     * de [remoteInvite] pour éviter une situation de split-brain.
     */
    fun shouldYieldGroupOwnership(
        self: Candidate,
        remoteInvite: WifiInvite,
        remoteIsAdmin: Boolean = remoteInvite.isAdmin,
    ): Boolean {
        val remote = Candidate(
            fingerprint = remoteInvite.goFingerprint,
            isAdmin = remoteIsAdmin,
        )
        return isHigherPriority(remote, self)
    }

    /**
     * Indique si un GO sans aucun client connecté doit dissoudre son groupe après dépassement
     * du délai d'inactivité [idleTimeoutMs].
     */
    fun shouldTearDownIdleGo(
        connectedPeers: Int,
        idleSinceMs: Long?,
        nowMs: Long,
        idleTimeoutMs: Long = DEFAULT_IDLE_TIMEOUT_MS,
    ): Boolean = connectedPeers == 0 && idleSinceMs != null && nowMs - idleSinceMs >= idleTimeoutMs
}

/** Raccourci top-level vers [WifiGroupElection.electGroupOwner]. */
fun electGroupOwner(self: Candidate, peers: List<Candidate>): Candidate? =
    WifiGroupElection.electGroupOwner(self, peers)

/** Raccourci top-level vers [WifiGroupElection.isHigherPriority]. */
fun isHigherPriority(candidate: Candidate, other: Candidate): Boolean =
    WifiGroupElection.isHigherPriority(candidate, other)

/** Raccourci top-level vers [WifiGroupElection.shouldYieldGroupOwnership]. */
fun shouldYieldGroupOwnership(
    self: Candidate,
    remoteInvite: WifiInvite,
    remoteIsAdmin: Boolean = remoteInvite.isAdmin,
): Boolean = WifiGroupElection.shouldYieldGroupOwnership(self, remoteInvite, remoteIsAdmin)

/** Raccourci top-level vers [WifiGroupElection.shouldTearDownIdleGo]. */
fun shouldTearDownIdleGo(
    connectedPeers: Int,
    idleSinceMs: Long?,
    nowMs: Long,
    idleTimeoutMs: Long = WifiGroupElection.DEFAULT_IDLE_TIMEOUT_MS,
): Boolean = WifiGroupElection.shouldTearDownIdleGo(connectedPeers, idleSinceMs, nowMs, idleTimeoutMs)
