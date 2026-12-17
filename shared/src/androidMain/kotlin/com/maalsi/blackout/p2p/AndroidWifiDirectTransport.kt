package com.maalsi.blackout.p2p

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.wifi.WifiManager
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pGroup
import android.net.wifi.p2p.WifiP2pInfo
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Looper
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.io.InputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume

/**
 * Implémentation Android du transport [EnvelopeTransport] reposant sur Wi-Fi Direct (API 29+).
 *
 * Fonctionne sans boîte de dialogue système grâce à la signalisation hors-bande via BLE :
 * - Le nœud élu par [WifiGroupElection] crée un groupe autonome (`createGroup` avec SSID et
 *   passphrase aléatoires), attend la confirmation `groupFormed` puis ouvre un [ServerSocket] TCP
 *   lié exclusivement à l'adresse du Group Owner.
 * - Les clients reçoivent l'invitation [WifiInvite] via BLE, rejoignent le groupe via
 *   `WifiP2pManager.connect` avec `WifiP2pConfig.Builder`, puis ouvrent une connexion TCP vers
 *   le Group Owner en liant la socket au réseau P2P (`ConnectivityManager`).
 * - Les enveloppes sont cadrées en binaire par [WifiFrameCodec] avec keepalive et limitation de débit.
 */
class AndroidWifiDirectTransport(
    context: Context,
    private val scope: CoroutineScope,
    private val localPresenceProvider: suspend () -> ByteArray?,
    private val onLocalInviteReady: suspend (WifiInvite) -> Unit,
) : EnvelopeTransport {

    private companion object {
        private const val TAG = "AndroidWifiDirect"
        private const val GO_HOST = "192.168.49.1"
        // P2P_ACTION_SUCCESS : voir P2pActionOutcome.kt (top-level, même package).
        private const val CLIENT_TCP_CONNECT_TIMEOUT_MS = 8_000
        private const val P2P_CALL_TIMEOUT_MS = 5_000L
        private const val GO_CONFIRM_TIMEOUT_MS = 8_000L
        private const val GO_CONFIRM_POLL_INTERVAL_MS = 250L
        private const val POST_REMOVE_GROUP_DELAY_MS = 500L
        private const val INVITE_BROADCAST_INTERVAL_MS = 12_000L
        private const val SEND_TIMEOUT_MS = 2_000L
        private const val SOCKET_READ_TIMEOUT_MS = 30_000
        private const val HEARTBEAT_INTERVAL_MS = 10_000L
        private const val MAX_CLIENTS = 8
        private const val MAX_FRAMES_PER_SECOND = 30
        private const val CLIENT_WATCHDOG_TIMEOUT_MS = 15_000L
        private const val ELECTION_INVITE_TIMEOUT_MS = 25_000L
        private const val ELECT_COOLDOWN_MS = 60_000L
        private const val PASSPHRASE_LENGTH = 16
        private const val PASSPHRASE_ALPHABET =
            "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789"
        private const val SSID_SUFFIX_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
        private val BUSY_RETRY_DELAYS_MS = longArrayOf(600L, 1_200L, 2_000L)
        private val P2P_ADDR_RETRY_DELAYS_MS = longArrayOf(300L, 500L, 800L, 1_000L, 1_000L)
    }

    private class PeerSocket(
        val id: String,
        val socket: Socket,
        val writeMutex: Mutex = Mutex(),
    )

    private val appContext = context.applicationContext
    private val secureRandom = SecureRandom()
    private val clientCounter = AtomicInteger(0)
    private val closed = AtomicBoolean(false)
    private val receiverRegistered = AtomicBoolean(false)

    @OptIn(ExperimentalCoroutinesApi::class)
    private val ioDispatcher = Dispatchers.IO.limitedParallelism(MAX_CLIENTS + 4)

    private val wifiManager: WifiManager? =
        appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    private val wifiP2pManager: WifiP2pManager? =
        appContext.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager
    private val connectivityManager: ConnectivityManager? =
        appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    private val channelListener = WifiP2pManager.ChannelListener {
        if (closed.get()) return@ChannelListener
        Log.w(TAG, "Canal Wi-Fi Direct déconnecté, nettoyage de l'état et réinitialisation")
        scope.launch {
            roleMutex.withLock {
                if (closed.get()) return@withLock
                when (currentRole) {
                    WifiRole.GROUP_OWNER -> stopGroupOwnerLocked(
                        targetState = "Error",
                        lastError = "Wi-Fi Direct channel disconnected",
                    )
                    WifiRole.CLIENT -> stopClientLocked(
                        targetState = "Error",
                        lastError = "Wi-Fi Direct channel disconnected",
                    )
                    WifiRole.IDLE -> _health.update {
                        it.copy(lastError = "Wi-Fi Direct channel disconnected")
                    }
                }
                initChannel()
            }
        }
    }

    @Volatile
    private var wifiP2pChannel: WifiP2pManager.Channel? = null

    override val kind: TransportKind = TransportKind.WIFI_DIRECT

    private val _health = MutableStateFlow(WifiDirectHealth(enabled = true))
    override val health: StateFlow<WifiDirectHealth> = _health.asStateFlow()

    private val _inbound = MutableSharedFlow<InboundEnvelope>(extraBufferCapacity = 64)
    override fun inbound(): Flow<InboundEnvelope> = _inbound.asSharedFlow()

    private val roleMutex = Mutex()

    @Volatile
    private var currentRole: WifiRole = WifiRole.IDLE

    // Compteur monotone incrémenté à chaque transition de rôle pour rejeter les événements P2P périmés.
    private val roleEpoch = AtomicLong(0L)

    @Volatile
    private var clientGroupFormed: Boolean = false

    private var selfFingerprint: String? = null
    private var selfIsAdmin: Boolean = false

    @Volatile
    private var goIdleSinceMs: Long? = null

    private var currentGoInvite: WifiInvite? = null
    private var pendingClientInvite: WifiInvite? = null

    @Volatile
    private var pendingGoInfoDeferred: CompletableDeferred<WifiP2pInfo>? = null

    private var serverSocket: ServerSocket? = null
    private var serverAcceptJob: Job? = null
    private var inviteBroadcastJob: Job? = null
    private var clientConnectJob: Job? = null
    private var clientWatchdogJob: Job? = null

    private val peerSockets = ConcurrentHashMap<String, PeerSocket>()
    private val failedElectCooldowns = ConcurrentHashMap<String, Long>()
    private val lastInviteByFp = ConcurrentHashMap<String, Long>()
    private var watchedElectedFp: String? = null
    private var watchedElectedSinceMs: Long? = null

    private val p2pReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (closed.get() || intent == null) return
            when (intent.action) {
                WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION -> {
                    val state = intent.getIntExtra(
                        WifiP2pManager.EXTRA_WIFI_STATE,
                        WifiP2pManager.WIFI_P2P_STATE_DISABLED,
                    )
                    if (state != WifiP2pManager.WIFI_P2P_STATE_ENABLED) {
                        publishUnavailable("Wi-Fi is disabled")
                        scope.launch {
                            roleMutex.withLock {
                                if (closed.get()) return@withLock
                                when (currentRole) {
                                    WifiRole.GROUP_OWNER -> stopGroupOwnerLocked(updateHealth = false)
                                    WifiRole.CLIENT -> stopClientLocked(updateHealth = false)
                                    WifiRole.IDLE -> Unit
                                }
                                _health.update {
                                    it.copy(
                                        available = false,
                                        role = "Idle",
                                        state = "Unavailable",
                                        connectedPeers = 0,
                                        lastError = "Wi-Fi is disabled",
                                    )
                                }
                            }
                        }
                    } else {
                        val reason = checkPrerequisites()
                        if (reason != null) {
                            publishUnavailable(reason)
                        } else {
                            _health.update { it.copy(available = true, lastError = null) }
                        }
                    }
                }

                WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION -> {
                    requestConnectionInfoSafe()
                }

                WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION -> {
                    // La découverte des pairs passe par les annonces BLE et onPeerPresenceHint.
                }
            }
        }
    }

    init {
        initChannel()
        val reason = checkPrerequisites()
        if (reason != null) {
            publishUnavailable(reason)
        } else {
            _health.update {
                it.copy(
                    enabled = true,
                    available = true,
                    role = "Idle",
                    state = "Idle",
                    lastError = null,
                )
            }
        }
        registerP2pReceiver()
    }

    private fun initChannel() {
        val manager = wifiP2pManager ?: return
        wifiP2pChannel = try {
            manager.initialize(appContext, Looper.getMainLooper(), channelListener)
        } catch (e: Exception) {
            Log.w(TAG, "Échec d'initialisation du canal Wi-Fi Direct : ${e.message}")
            null
        }
    }

    override suspend fun send(envelope: ByteArray, excludeSourceId: String?): Boolean {
        if (closed.get()) return false
        val frame = try {
            WifiFrameCodec.encode(envelope)
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "Enveloppe ignorée à l'envoi : ${e.message}")
            return false
        }

        val targets = peerSockets.values
            .filter { excludeSourceId == null || it.id != excludeSourceId }
        if (targets.isEmpty()) return false

        val sentCount = coroutineScope {
            targets.map { peer ->
                async(ioDispatcher) {
                    val ok = withTimeoutOrNull(SEND_TIMEOUT_MS) {
                        try {
                            peer.writeMutex.withLock {
                                val out = peer.socket.getOutputStream()
                                out.write(frame)
                                out.flush()
                            }
                            true
                        } catch (e: IOException) {
                            Log.w(TAG, "Échec d'envoi vers ${peer.id}, fermeture socket : ${e.message}")
                            false
                        }
                    } ?: run {
                        Log.w(TAG, "Timeout d'envoi vers ${peer.id}, fermeture socket")
                        false
                    }
                    if (!ok) {
                        removePeerSocket(peer.id)
                    }
                    ok
                }
            }.awaitAll().count { it }
        }

        if (sentCount > 0) {
            _health.update { it.copy(envelopesSent = it.envelopesSent + 1L) }
            return true
        }
        return false
    }

    override fun onPeerPresenceHint(
        peers: List<PeerRegistry.Entry>,
        selfFingerprint: String?,
        selfIsAdmin: Boolean,
    ) {
        if (closed.get() || selfFingerprint.isNullOrBlank()) return
        val reason = checkPrerequisites()
        if (reason != null) {
            publishUnavailable(reason)
            return
        }

        val candidates = peers.mapNotNull { entry ->
            val pub = entry.x25519Pub ?: return@mapNotNull null
            Candidate(
                fingerprint = x25519Fingerprint(pub),
                isAdmin = entry.isAdmin,
            )
        }

        scope.launch {
            roleMutex.withLock {
                if (closed.get()) return@withLock
                this@AndroidWifiDirectTransport.selfFingerprint = selfFingerprint
                this@AndroidWifiDirectTransport.selfIsAdmin = selfIsAdmin

                val nowMs = System.currentTimeMillis()
                purgeExpiredCooldowns(nowMs)

                val selfCandidate = Candidate(selfFingerprint, selfIsAdmin)
                val eligibleCandidates = candidates.filter { candidate ->
                    (failedElectCooldowns[candidate.fingerprint] ?: 0L) <= nowMs
                }
                var elected = WifiGroupElection.electGroupOwner(selfCandidate, eligibleCandidates)

                // Timeout d'élection de 25 s : si le GO élu (autre que soi) n'a émis aucune
                // invitation, on le place en cooldown 60 s pour laisser un autre pair prendre le relais.
                if (elected != null && elected.fingerprint != selfFingerprint) {
                    if (watchedElectedFp != elected.fingerprint) {
                        watchedElectedFp = elected.fingerprint
                        watchedElectedSinceMs = nowMs
                    } else if (currentRole == WifiRole.IDLE) {
                        val watchedSince = watchedElectedSinceMs ?: nowMs
                        val lastInvite = lastInviteByFp[elected.fingerprint]
                        val inviteMissingSinceWatch = lastInvite == null || lastInvite < watchedSince
                        if (inviteMissingSinceWatch && nowMs - watchedSince >= ELECTION_INVITE_TIMEOUT_MS) {
                            val timedOutFp = elected.fingerprint
                            Log.w(
                                TAG,
                                "Timeout d'élection (${ELECTION_INVITE_TIMEOUT_MS} ms) pour GO $timedOutFp, cooldown ${ELECT_COOLDOWN_MS} ms",
                            )
                            failedElectCooldowns[timedOutFp] = nowMs + ELECT_COOLDOWN_MS
                            watchedElectedFp = null
                            watchedElectedSinceMs = null
                            val nextEligible = eligibleCandidates.filter { it.fingerprint != timedOutFp }
                            elected = WifiGroupElection.electGroupOwner(selfCandidate, nextEligible)
                        }
                    }
                } else {
                    watchedElectedFp = null
                    watchedElectedSinceMs = null
                }

                if (elected?.fingerprint == selfFingerprint) {
                    // Ne pas interrompre un rôle GO déjà actif ni une connexion client vers un GO supérieur.
                    val connectedToSuperiorGo = currentRole == WifiRole.CLIENT &&
                        pendingClientInvite?.let { invite ->
                            val goCandidate = peers.firstOrNull { entry ->
                                entry.x25519Pub?.let { x25519Fingerprint(it) } == invite.goFingerprint
                            }
                            WifiGroupElection.shouldYieldGroupOwnership(
                                self = selfCandidate,
                                remoteInvite = invite,
                                remoteIsAdmin = goCandidate?.isAdmin ?: invite.isAdmin,
                            )
                        } == true

                    if (currentRole == WifiRole.IDLE && !connectedToSuperiorGo) {
                        startGroupOwnerLocked(selfFingerprint)
                    }
                }

                // Évaluer l'inactivité GO dès que le nœud est GO sans aucun pair connecté,
                // indépendamment du résultat courant de l'élection.
                if (currentRole == WifiRole.GROUP_OWNER && peerSockets.isEmpty()) {
                    val shouldTearDown = WifiGroupElection.shouldTearDownIdleGo(
                        connectedPeers = 0,
                        idleSinceMs = goIdleSinceMs,
                        nowMs = nowMs,
                    )
                    if (shouldTearDown) {
                        Log.i(TAG, "Dissolution du groupe GO inactif (>= 180 s sans client)")
                        stopGroupOwnerLocked()
                    }
                }
            }
        }
    }

    override fun onWifiInviteReceived(invite: WifiInvite) {
        if (closed.get()) return
        Log.i(TAG, "WifiInvite received: $invite")
        val reason = checkPrerequisites()
        if (reason != null) {
            publishUnavailable(reason)
            return
        }

        lastInviteByFp[invite.goFingerprint] = System.currentTimeMillis()
        failedElectCooldowns.remove(invite.goFingerprint)

        scope.launch {
            roleMutex.withLock {
                if (closed.get()) return@withLock

                val localFp = selfFingerprint
                if (localFp != null && invite.goFingerprint == localFp) return@withLock

                if (currentRole == WifiRole.GROUP_OWNER) {
                    if (localFp != null &&
                        !WifiGroupElection.shouldYieldGroupOwnership(
                            self = Candidate(localFp, selfIsAdmin),
                            remoteInvite = invite,
                            remoteIsAdmin = invite.isAdmin,
                        )
                    ) {
                        return@withLock
                    }
                    Log.i(TAG, "Cession du rôle GO au profit de ${invite.goFingerprint}")
                    stopGroupOwnerLocked()
                }

                // En mode CLIENT, ne basculer vers une autre invite que si le nouveau GO
                // a une priorité strictement supérieure ou si le socket client n'est plus connecté.
                val existing = pendingClientInvite
                if (currentRole == WifiRole.CLIENT && existing != null) {
                    val socketConnected = peerSockets.containsKey(existing.goFingerprint)
                    val connecting = clientConnectJob?.isActive == true || clientWatchdogJob?.isActive == true
                    if (existing == invite && (socketConnected || connecting)) {
                        return@withLock
                    }
                    val incomingCandidate = Candidate(invite.goFingerprint, invite.isAdmin)
                    val existingCandidate = Candidate(existing.goFingerprint, existing.isAdmin)
                    if (socketConnected &&
                        !WifiGroupElection.isHigherPriority(incomingCandidate, existingCandidate)
                    ) {
                        return@withLock
                    }
                    stopClientLocked()
                } else if (currentRole == WifiRole.CLIENT) {
                    stopClientLocked()
                }

                startClientConnectLocked(invite)
            }
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return

        inviteBroadcastJob?.cancel()
        serverAcceptJob?.cancel()
        clientConnectJob?.cancel()
        clientWatchdogJob?.cancel()
        inviteBroadcastJob = null
        serverAcceptJob = null
        clientConnectJob = null
        clientWatchdogJob = null
        pendingGoInfoDeferred?.cancel()
        pendingGoInfoDeferred = null

        closeAllPeerSockets()
        closeServerSocket()

        if (receiverRegistered.compareAndSet(true, false)) {
            try {
                appContext.unregisterReceiver(p2pReceiver)
            } catch (_: IllegalArgumentException) {
                // Déjà désenregistré.
            }
        }

        val manager = wifiP2pManager
        val channel = wifiP2pChannel
        if (manager != null && channel != null) {
            try {
                manager.removeGroup(channel, null)
            } catch (e: SecurityException) {
                Log.w(TAG, "Nettoyage Wi-Fi P2P ignoré faute de permission : ${e.message}")
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                runCatching { channel.close() }
            }
        }
        wifiP2pChannel = null

        _health.update {
            it.copy(
                role = "Idle",
                state = "Inactive",
                connectedPeers = 0,
            )
        }
    }

    /**
     * Vérifie les prérequis matériels, OS (API 29+), état du Wi-Fi et permissions runtime.
     *
     * @return `null` si tout est prêt, ou un message en anglais décrivant la raison d'indisponibilité.
     */
    private fun checkPrerequisites(): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return "Wi-Fi Direct requires Android 10+"
        }
        if (wifiP2pManager == null || wifiP2pChannel == null) {
            return "Wi-Fi Direct is unavailable on this device"
        }
        val wifi = wifiManager ?: return "Wi-Fi manager is unavailable"
        if (!wifi.isWifiEnabled) {
            return "Wi-Fi is disabled"
        }
        val permission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.NEARBY_WIFI_DEVICES
        } else {
            Manifest.permission.ACCESS_FINE_LOCATION
        }
        val granted = appContext.checkSelfPermission(permission) ==
            PackageManager.PERMISSION_GRANTED
        if (!granted) {
            return "Missing runtime permission: $permission"
        }
        return null
    }

    private fun publishUnavailable(reason: String) {
        _health.update {
            it.copy(
                enabled = true,
                available = false,
                state = "Unavailable",
                lastError = reason,
            )
        }
    }

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    private fun registerP2pReceiver() {
        val filter = IntentFilter().apply {
            addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            appContext.registerReceiver(
                p2pReceiver,
                filter,
                Context.RECEIVER_NOT_EXPORTED,
            )
        } else {
            @Suppress("DEPRECATION")
            appContext.registerReceiver(p2pReceiver, filter)
        }
        receiverRegistered.set(true)
    }

    @SuppressLint("MissingPermission")
    private fun requestConnectionInfoSafe() {
        if (closed.get() || checkPrerequisites() != null) return
        val manager = wifiP2pManager ?: return
        val channel = wifiP2pChannel ?: return
        try {
            manager.requestConnectionInfo(channel) { info ->
                if (info != null && !closed.get()) {
                    val capturedEpoch = roleEpoch.get()
                    if (info.groupFormed && info.isGroupOwner) {
                        pendingGoInfoDeferred?.complete(info)
                    }
                    scope.launch {
                        handleConnectionInfo(info, capturedEpoch)
                    }
                }
            }
        } catch (e: SecurityException) {
            Log.w(TAG, "requestConnectionInfo refusé : ${e.message}")
        }
    }

    private suspend fun handleConnectionInfo(info: WifiP2pInfo, capturedEpoch: Long) {
        roleMutex.withLock {
            if (closed.get()) return@withLock
            // Ignorer tout événement périmé issu d'un removeGroup ou createGroup antérieur.
            if (capturedEpoch != roleEpoch.get()) return@withLock
            if (info.groupFormed && !info.isGroupOwner) {
                val invite = pendingClientInvite ?: return@withLock
                if (currentRole == WifiRole.CLIENT &&
                    !peerSockets.containsKey(invite.goFingerprint) &&
                    clientConnectJob?.isActive != true
                ) {
                    clientGroupFormed = true
                    clientWatchdogJob?.cancel()
                    clientWatchdogJob = null
                    val goHost = info.groupOwnerAddress?.hostAddress ?: GO_HOST
                    launchClientSocketJob(invite, goHost)
                }
            } else if (!info.groupFormed) {
                when (currentRole) {
                    WifiRole.CLIENT -> {
                        // Ne fermer que si le groupe client avait été formé ; sinon laisser le watchdog décider.
                        if (clientGroupFormed) {
                            stopClientLocked()
                        }
                    }
                    WifiRole.GROUP_OWNER -> {
                        // Double vérification avant de détruire un groupe GO actif.
                        val manager = wifiP2pManager
                        val channel = wifiP2pChannel
                        val fresh = if (manager != null && channel != null) {
                            requestConnectionInfoSuspending(manager, channel)
                        } else {
                            null
                        }
                        if (fresh?.groupFormed != true) {
                            stopGroupOwnerLocked()
                        }
                    }
                    WifiRole.IDLE -> Unit
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun startGroupOwnerLocked(fingerprint: String) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val manager = wifiP2pManager ?: return
        val channel = wifiP2pChannel ?: return

        roleEpoch.incrementAndGet()

        val ssid = "DIRECT-BK-${fingerprint.take(4).uppercase()}-${generateSsidSuffix()}"
        val passphrase = generatePassphrase()

        val config = try {
            try {
                WifiP2pConfig.Builder()
                    .setNetworkName(ssid)
                    .setPassphrase(passphrase)
                    .setGroupOperatingBand(WifiP2pConfig.GROUP_OWNER_BAND_2GHZ)
                    .enablePersistentMode(false)
                    .build()
            } catch (_: Exception) {
                WifiP2pConfig.Builder()
                    .setNetworkName(ssid)
                    .setPassphrase(passphrase)
                    .setGroupOperatingBand(WifiP2pConfig.GROUP_OWNER_BAND_AUTO)
                    .enablePersistentMode(false)
                    .build()
            }
        } catch (e: IllegalArgumentException) {
            Log.e(TAG, "Configuration Wi-Fi Direct GO invalide : ${e.message}")
            _health.update {
                it.copy(
                    role = "Idle",
                    state = "Error",
                    lastError = "Invalid Wi-Fi Direct group configuration: ${e.message}",
                )
            }
            return
        }

        _health.update {
            it.copy(
                available = true,
                role = "GroupOwner",
                state = "Starting",
                lastError = null,
            )
        }

        // Nettoyage conditionnel d'un éventuel groupe résiduel (contournement BUSY Samsung/Sony).
        removeGroupBestEffort(manager, channel)

        val createFailure = retryOnBusy {
            createGroupSuspending(manager, channel, config)
        }
        if (createFailure != null) {
            currentRole = WifiRole.IDLE
            _health.update {
                it.copy(
                    role = "Idle",
                    state = "Error",
                    lastError = "Failed to create Wi-Fi Direct group",
                )
            }
            return
        }

        // Attendre la confirmation effective du groupe GO avant d'ouvrir le ServerSocket.
        val confirmedInfo = awaitGroupOwnerConfirmation(manager, channel)
        if (confirmedInfo == null || !confirmedInfo.groupFormed || !confirmedInfo.isGroupOwner) {
            Log.w(TAG, "Confirmation groupe GO expirée après ${GO_CONFIRM_TIMEOUT_MS} ms")
            removeGroupBestEffort(manager, channel)
            currentRole = WifiRole.IDLE
            _health.update {
                it.copy(
                    role = "Idle",
                    state = "Error",
                    lastError = "Wi-Fi Direct group confirmation timed out",
                )
            }
            return
        }

        val server = try {
            withContext(ioDispatcher) {
                val bindAddress = confirmedInfo.groupOwnerAddress ?: InetAddress.getByName(GO_HOST)
                // Audit 2026-12 : la confirmation de groupe peut arriver avant que p2p0
                // n'ait son adresse → EADDRNOTAVAIL au bind. Le client retryait déjà son
                // adresse (P2P_ADDR_RETRY_DELAYS_MS) ; le GO applique la même politique.
                P2pBindRetry.retryOnAddressError(
                    delaysMs = P2P_ADDR_RETRY_DELAYS_MS,
                    onRetry = { attempt, error, delayMs ->
                        Log.w(TAG, "Bind GO ${error.message} — retry $attempt dans ${delayMs} ms")
                    },
                    block = {
                        val socket = ServerSocket()
                        try {
                            socket.reuseAddress = true
                            socket.bind(InetSocketAddress(bindAddress, 0))
                            socket
                        } catch (e: IOException) {
                            // Ne pas laisser fuir un file descriptor si le bind échoue.
                            runCatching { socket.close() }
                            throw e
                        }
                    },
                )
            }
        } catch (e: IOException) {
            Log.e(TAG, "Impossible d'ouvrir le ServerSocket GO : ${e.message}", e)
            removeGroupBestEffort(manager, channel)
            currentRole = WifiRole.IDLE
            _health.update {
                it.copy(
                    role = "Idle",
                    state = "Error",
                    lastError = "Failed to open GO ServerSocket: ${e.message}",
                )
            }
            return
        }

        val localPort = server.localPort
        val invite = WifiInvite(
            goFingerprint = fingerprint,
            port = localPort,
            ssid = ssid,
            passphrase = passphrase,
            isAdmin = selfIsAdmin,
        )

        serverSocket = server
        currentRole = WifiRole.GROUP_OWNER
        roleEpoch.incrementAndGet()
        currentGoInvite = invite
        goIdleSinceMs = System.currentTimeMillis()
        Log.i(TAG, "GO ready: ssid=$ssid port=$localPort")

        _health.update {
            it.copy(
                available = true,
                role = "GroupOwner",
                state = "Active",
                connectedPeers = peerSockets.size,
                lastError = null,
            )
        }

        inviteBroadcastJob?.cancel()
        inviteBroadcastJob = scope.launch {
            while (isActive && !closed.get()) {
                try {
                    onLocalInviteReady(invite)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Erreur publication WifiInvite : ${e.message}")
                }
                delay(INVITE_BROADCAST_INTERVAL_MS)
            }
        }

        serverAcceptJob?.cancel()
        serverAcceptJob = scope.launch(ioDispatcher) {
            acceptLoop(server)
        }
    }

    private suspend fun awaitGroupOwnerConfirmation(
        manager: WifiP2pManager,
        channel: WifiP2pManager.Channel,
    ): WifiP2pInfo? {
        val deferred = CompletableDeferred<WifiP2pInfo>()
        pendingGoInfoDeferred = deferred
        return try {
            withTimeoutOrNull(GO_CONFIRM_TIMEOUT_MS) {
                while (isActive && !closed.get()) {
                    if (deferred.isCompleted) {
                        val completed = deferred.await()
                        if (completed.groupFormed && completed.isGroupOwner) {
                            return@withTimeoutOrNull completed
                        }
                    }
                    val info = requestConnectionInfoSuspending(manager, channel)
                    if (info != null && info.groupFormed && info.isGroupOwner) {
                        return@withTimeoutOrNull info
                    }
                    delay(GO_CONFIRM_POLL_INTERVAL_MS)
                }
                null
            }
        } finally {
            if (pendingGoInfoDeferred === deferred) {
                pendingGoInfoDeferred = null
            }
            deferred.cancel()
        }
    }

    private suspend fun acceptLoop(server: ServerSocket) {
        while (!server.isClosed && !closed.get()) {
            val socket = try {
                server.accept()
            } catch (_: IOException) {
                break
            }
            if (peerSockets.size >= MAX_CLIENTS) {
                Log.w(TAG, "Limite MAX_CLIENTS ($MAX_CLIENTS) atteinte, connexion entrante fermée")
                runCatching { socket.close() }
                continue
            }
            val peerId = "p2p-${clientCounter.incrementAndGet()}-${socket.inetAddress?.hostAddress ?: "unknown"}"
            Log.i(TAG, "GO accepted TCP client $peerId")
            scope.launch(ioDispatcher) {
                handleConnectedSocket(peerId, socket)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun stopGroupOwnerLocked(
        updateHealth: Boolean = true,
        targetState: String = "Idle",
        lastError: String? = null,
    ) {
        roleEpoch.incrementAndGet()
        clientGroupFormed = false
        inviteBroadcastJob?.cancel()
        serverAcceptJob?.cancel()
        inviteBroadcastJob = null
        serverAcceptJob = null
        pendingGoInfoDeferred?.cancel()
        pendingGoInfoDeferred = null

        closeAllPeerSockets()
        closeServerSocket()

        val manager = wifiP2pManager
        val channel = wifiP2pChannel
        if (manager != null && channel != null) {
            removeGroupBestEffort(manager, channel)
        }

        currentGoInvite = null
        goIdleSinceMs = null
        currentRole = WifiRole.IDLE
        if (updateHealth) {
            _health.update {
                it.copy(
                    role = "Idle",
                    state = targetState,
                    connectedPeers = 0,
                    lastError = lastError,
                )
            }
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun startClientConnectLocked(invite: WifiInvite) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val manager = wifiP2pManager ?: return
        val channel = wifiP2pChannel ?: return

        roleEpoch.incrementAndGet()
        clientGroupFormed = false
        Log.i(TAG, "Client connecting to ${invite.ssid} (go=${invite.goFingerprint})")

        val config = try {
            WifiP2pConfig.Builder()
                .setNetworkName(invite.ssid)
                .setPassphrase(invite.passphrase)
                .enablePersistentMode(false)
                .build()
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "Configuration Wi-Fi Direct client invalide : ${e.message}")
            _health.update {
                it.copy(
                    role = "Idle",
                    state = "Error",
                    lastError = "Invalid Wi-Fi Direct group configuration: ${e.message}",
                )
            }
            return
        }

        currentRole = WifiRole.CLIENT
        pendingClientInvite = invite
        _health.update {
            it.copy(
                available = true,
                role = "Client",
                state = "Connecting",
                lastError = null,
            )
        }

        // Nettoyer toute connexion/groupe résiduel avant d'initier connect().
        removeGroupBestEffort(manager, channel, cancelPendingConnect = true)

        val connectFailure = retryOnBusy {
            connectSuspending(manager, channel, config)
        }
        if (connectFailure != null) {
            currentRole = WifiRole.IDLE
            pendingClientInvite = null
            val errorMsg = if (connectFailure == -2) {
                "Permission denied during connect()"
            } else {
                "connect() failed (reason $connectFailure)"
            }
            _health.update {
                it.copy(
                    role = "Idle",
                    state = "Error",
                    connectedPeers = 0,
                    lastError = errorMsg,
                )
            }
            return
        }

        Log.i(TAG, "Connexion P2P initiée vers ${invite.ssid}")
        launchClientWatchdog(invite)
    }

    private fun launchClientWatchdog(invite: WifiInvite) {
        clientWatchdogJob?.cancel()
        clientWatchdogJob = scope.launch {
            val pollAtMs = longArrayOf(2_000L, 5_000L, 10_000L)
            var elapsedMs = 0L
            for (targetMs in pollAtMs) {
                delay(targetMs - elapsedMs)
                elapsedMs = targetMs
                if (closed.get() || currentRole != WifiRole.CLIENT) return@launch
                if (peerSockets.containsKey(invite.goFingerprint) || clientConnectJob?.isActive == true) {
                    return@launch
                }
                val manager = wifiP2pManager ?: return@launch
                val channel = wifiP2pChannel ?: return@launch
                val capturedEpoch = roleEpoch.get()
                val info = requestConnectionInfoSuspending(manager, channel)
                if (info != null && info.groupFormed && !info.isGroupOwner) {
                    handleConnectionInfo(info, capturedEpoch)
                    return@launch
                }
            }
            delay(CLIENT_WATCHDOG_TIMEOUT_MS - elapsedMs)
            roleMutex.withLock {
                if (closed.get()) return@withLock
                if (currentRole == WifiRole.CLIENT &&
                    pendingClientInvite == invite &&
                    !peerSockets.containsKey(invite.goFingerprint) &&
                    clientConnectJob?.isActive != true
                ) {
                    Log.w(TAG, "Watchdog client expiré (${CLIENT_WATCHDOG_TIMEOUT_MS} ms) pour ${invite.ssid}")
                    stopClientLocked(
                        targetState = "Error",
                        lastError = "Wi-Fi Direct connection timed out",
                    )
                }
            }
        }
    }

    private fun launchClientSocketJob(invite: WifiInvite, goHost: String) {
        clientConnectJob?.cancel()
        clientConnectJob = scope.launch(ioDispatcher) {
            val socket = Socket()
            try {
                var localP2pAddr = findLocalP2pAddress()
                var attempt = 0
                while (localP2pAddr == null && attempt < P2P_ADDR_RETRY_DELAYS_MS.size) {
                    delay(P2P_ADDR_RETRY_DELAYS_MS[attempt])
                    localP2pAddr = findLocalP2pAddress()
                    attempt++
                }

                val p2pNetwork = findP2pNetwork()
                if (p2pNetwork != null) {
                    runCatching { p2pNetwork.bindSocket(socket) }
                        .onFailure { Log.w(TAG, "bindSocket(Network P2P) échoué : ${it.message}") }
                }

                if (localP2pAddr != null) {
                    socket.bind(InetSocketAddress(localP2pAddr, 0))
                } else {
                    Log.w(TAG, "Interface p2p-* introuvable après retries, connexion sans bind IP local")
                }

                socket.connect(
                    InetSocketAddress(goHost, invite.port),
                    CLIENT_TCP_CONNECT_TIMEOUT_MS,
                )
                Log.i(TAG, "Client TCP connected to $goHost:${invite.port}")
                handleConnectedSocket(invite.goFingerprint, socket)
            } catch (e: CancellationException) {
                runCatching { socket.close() }
                throw e
            } catch (e: IOException) {
                Log.w(TAG, "Erreur socket client vers $goHost:${invite.port} : ${e.message}")
                runCatching { socket.close() }
                val errorMsg = "TCP connection failed: ${e.message}"
                roleMutex.withLock {
                    if (!closed.get() && currentRole == WifiRole.CLIENT && pendingClientInvite == invite) {
                        stopClientLocked(
                            targetState = "Error",
                            lastError = errorMsg,
                        )
                    } else {
                        _health.update {
                            it.copy(
                                state = "Error",
                                lastError = errorMsg,
                            )
                        }
                    }
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun stopClientLocked(
        updateHealth: Boolean = true,
        targetState: String = "Idle",
        lastError: String? = null,
    ) {
        roleEpoch.incrementAndGet()
        clientGroupFormed = false
        clientWatchdogJob?.cancel()
        clientWatchdogJob = null
        clientConnectJob?.cancel()
        clientConnectJob = null
        pendingClientInvite = null
        closeAllPeerSockets()

        val manager = wifiP2pManager
        val channel = wifiP2pChannel
        if (manager != null && channel != null) {
            removeGroupBestEffort(manager, channel, cancelPendingConnect = true)
        }

        currentRole = WifiRole.IDLE
        if (updateHealth) {
            _health.update {
                it.copy(
                    role = "Idle",
                    state = targetState,
                    connectedPeers = 0,
                    lastError = lastError,
                )
            }
        }
    }

    private suspend fun handleConnectedSocket(peerId: String, socket: Socket) {
        runCatching {
            socket.soTimeout = SOCKET_READ_TIMEOUT_MS
            socket.tcpNoDelay = true
        }

        val peerSocket = PeerSocket(id = peerId, socket = socket)
        peerSockets[peerId] = peerSocket
        goIdleSinceMs = null

        _health.update {
            it.copy(
                state = "Connected",
                connectedPeers = peerSockets.size,
                lastError = null,
            )
        }

        val heartbeatJob = scope.launch(ioDispatcher) {
            val ping = WifiFrameCodec.encodePing()
            while (isActive && !socket.isClosed && !closed.get()) {
                delay(HEARTBEAT_INTERVAL_MS)
                try {
                    peerSocket.writeMutex.withLock {
                        val out = socket.getOutputStream()
                        out.write(ping)
                        out.flush()
                    }
                } catch (_: IOException) {
                    runCatching { socket.close() }
                    break
                }
            }
        }

        try {
            // Envoi immédiat de la présence locale à l'ouverture du canal TCP.
            val presence = localPresenceProvider()
            if (presence != null) {
                val frame = WifiFrameCodec.encode(presence)
                peerSocket.writeMutex.withLock {
                    val out = socket.getOutputStream()
                    out.write(frame)
                    out.flush()
                }
            }

            val input = socket.getInputStream()
            var windowStartMs = System.currentTimeMillis()
            var framesInWindow = 0

            while (!socket.isClosed && !closed.get()) {
                val payload = WifiFrameCodec.decodeFrom { buffer, offset, length ->
                    readExact(input, buffer, offset, length)
                } ?: break

                val nowMs = System.currentTimeMillis()
                if (nowMs - windowStartMs >= 1_000L) {
                    windowStartMs = nowMs
                    framesInWindow = 1
                } else {
                    framesInWindow++
                    if (framesInWindow > MAX_FRAMES_PER_SECOND) {
                        Log.w(TAG, "Rate-limit dépassé pour $peerId (> $MAX_FRAMES_PER_SECOND frames/s), fermeture socket")
                        break
                    }
                }

                _inbound.emit(
                    InboundEnvelope(
                        sourceId = peerId,
                        envelope = payload,
                        transport = TransportKind.WIFI_DIRECT,
                    ),
                )
                _health.update { it.copy(envelopesReceived = it.envelopesReceived + 1L) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.d(TAG, "Fin de lecture socket $peerId : ${e.message}")
        } finally {
            heartbeatJob.cancel()
            removePeerSocket(peerId)
        }
    }

    private fun removePeerSocket(peerId: String) {
        val removed = peerSockets.remove(peerId)
        if (removed != null) {
            runCatching { removed.socket.close() }
        }
        val count = peerSockets.size
        if (currentRole == WifiRole.GROUP_OWNER && count == 0) {
            goIdleSinceMs = System.currentTimeMillis()
        }
        _health.update {
            it.copy(
                connectedPeers = count,
                state = when {
                    closed.get() -> "Inactive"
                    count > 0 -> "Connected"
                    currentRole == WifiRole.GROUP_OWNER -> "Active"
                    currentRole == WifiRole.CLIENT -> "Connecting"
                    else -> "Idle"
                },
            )
        }
    }

    private fun closeAllPeerSockets() {
        val snapshot = peerSockets.keys.toList()
        for (key in snapshot) {
            peerSockets.remove(key)?.let { peer ->
                runCatching { peer.socket.close() }
            }
        }
    }

    private fun closeServerSocket() {
        val server = serverSocket
        serverSocket = null
        if (server != null) {
            runCatching { server.close() }
        }
    }

    private fun readExact(input: InputStream, buffer: ByteArray, offset: Int, length: Int): Boolean {
        var totalRead = 0
        while (totalRead < length) {
            val read = input.read(buffer, offset + totalRead, length - totalRead)
            if (read < 0) return false
            totalRead += read
        }
        return true
    }

    /**
     * Recherche l'adresse IPv4 locale assignée à une interface Wi-Fi Direct active (`p2p*`)
     * dans le sous-réseau `192.168.49.0/24`.
     */
    private fun findLocalP2pAddress(): InetAddress? {
        val interfaces = try {
            NetworkInterface.getNetworkInterfaces()
        } catch (_: Exception) {
            return null
        } ?: return null

        for (iface in interfaces) {
            val name = iface.name ?: continue
            if (!name.startsWith("p2p") || !iface.isUp) continue
            val addresses = iface.inetAddresses ?: continue
            for (addr in addresses) {
                if (addr is Inet4Address) {
                    val bytes = addr.address
                    if (bytes.size == 4 &&
                        bytes[0] == 192.toByte() &&
                        bytes[1] == 168.toByte() &&
                        bytes[2] == 49.toByte()
                    ) {
                        return addr
                    }
                }
            }
        }
        return null
    }

    /**
     * Recherche l'objet [Network] associé à l'interface Wi-Fi Direct (`p2p*` ou `192.168.49.x`)
     * afin de router la socket client via `netd` même si le Wi-Fi/cellulaire principal est actif.
     */
    @Suppress("DEPRECATION")
    private fun findP2pNetwork(): Network? {
        val cm = connectivityManager ?: return null
        val networks = try {
            cm.allNetworks
        } catch (_: SecurityException) {
            return null
        }
        for (network in networks) {
            val lp = try {
                cm.getLinkProperties(network)
            } catch (_: SecurityException) {
                null
            } ?: continue
            val ifName = lp.interfaceName
            if (ifName != null && ifName.startsWith("p2p")) {
                return network
            }
            val hasP2pAddr = lp.linkAddresses.any { linkAddr ->
                val addr = linkAddr.address
                addr is Inet4Address && addr.hostAddress?.startsWith("192.168.49.") == true
            }
            if (hasP2pAddr) {
                return network
            }
        }
        return null
    }

    private fun purgeExpiredCooldowns(nowMs: Long) {
        val iterator = failedElectCooldowns.entries.iterator()
        while (iterator.hasNext()) {
            if (iterator.next().value <= nowMs) {
                iterator.remove()
            }
        }
    }

    private fun generateSsidSuffix(): String {
        val sb = StringBuilder(2)
        repeat(2) {
            sb.append(SSID_SUFFIX_ALPHABET[secureRandom.nextInt(SSID_SUFFIX_ALPHABET.length)])
        }
        return sb.toString()
    }

    private fun generatePassphrase(): String {
        val sb = StringBuilder(PASSPHRASE_LENGTH)
        repeat(PASSPHRASE_LENGTH) {
            val idx = secureRandom.nextInt(PASSPHRASE_ALPHABET.length)
            sb.append(PASSPHRASE_ALPHABET[idx])
        }
        return sb.toString()
    }

    private suspend fun retryOnBusy(block: suspend () -> Int?): Int? {
        var result = block()
        if (result == null || result != WifiP2pManager.BUSY) return result
        for (delayMs in BUSY_RETRY_DELAYS_MS) {
            delay(delayMs)
            if (closed.get()) return WifiP2pManager.BUSY
            result = block()
            if (result == null || result != WifiP2pManager.BUSY) return result
        }
        return result
    }

    @SuppressLint("MissingPermission")
    private suspend fun removeGroupBestEffort(
        manager: WifiP2pManager,
        channel: WifiP2pManager.Channel,
        cancelPendingConnect: Boolean = false,
    ) {
        if (cancelPendingConnect) {
            cancelConnectSuspending(manager, channel)
        }
        val group = requestGroupInfoSuspending(manager, channel)
        if (group != null) {
            removeGroupSuspending(manager, channel)
            delay(POST_REMOVE_GROUP_DELAY_MS)
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun requestGroupInfoSuspending(
        manager: WifiP2pManager,
        channel: WifiP2pManager.Channel,
    ): WifiP2pGroup? = withTimeoutOrNull(P2P_CALL_TIMEOUT_MS) {
        suspendCancellableCoroutine { cont ->
            try {
                manager.requestGroupInfo(channel) { group ->
                    if (cont.isActive) cont.resume(group)
                }
            } catch (_: SecurityException) {
                if (cont.isActive) cont.resume(null)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun requestConnectionInfoSuspending(
        manager: WifiP2pManager,
        channel: WifiP2pManager.Channel,
    ): WifiP2pInfo? = withTimeoutOrNull(P2P_CALL_TIMEOUT_MS) {
        suspendCancellableCoroutine { cont ->
            try {
                manager.requestConnectionInfo(channel) { info ->
                    if (cont.isActive) cont.resume(info)
                }
            } catch (_: SecurityException) {
                if (cont.isActive) cont.resume(null)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun removeGroupSuspending(
        manager: WifiP2pManager,
        channel: WifiP2pManager.Channel,
    ): Boolean = withTimeoutOrNull(P2P_CALL_TIMEOUT_MS) {
        suspendCancellableCoroutine { cont ->
            try {
                manager.removeGroup(
                    channel,
                    object : WifiP2pManager.ActionListener {
                        override fun onSuccess() {
                            if (cont.isActive) cont.resume(true)
                        }

                        override fun onFailure(reason: Int) {
                            if (cont.isActive) cont.resume(false)
                        }
                    },
                )
            } catch (_: SecurityException) {
                if (cont.isActive) cont.resume(false)
            }
        }
    } ?: false

    @SuppressLint("MissingPermission")
    private suspend fun cancelConnectSuspending(
        manager: WifiP2pManager,
        channel: WifiP2pManager.Channel,
    ): Boolean = withTimeoutOrNull(P2P_CALL_TIMEOUT_MS) {
        suspendCancellableCoroutine { cont ->
            try {
                manager.cancelConnect(
                    channel,
                    object : WifiP2pManager.ActionListener {
                        override fun onSuccess() {
                            if (cont.isActive) cont.resume(true)
                        }

                        override fun onFailure(reason: Int) {
                            if (cont.isActive) cont.resume(false)
                        }
                    },
                )
            } catch (_: SecurityException) {
                if (cont.isActive) cont.resume(false)
            }
        }
    } ?: false

    @SuppressLint("MissingPermission")
    private suspend fun createGroupSuspending(
        manager: WifiP2pManager,
        channel: WifiP2pManager.Channel,
        config: WifiP2pConfig,
    ): Int? {
        // Utiliser un sentinelle distinct de null pour éviter que ?: -1 ne transforme un succès en timeout.
        val outcome = withTimeoutOrNull(P2P_CALL_TIMEOUT_MS) {
            suspendCancellableCoroutine<Int> { cont ->
                try {
                    manager.createGroup(
                        channel,
                        config,
                        object : WifiP2pManager.ActionListener {
                            override fun onSuccess() {
                                if (cont.isActive) cont.resume(P2P_ACTION_SUCCESS)
                            }

                            override fun onFailure(reason: Int) {
                                Log.w(TAG, "createGroup échoué : code=$reason")
                                if (cont.isActive) cont.resume(reason)
                            }
                        },
                    )
                } catch (e: SecurityException) {
                    Log.w(TAG, "createGroup refusé : ${e.message}")
                    if (cont.isActive) cont.resume(-2)
                }
            }
        }
        return resolveP2pActionOutcome(outcome)
    }

    @SuppressLint("MissingPermission")
    private suspend fun connectSuspending(
        manager: WifiP2pManager,
        channel: WifiP2pManager.Channel,
        config: WifiP2pConfig,
    ): Int? {
        // Utiliser un sentinelle distinct de null pour éviter que ?: -1 ne transforme un succès en timeout.
        val outcome = withTimeoutOrNull(P2P_CALL_TIMEOUT_MS) {
            suspendCancellableCoroutine<Int> { cont ->
                try {
                    manager.connect(
                        channel,
                        config,
                        object : WifiP2pManager.ActionListener {
                            override fun onSuccess() {
                                if (cont.isActive) cont.resume(P2P_ACTION_SUCCESS)
                            }

                            override fun onFailure(reason: Int) {
                                Log.w(TAG, "connect() échoué : code=$reason")
                                if (cont.isActive) cont.resume(reason)
                            }
                        },
                    )
                } catch (e: SecurityException) {
                    Log.w(TAG, "connect() refusé : ${e.message}")
                    if (cont.isActive) cont.resume(-2)
                }
            }
        }
        return resolveP2pActionOutcome(outcome)
    }
}
