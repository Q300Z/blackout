package com.maalsi.blackout.app.mesh

import android.Manifest
import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.preferencesDataStore
import com.maalsi.blackout.app.BuildConfig
import com.maalsi.blackout.app.MainActivity
import com.maalsi.blackout.app.R
import com.maalsi.blackout.app.data.AppStores
import com.maalsi.blackout.app.data.PeerKeyStore
import com.maalsi.blackout.app.data.TracerStore
import com.maalsi.blackout.data.AlertHistoryRecord
import com.maalsi.blackout.data.SharedPosition
import com.maalsi.blackout.data.TracerMarker
import com.maalsi.blackout.data.AlertStore
import com.maalsi.blackout.data.MessageRecord
import com.maalsi.blackout.data.ReceivedAlert
import com.maalsi.blackout.p2p.AlertCrypto
import com.maalsi.blackout.p2p.AlertTemplates
import com.maalsi.blackout.p2p.AlertV2
import com.maalsi.blackout.p2p.AlertV2Codec
import com.maalsi.blackout.p2p.AndroidBleTransport
import com.maalsi.blackout.p2p.AndroidWifiDirectTransport
import com.maalsi.blackout.p2p.DemoSigningKeys
import com.maalsi.blackout.p2p.GossipConfig
import com.maalsi.blackout.p2p.GossipEngine
import com.maalsi.blackout.p2p.LocalDevice
import com.maalsi.blackout.p2p.MessageCrypto
import com.maalsi.blackout.p2p.MessageDecryptor
import com.maalsi.blackout.p2p.TransmissionState
import com.maalsi.blackout.p2p.x25519Fingerprint
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume
import kotlin.random.Random
import java.util.concurrent.ConcurrentHashMap

/**
 * Settings persistence for the mesh radio toggle (kept separate from
 * `mesh_identity`, which owns the device identity/admin flag).
 */
private val Context.meshSettingsStore: DataStore<Preferences> by preferencesDataStore(
    name = "mesh_settings",
)

private val KEY_MESH_ENABLED = booleanPreferencesKey("mesh_enabled")
private val KEY_TRACER_ENABLED = booleanPreferencesKey("tracer_enabled")

/** Reactive view of the persisted "Mesh radio" toggle (Settings switch). */
fun meshEnabledFlow(context: Context): Flow<Boolean> =
    context.meshSettingsStore.data.map { prefs -> prefs[KEY_MESH_ENABLED] ?: true }

/** Reactive view of the persisted "Tracer mode" toggle (Settings switch). */
fun tracerEnabledFlow(context: Context): Flow<Boolean> =
    context.meshSettingsStore.data.map { prefs -> prefs[KEY_TRACER_ENABLED] ?: false }

// ---- audit fix 3: battery-optimization exemption (demo reliability) ----

private val KEY_BATTERY_PROMPT_SHOWN = booleanPreferencesKey("battery_prompt_shown")

/** Whether the first-launch battery-optimization prompt was already shown. */
internal suspend fun isBatteryPromptShown(context: Context): Boolean =
    context.meshSettingsStore.data.map { it[KEY_BATTERY_PROMPT_SHOWN] ?: false }.first()

/** Mark the first-launch prompt as shown (asked once per install). */
internal suspend fun markBatteryPromptShown(context: Context) {
    context.meshSettingsStore.edit { it[KEY_BATTERY_PROMPT_SHOWN] = true }
}

/** Live exemption status: true = this app ignores battery optimizations. */
internal fun isIgnoringBatteryOptimizations(context: Context): Boolean {
    val powerManager = context.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
        ?: return false
    return powerManager.isIgnoringBatteryOptimizations(context.packageName)
}

/**
 * Module-wide scope for the Settings toggles ([MeshService.setMeshEnabled],
 * [MeshService.setTracerEnabled]) — they run even when no service instance
 * exists yet, and outlive individual engine restarts.
 */
private val meshToggleScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

/**
 * Foreground service hosting the P2P mesh (P4a): BLE scan + advertise +
 * epidemic relay, wired around [GossipEngine] v2 with the SQLDelight inbox
 * ([createAlertStore]), the pinned-key v2 verifier
 * ([DemoSigningKeys.PINNED_V2_VERIFIER]) and the device identity
 * ([MeshIdentity]: advertised name + admin flag).
 *
 * Lifecycle: started from the UI via [ensureRunning] (startForegroundService),
 * posts the persistent "Mesh active" notification on channel [CHANNEL_ID],
 * turns every verified inbound alert into a persistent local notification
 * (fixed ID [ALERT_NOTIFICATION_ID] — each new alert OVERWRITES the previous
 * one), and feeds [MeshUiState] with the transmission queue + registry
 * snapshots for the P4a screens.
 */
class MeshService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var transport: AndroidBleTransport? = null
    private var wifiTransport: AndroidWifiDirectTransport? = null
    private var engine: GossipEngine? = null
    private var storeRef: AlertStore? = null

    /**
     * Dedicated scope for everything the engine owns (its coroutines, the
     * queue/registry pumps and the identity collectors). Cancelling it
     * stops the radio cleanly WITHOUT killing the service — that is the
     * "Mesh radio" toggle off path ([stopMesh]); [onDestroy] cancels this
     * too.
     */
    private var engineScope: CoroutineScope? = null

    /** Tracer loop job (location → admin peers every 5 min), null when off. */
    private var tracerJob: Job? = null

    /** Serializes [bootIfPossible] so concurrent triggers never start two engines. */
    private val bootMutex = Mutex()
    private val bootGeneration = AtomicLong(0L)

    /**
     * Audit fix 2 — Bluetooth state supervision (registered in
     * [onStartCommand], unregistered in [onDestroy]): BT ON reboots the
     * engine honoring the "Mesh radio" toggle, BT OFF tears the radio down
     * with an explicit "Bluetooth off" notification, SCAN_MODE_CHANGED
     * re-evaluates [meshProblem]. Both actions are system broadcasts, so no
     * export flag is required on API 34+.
     */
    private val bluetoothReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                BluetoothAdapter.ACTION_STATE_CHANGED -> {
                    val state = intent.getIntExtra(
                        BluetoothAdapter.EXTRA_STATE,
                        BluetoothAdapter.ERROR,
                    )
                    when (state) {
                        BluetoothAdapter.STATE_ON -> scope.launch { onBluetoothOn() }
                        BluetoothAdapter.STATE_OFF -> onBluetoothOff()
                    }
                }
                BluetoothAdapter.ACTION_SCAN_MODE_CHANGED -> scope.launch { onScanModeChanged() }
            }
        }
    }

    @Volatile
    private var bluetoothReceiverRegistered = false

    /**
     * Supervision de l'état Wi-Fi système : reconfiguration des transports
     * lorsqu'un changement d'état Wi-Fi survient pendant que le moteur tourne.
     */
    private val wifiStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (isInitialStickyBroadcast) return
            if (intent?.action != WifiManager.WIFI_STATE_CHANGED_ACTION) return
            val state = intent.getIntExtra(
                WifiManager.EXTRA_WIFI_STATE,
                WifiManager.WIFI_STATE_UNKNOWN,
            )
            if (state != WifiManager.WIFI_STATE_ENABLED &&
                state != WifiManager.WIFI_STATE_DISABLED
            ) {
                return
            }
            if (state == lastWifiState) return
            lastWifiState = state
            scope.launch {
                if (engine != null && wifiDirectEnabledPref()) {
                    reconfigureTransports()
                }
            }
        }
    }

    @Volatile
    private var wifiStateReceiverRegistered = false

    @Volatile
    private var lastWifiState: Int = WifiManager.WIFI_STATE_UNKNOWN

    /** Cached identity for PRESENCE records (refreshed reactively). */
    @Volatile private var deviceName: String = "MAALSI-????"
    @Volatile private var deviceAdmin: Boolean = false
    @Volatile private var versionTriple: Triple<Int, Int, Int> = Triple(0, 0, 0)

    /** P4b: this device's X25519 key pair (loaded once at boot, see [MeshKeys]). */
    @Volatile private var myPrivateKey: ByteArray? = null
    @Volatile private var myPublicKey: ByteArray? = null

    // Security fix #1: Ed25519 signing identity (v2 signed PRESENCE records).
    @Volatile private var myEd25519Priv: ByteArray? = null
    @Volatile private var myEd25519Pub: ByteArray? = null

    /** Store-and-forward + ACK tracking for outbound private messages. */
    private val pendingAckByMsgId = ConcurrentHashMap<Long, Long>()
    private val deliveredRowIds = ConcurrentHashMap.newKeySet<Long>()
    private val flushingRowIds = ConcurrentHashMap.newKeySet<Long>()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Foreground contract: post the persistent notification immediately,
        // then (re)start the engine only if it is not running yet.
        startForegroundNotification()
        registerBluetoothReceiver()
        registerWifiStateReceiver()
        if (engine == null) {
            scope.launch { bootIfPossible() }
        }
        return START_STICKY
    }

    private fun registerBluetoothReceiver() {
        if (bluetoothReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            addAction(BluetoothAdapter.ACTION_SCAN_MODE_CHANGED)
        }
        // runCatching: a failed registration must not prevent the service
        // from running — the scan supervision loop (audit fix 1) covers the
        // recovery paths anyway.
        runCatching {
            ContextCompat.registerReceiver(
                this,
                bluetoothReceiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
        }
            .onSuccess { bluetoothReceiverRegistered = true }
            .onFailure { Log.w(TAG, "Bluetooth receiver registration failed: ${it.message}") }
    }

    private fun unregisterBluetoothReceiver() {
        if (!bluetoothReceiverRegistered) return
        bluetoothReceiverRegistered = false
        runCatching { unregisterReceiver(bluetoothReceiver) }
    }

    private fun registerWifiStateReceiver() {
        if (wifiStateReceiverRegistered) return
        val filter = IntentFilter(WifiManager.WIFI_STATE_CHANGED_ACTION)
        runCatching {
            ContextCompat.registerReceiver(
                this,
                wifiStateReceiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
        }
            .onSuccess { wifiStateReceiverRegistered = true }
            .onFailure { Log.w(TAG, "Wi-Fi state receiver registration failed: ${it.message}") }
    }

    private fun unregisterWifiStateReceiver() {
        if (!wifiStateReceiverRegistered) return
        wifiStateReceiverRegistered = false
        runCatching { unregisterReceiver(wifiStateReceiver) }
    }

    /**
     * Audit fix 2 — Bluetooth turned back on: reboot the engine through the
     * normal boot path (honors the "Mesh radio" toggle, re-checks
     * [meshProblem], restores the tracer when its toggle is on).
     */
    private suspend fun onBluetoothOn() {
        if (engine != null) return // already up — nothing to do
        Log.i(TAG, "Bluetooth turned on — restarting mesh engine")
        bootIfPossible()
    }

    /**
     * Audit fix 2 — Bluetooth turned off: tear the radio down with an
     * explicit reason ("Mesh inactive / Bluetooth is off"). Deliberately
     * does NOT stack a second meshProblem notification: [stopMesh] updates
     * the single persistent MESH_NOTIFICATION_ID in place.
     */
    private fun onBluetoothOff() {
        Log.i(TAG, "Bluetooth turned off — stopping mesh")
        scope.launch { stopMesh(reason = "Bluetooth is off") }
    }

    /**
     * Audit fix 2 — scanner mode changed (e.g. scan throttling kicked in):
     * re-evaluate [meshProblem]. A new problem is reflected in the UI status
     * without tearing down a running engine (the scan supervision loop
     * re-arms and recovers on its own); a cleared problem while no engine
     * runs reboots it through the normal boot path.
     */
    private suspend fun onScanModeChanged() {
        val problem = meshProblem()
        if (problem != null) {
            if (engine != null) {
                MeshUiState.publishStatus(
                    MeshUiState.Status(active = true, detail = problem),
                )
            }
            return
        }
        if (engine == null && meshEnabledPref()) bootIfPossible()
    }

    private suspend fun bootIfPossible() {
        bootMutex.withLock {
            if (engine != null) return
            val gen = bootGeneration.get()
            // Settings "Mesh radio" toggle: when off, the service stays up
            // (foreground notification) but the engine never starts.
            if (!meshEnabledPref()) {
                Log.w(TAG, "mesh not started: radio turned off in Settings")
                updateMeshNotification("Mesh inactive", "Mesh radio is turned off")
                MeshUiState.publishMeshRunning(false)
                MeshUiState.publishStatus(
                    MeshUiState.Status(active = false, detail = "Mesh radio is turned off"),
                )
                return
            }
            val problem = meshProblem()
            if (problem != null) {
                Log.w(TAG, "mesh not started: $problem")
                updateMeshNotification("Mesh inactive", problem)
                MeshUiState.publishMeshRunning(false)
                MeshUiState.publishStatus(MeshUiState.Status(active = false, detail = problem))
                return
            }
            ensureEngineScope()
            bootstrapIdentity()
            if (bootGeneration.get() != gen) {
                Log.i(TAG, "mesh boot aborted: stopped while initializing")
                return
            }
            val wifiDirectEnabled = wifiDirectEnabledPref()
            startEngine(wifiDirectEnabled)
            val detail = "Listening for signed alerts + encrypted messages over Bluetooth"
            updateMeshNotification("Mesh active", detail)
            MeshUiState.publishMeshRunning(true)
            MeshUiState.publishStatus(MeshUiState.Status(active = true, detail = detail))
            // Tracer mode survives process restarts: if its toggle is on, resume
            // the sharing loop alongside the engine.
            if (tracerEnabledPref()) startTracer()
        }
    }

    /**
     * Stop the radio cleanly (Settings "Mesh radio" toggle off, Bluetooth
     * turned off, and also called from [onDestroy]): cancels the engine
     * scope (kills the scan supervision, queue worker, PRESENCE loop and
     * the identity collectors), closes the BLE transport and stops the
     * tracer loop. Idempotent.
     *
     * @param reason text shown in the persistent notification and UI status
     *   when the stop was user- or system-driven (audit fix 2: "Bluetooth
     *   is off" instead of the default toggle wording).
     */
    private suspend fun stopMesh(reason: String = "Mesh radio is turned off") {
        bootMutex.withLock {
            stopMeshLocked(reason)
        }
    }

    /** Arrêt effectif du moteur et des transports (appelé sous verrou [bootMutex]). */
    private fun stopMeshLocked(reason: String = "Mesh radio is turned off") {
        bootGeneration.incrementAndGet()
        stopTracer()
        engineScope?.cancel()
        engineScope = null
        engine?.stop()
        wifiTransport?.close()
        wifiTransport = null
        transport?.close()
        transport = null
        engine = null
        flushingRowIds.clear()
        MeshUiState.publishMeshRunning(false)
        MeshUiState.publishTracerRunning(false)
        MeshUiState.publishQueue(emptyList())
        MeshUiState.publishRegistry(emptyList(), 0L)
        MeshUiState.publishHealth(MeshUiState.SmallMeshHealth())
        if (instance != null) {
            updateMeshNotification("Mesh inactive", reason)
            MeshUiState.publishStatus(MeshUiState.Status(active = false, detail = reason))
        }
    }

    /** Reuse the live engine scope, or create a fresh one. */
    private fun ensureEngineScope(): CoroutineScope {
        val existing = engineScope
        if (existing != null && existing.coroutineContext[Job]?.isActive == true) {
            return existing
        }
        // Audit fix 1: an uncaught exception in any engine coroutine must be
        // logged and surfaced in the status instead of silently killing the
        // SupervisorJob child (was: invisible failure).
        val handler = CoroutineExceptionHandler { _, error ->
            Log.e(TAG, "mesh engine error: ${error.message}", error)
            MeshUiState.publishStatus(
                MeshUiState.Status(
                    active = true,
                    detail = "mesh error: ${error.message ?: error::class.simpleName}",
                ),
            )
        }
        val fresh = CoroutineScope(SupervisorJob() + Dispatchers.Default + handler)
        engineScope = fresh
        return fresh
    }

    private suspend fun meshEnabledPref(): Boolean =
        meshEnabledFlow(this).first()

    private suspend fun tracerEnabledPref(): Boolean =
        tracerEnabledFlow(this).first()

    private suspend fun wifiDirectEnabledPref(): Boolean =
        wifiDirectEnabledFlow(this).first()

    /**
     * Redémarre proprement le moteur s'il est actif afin d'appliquer à chaud
     * un changement de configuration des transports (ex. toggle Wi-Fi Direct).
     */
    private suspend fun reconfigureTransports() {
        val wasActive = bootMutex.withLock {
            if (engine == null) return@withLock false
            stopMeshLocked(reason = "Reconfiguring transports…")
            true
        }
        if (wasActive) {
            bootIfPossible()
        }
    }

    override fun onDestroy() {
        bootGeneration.incrementAndGet()
        unregisterBluetoothReceiver()
        unregisterWifiStateReceiver()
        scope.cancel()
        engineScope?.cancel()
        engineScope = null
        engine?.stop()
        wifiTransport?.close()
        wifiTransport = null
        transport?.close()
        transport = null
        engine = null
        flushingRowIds.clear()
        storeRef = null
        instance = null
        MeshUiState.publishMeshRunning(false)
        MeshUiState.publishTracerRunning(false)
        MeshUiState.publishStatus(MeshUiState.Status(active = false, detail = "Mesh service stopped"))
        MeshUiState.publishQueue(emptyList())
        MeshUiState.publishRegistry(emptyList(), 0L)
        MeshUiState.publishHealth(MeshUiState.SmallMeshHealth())
        super.onDestroy()
    }

    // ---- identity wiring ----

    /** Load the persisted identity, then keep the PRESENCE fields live. */
    private suspend fun bootstrapIdentity() {
        deviceName = MeshIdentity.ensureName(this)
        deviceAdmin = MeshIdentity.isAdmin(this)
        versionTriple = parseVersion(BuildConfig.VERSION_NAME)
        val (priv, pub) = MeshKeys.ensureKeyPair(this)
        myPrivateKey = priv
        myPublicKey = pub
        // Security fix #1: Ed25519 identity for v2 signed PRESENCE records.
        val (edPriv, edPub) = MeshKeys.ensureEd25519KeyPair(this)
        myEd25519Priv = edPriv
        myEd25519Pub = edPub
        val engineScope = ensureEngineScope()
        engineScope.launch {
            MeshIdentity.nameFlow(this@MeshService).collect { name ->
                if (!name.isNullOrBlank()) deviceName = name
            }
        }
        engineScope.launch {
            MeshIdentity.adminFlow(this@MeshService).collect { deviceAdmin = it }
        }
    }

    // ---- engine wiring ----

    private fun startEngine(wifiDirectEnabled: Boolean) {
        val engineScope = ensureEngineScope()
        val bleTransport = AndroidBleTransport(this)
        transport = bleTransport
        // Transport Wi-Fi Direct hybride (API 29+ uniquement, piloté par le toggle DataStore).
        val activeWifiTransport = if (wifiDirectEnabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            AndroidWifiDirectTransport(
                context = this,
                scope = engineScope,
                localPresenceProvider = { engine?.buildSignedPresenceEnvelope() },
                onLocalInviteReady = { invite -> engine?.sendWifiInvite(invite) },
            )
        } else {
            null
        }
        wifiTransport = activeWifiTransport
        val alertStore = AppStores.alertStore(this)
        storeRef = alertStore
        val gossipEngine = GossipEngine(
            transport = bleTransport,
            store = alertStore,
            verifier = DemoSigningKeys.PINNED_V2_VERIFIER,
            nowSeconds = { System.currentTimeMillis() / 1_000L },
            nowMs = { System.currentTimeMillis() },
            onAlert = { alert -> notifyAlert(alert) },
            config = GossipConfig(
                presenceIntervalMs = 10_000L,
                initialPresenceDelayMs = 200L,
                startupPresenceDelaysMs = listOf(2_500L, 6_000L),
                replyToUnknownSource = true,
            ),
            onMessageAck = { msgId -> handleMessageAck(msgId) },
            localDevice = {
                LocalDevice(
                    name = deviceName,
                    role = MeshIdentity.roleOf(deviceAdmin),
                    versionMajor = versionTriple.first,
                    versionMinor = versionTriple.second,
                    versionPatch = versionTriple.third,
                    x25519Pub = myPublicKey,
                    // Security fix #1: advertise + sign with the Ed25519 identity.
                    pubKeyEd25519 = myEd25519Pub,
                    ed25519Priv = myEd25519Priv,
                )
            },
            // Security fix #1: Ed25519 sign/verify seams for v2 PRESENCE
            // records (BC lives in androidMain; engine stays commonMain).
            ed25519Sign = { seed, payload ->
                runCatching { AlertCrypto.signRaw(seed, payload) }.getOrNull()
            },
            ed25519Verify = { publicKey, payload, signature ->
                runCatching { AlertCrypto.verifyRaw(publicKey, payload, signature) }.getOrDefault(false)
            },
            // P4b: X25519 ECDH → HKDF → AES-GCM decryption seam; the engine
            // discards silently whatever this returns null for.
            messageDecryptor = MessageDecryptor { _, senderPub, body ->
                val priv = myPrivateKey
                if (priv == null) null else MessageCrypto.decrypt(priv, senderPub, body)
            },
            messageStore = AppStores.messageStore(this),
            onMessage = { fingerprint, text, _ ->
                // Tracer reception: "[LOC]lat,lon,ts" reports are upserted
                // into the TracerStore (future admin "Shared positions"
                // view) and deliberately NOT raised as chat notifications —
                // they are telemetry, not conversation. Everything else
                // keeps the normal message path.
                val loc = TracerMarker.parse(text)
                if (loc != null) {
                    // Audit cause #6: resolve the sender by its stable X25519
                    // fingerprint (the registry is fingerprint-keyed; a scan
                    // deviceId would never match the fingerprint).
                    val name = engine?.registry?.nameForFingerprint(fingerprint)
                    scope.launch {
                        TracerStore.upsert(
                            this@MeshService,
                            SharedPosition(
                                fingerprint = fingerprint,
                                lat = loc.lat,
                                lon = loc.lon,
                                tsEpochSec = loc.tsEpochSec,
                                name = name,
                                // Security fix #4: legacy comma markers are
                                // flagged "typed" for the admin view.
                                typed = !loc.versioned,
                            ),
                        )
                    }
                    if (!loc.isTracer) {
                        notifyMessage(fingerprint, text)
                    }
                } else {
                    notifyMessage(fingerprint, text)
                }
            },
            queuePersistence = FileQueuePersistence.create(filesDir),
            wifiTransport = activeWifiTransport,
        )
        engine = gossipEngine
        gossipEngine.start(engineScope)
        // Transmission queue → UI (Transmissions screen).
        engineScope.launch {
            gossipEngine.queue.items.collect { MeshUiState.publishQueue(it) }
        }
        // Audit fix 1/4: engine health → UI ("Mesh diagnostics" screen).
        // Pure Flow re-collection — no polling on the UI side.
        engineScope.launch {
            gossipEngine.health.collect { h ->
                MeshUiState.publishHealth(
                    MeshUiState.SmallMeshHealth(
                        scanRunning = h.scanRunning,
                        lastScanError = h.lastScanError,
                        lastErrorAtMs = h.lastErrorAtMs,
                        advertisingActive = h.advertisingActive,
                        txPowerLevel = h.txPowerLevel,
                        chunksReceived = h.chunksReceived,
                        relayCount = h.relayCount,
                        lastTransmissionError = h.lastTransmissionError,
                        wifi = MeshUiState.SmallWifiHealth(
                            enabled = h.wifi.enabled,
                            available = h.wifi.available,
                            role = h.wifi.role,
                            state = h.wifi.state,
                            connectedPeers = h.wifi.connectedPeers,
                            envelopesReceived = h.wifi.envelopesReceived,
                            envelopesSent = h.wifi.envelopesSent,
                            lastError = h.wifi.lastError,
                        ),
                    ),
                )
            }
        }
        // Registre DHT-lite réactif → UI (écran Network) : collecte directe de
        // peersFlow avec cache local des clés vérifiées pour ne lancer le
        // contrôle TOFU (PeerKeyStore.checkPeer) que lorsqu'un pair apparaît ou
        // change de clé X25519 / Ed25519.
        val loggedSubstitutions = mutableSetOf<String>()
        val checkedPeerKeys = mutableMapOf<String, Pair<ByteArray?, ByteArray?>>()
        var lastOnlineFingerprints = emptySet<String>()
        var lastFlushAtMs = 0L
        engineScope.launch {
            gossipEngine.registry.peersFlow.collect { rawPeers ->
                val myFp = myPublicKey?.let { x25519Fingerprint(it) }
                val peers = rawPeers.filterNot { peer ->
                    myFp != null && peer.x25519Pub?.let { x25519Fingerprint(it) } == myFp
                }
                // Éviction des pairs disparus pour éviter une fuite mémoire en session longue.
                val activeDeviceIds = peers.mapTo(HashSet(peers.size)) { it.deviceId }
                checkedPeerKeys.keys.retainAll(activeDeviceIds)
                loggedSubstitutions.retainAll { key ->
                    key.substringBeforeLast('/') in activeDeviceIds
                }
                for (peer in peers) {
                    val prev = checkedPeerKeys[peer.deviceId]
                    val keysUnchanged = prev != null &&
                        prev.first.contentEquals(peer.x25519Pub) &&
                        prev.second.contentEquals(peer.ed25519Pub)
                    if (!keysUnchanged) {
                        checkedPeerKeys[peer.deviceId] =
                            peer.x25519Pub?.copyOf() to peer.ed25519Pub?.copyOf()
                        val alert = withContext(Dispatchers.IO) {
                            PeerKeyStore.checkPeer(
                                this@MeshService,
                                peer.deviceId,
                                peer.x25519Pub,
                                peer.ed25519Pub,
                            )
                        }
                        if (alert != null && loggedSubstitutions.add("${alert.deviceId}/${alert.keyType}")) {
                            Log.w(
                                TAG,
                                "SECURITY: device ${alert.deviceId} switched ${alert.keyType} key " +
                                    "(pinned value no longer matches) — possible identity " +
                                    "substitution (TOFU pin kept, UI badge shown)",
                            )
                        }
                    }
                }
                MeshUiState.publishRegistry(peers, System.currentTimeMillis())

                // Throttle du flush outbox : uniquement si un nouveau pair apparaît ou toutes les 2 s max.
                val onlineFingerprints = peers.mapNotNullTo(HashSet()) { peer ->
                    peer.x25519Pub?.let { x25519Fingerprint(it) }
                }
                val hasNewPeer = onlineFingerprints.any { it !in lastOnlineFingerprints }
                val now = System.currentTimeMillis()
                if (onlineFingerprints.isNotEmpty() && (hasNewPeer || now - lastFlushAtMs >= 2_000L)) {
                    lastFlushAtMs = now
                    withContext(Dispatchers.IO) {
                        flushOutboxForOnlinePeers(peers)
                    }
                }
                lastOnlineFingerprints = onlineFingerprints
            }
        }
    }

    private suspend fun handleMessageAck(msgId: Long) {
        val rowId = pendingAckByMsgId.remove(msgId) ?: return
        deliveredRowIds.add(rowId)
        AppStores.messageStore(this).setStatus(rowId, MessageRecord.STATUS_DELIVERED)
        MeshUiState.bumpMessages()
    }

    private suspend fun flushOutboxForOnlinePeers(peers: List<com.maalsi.blackout.p2p.PeerRegistry.Entry>) {
        val eng = engine ?: return
        val priv = myPrivateKey ?: return
        val msgStore = AppStores.messageStore(this)
        for (peer in peers) {
            val pub = peer.x25519Pub ?: continue
            val fp = x25519Fingerprint(pub)
            val waiting = msgStore.outboxForPeer(fp, MessageRecord.STATUS_WAITING_PEER)
            for (row in waiting) {
                if (!flushingRowIds.add(row.id)) continue
                msgStore.setStatus(row.id, MessageRecord.STATUS_PENDING)
                MeshUiState.bumpMessages()
                dispatchOutboundMessage(
                    engine = eng,
                    priv = priv,
                    peerPub = pub,
                    messageId = row.id,
                    peerName = peer.name ?: row.peerName,
                    text = row.text,
                )
            }
        }
    }

    private suspend fun dispatchOutboundMessage(
        engine: GossipEngine,
        priv: ByteArray,
        peerPub: ByteArray,
        messageId: Long,
        peerName: String,
        text: String,
    ) {
        val msgId = Random.nextLong(1, Long.MAX_VALUE)
        pendingAckByMsgId[msgId] = messageId
        val body = MessageCrypto.encrypt(priv, peerPub, msgId, text)
        val transmissionId = engine.sendMessage(body, "→ $peerName")
        ensureEngineScope().launch {
            try {
                val queue = this@MeshService.engine?.queue ?: return@launch
                var waitingLinkNotified = false
                val finalStatus = queue.items
                    .mapNotNull { items ->
                        when (items.firstOrNull { it.id == transmissionId }?.state) {
                            TransmissionState.DONE -> MessageRecord.STATUS_SENT
                            TransmissionState.FAILED -> MessageRecord.STATUS_FAILED
                            TransmissionState.WAITING -> {
                                // P4d: every link is down — the transmission is
                                // parked and auto-retried; show the honest
                                // "waiting for connection" mark in the thread
                                // instead of a misleading "sending…".
                                if (!waitingLinkNotified) {
                                    waitingLinkNotified = true
                                    AppStores.messageStore(this@MeshService)
                                        .setStatus(messageId, MessageRecord.STATUS_WAITING_LINK)
                                    MeshUiState.bumpMessages()
                                }
                                null // non-terminal: keep waiting for DONE/FAILED
                            }
                            else -> null
                        }
                    }
                    .first()
                if (finalStatus == MessageRecord.STATUS_SENT && deliveredRowIds.contains(messageId)) {
                    return@launch
                }
                AppStores.messageStore(this@MeshService).setStatus(messageId, finalStatus)
                MeshUiState.bumpMessages()
            } finally {
                flushingRowIds.remove(messageId)
            }
        }
    }

    // ---- tracer (share my location with admin peers) ----

    /**
     * Start the tracer loop: every [TRACER_INTERVAL_MS] this device's
     * position is packaged as a "[LOC]lat,lon,ts" marker and sent, encrypted
     * (TYPE_MESSAGE + MessageCrypto), to every admin peer currently in the
     * DHT-lite registry. Peers without a known X25519 key are skipped.
     * Requires a running engine; stopped by [stopTracer] (toggle off, mesh
     * off, service destruction).
     */
    private fun startTracer() {
        if (tracerJob?.isActive == true) return
        MeshUiState.publishTracerRunning(true)
        tracerJob = scope.launch {
            while (isActive && engine != null) {
                val position = currentLocation()
                if (position != null) {
                    broadcastLocation(position.first, position.second)
                }
                delay(TRACER_INTERVAL_MS)
            }
            MeshUiState.publishTracerRunning(false)
        }
    }

    private fun stopTracer() {
        tracerJob?.cancel()
        tracerJob = null
        MeshUiState.publishTracerRunning(false)
    }

    /**
     * Encrypt [TracerMarker.build(lat, lon, now)] for every admin peer in
     * the registry and queue it for broadcast. Skips: non-admin peers,
     * peers without a PRESENCE X25519 key (cannot encrypt for them), and
     * this device itself.
     */
    private suspend fun broadcastLocation(lat: Double, lon: Double) {
        val eng = engine ?: return
        val priv = myPrivateKey ?: return
        val text = TracerMarker.buildTracer(lat, lon, System.currentTimeMillis() / 1_000L)
        val mine = myPublicKey?.let { x25519Fingerprint(it) }
        for (peer in eng.registry.peers()) {
            if (!peer.isAdmin) continue
            val pub = peer.x25519Pub ?: continue // no key yet → skip
            val fp = x25519Fingerprint(pub)
            if (fp == mine) continue
            runCatching {
                val body = MessageCrypto.encrypt(
                    priv,
                    pub,
                    Random.nextLong(1, Long.MAX_VALUE),
                    text,
                )
                eng.sendMessage(body, "→ tracer ${peer.name ?: fp.take(8)}")
            }
        }
    }

    /**
     * Best-effort current position: a fresh last-known fix (GPS preferred,
     * then network/passive) when available, otherwise a bounded wait
     * ([FIRST_FIX_TIMEOUT_MS]) for the first [LocationListener] update.
     * Null when nothing could be obtained (permission revoked mid-session,
     * location services off…).
     */
    private suspend fun currentLocation(): Pair<Double, Double>? {
        val manager = getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            ?: return null
        for (provider in LAST_KNOWN_PROVIDERS) {
            val last = runCatching { manager.getLastKnownLocation(provider) }.getOrNull()
            if (last != null &&
                System.currentTimeMillis() - last.time <= MAX_LAST_KNOWN_AGE_MS
            ) {
                return last.latitude to last.longitude
            }
        }
        val provider = LAST_KNOWN_PROVIDERS.firstOrNull { manager.isProviderEnabled(it) }
            ?: return null
        val fix = withTimeoutOrNull(FIRST_FIX_TIMEOUT_MS) {
            suspendCancellableCoroutine { cont ->
                // Two-step declaration: the listener removes itself on its
                // first fix, which a local `val` cannot do from inside its
                // own initializer.
                var listenerRef: LocationListener? = null
                val listener = LocationListener { loc ->
                    if (loc != null && cont.isActive) {
                        listenerRef?.let { runCatching { manager.removeUpdates(it) } }
                        cont.resume(loc)
                    }
                }
                listenerRef = listener
                cont.invokeOnCancellation {
                    listenerRef?.let { runCatching { manager.removeUpdates(it) } }
                }
                val started = runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        manager.requestLocationUpdates(
                            provider, 0L, 0f, listener, Looper.getMainLooper(),
                        )
                    } else {
                        @Suppress("DEPRECATION")
                        manager.requestLocationUpdates(provider, 0L, 0f, listener)
                    }
                }
                if (started.isFailure) cont.resume(null)
            }
        }
        return fix?.let { it.latitude to it.longitude }
    }

    /**
     * Pre-flight checks mirroring what Kable/the platform enforce at scan
     * time, so the notification can explain WHY the mesh is inactive instead
     * of failing silently.
     */
    private fun meshProblem(): String? {
        val manager = getSystemService(Context.BLUETOOTH_SERVICE) as? android.bluetooth.BluetoothManager
        val adapter = manager?.adapter
        if (adapter == null || !adapter.isEnabled) return "Bluetooth is off"
        if (adapter.bluetoothLeAdvertiser == null) return "This device does not support BLE advertising"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val missing = BLUETOOTH_RUNTIME_PERMISSIONS.any {
                checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED
            }
            if (missing) return "Bluetooth permissions missing"
        } else {
            // API <= 30: BLE scanning requires the fine location permission.
            if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                return "Location permission missing (required for BLE scan on this Android version)"
            }
            if (!locationServicesEnabled()) {
                return "Location services are off (required for BLE scan on this Android version)"
            }
        }
        return null
    }

    private fun locationServicesEnabled(): Boolean {
        val locationManager = getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            ?: return true
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            locationManager.isLocationEnabled
        } else {
            locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER) ||
                locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
        }
    }

    // ---- notifications ----

    /**
     * Local notification for a verified inbound alert (engine callback).
     * FIXED ID [ALERT_NOTIFICATION_ID] + ongoing: every new alert (including
     * a revision of the active one) OVERWRITES the previous persistent
     * notification instead of stacking — the 16/12 arbitration requirement.
     *
     * Deliberate choice (security fix #5): ALERT notifications stay FULLY
     * VISIBLE on the lock screen (title + body, default visibility). This is
     * an emergency app — hiding alert content behind the lock screen could
     * delay someone from seeing a life-safety warning. Only private MESSAGE
     * notifications are redacted ([notifyMessage]).
     */
    private fun notifyAlert(alert: ReceivedAlert) {
        MeshUiState.publishAlert(alert)
        val v2 = runCatching { AlertV2Codec.decode(alert.payload) }.getOrNull()
        val title = v2?.text?.lineSequence()?.first()?.take(64)
            ?: AlertTemplates.titleFor(alert.textRef)
        val body = v2?.text ?: AlertTemplates.textFor(alert.textRef)
        val isNormalization = alert.category == AlertV2.CATEGORY_NORMALIZATION
        val notification = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_mesh_notify)
            .setContentTitle(title)
            .setContentText(body)
            .setOngoing(!isNormalization)
            .setAutoCancel(isNormalization)
            .setContentIntent(mainActivityIntent())
            .build()
        getSystemService(NotificationManager::class.java).notify(ALERT_NOTIFICATION_ID, notification)
    }

    /**
     * P4b: local notification for a decrypted inbound private message —
     * distinct fixed ID from the alert one (never overwrites the persistent
     * alert), auto-cancel, taps through to the app.
     *
     * Security fix #5: private messages are REDACTED on the lock screen —
     * VISIBILITY_PRIVATE hides the content, and the title is generic (no
     * sender name, no snippet). The message body is still readable inside
     * the app (MeshUiState / ThreadScreen), just never on the lock screen.
     */
    private suspend fun notifyMessage(fingerprint: String, text: String) {
        MeshUiState.bumpMessages()
        val notification = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_mesh_notify)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setContentTitle("Blackout! — new message")
            .setAutoCancel(true)
            .setContentIntent(mainActivityIntent())
            .build()
        getSystemService(NotificationManager::class.java).notify(MESSAGE_NOTIFICATION_ID, notification)
    }

    private fun startForegroundNotification() {
        createChannel()
        val notification = if (engine != null) {
            val current = MeshUiState.status.value
            val title = if (current.active) "Mesh active" else "Mesh inactive"
            meshNotification(title, current.detail)
        } else {
            meshNotification("Mesh active", "Starting the Bluetooth mesh…")
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    MESH_NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
                )
            } else {
                startForeground(MESH_NOTIFICATION_ID, notification)
            }
        } catch (e: SecurityException) {
            Log.w(TAG, "startForeground refusé (SecurityException) : ${e.message}")
            stopSelf()
        }
    }

    private fun updateMeshNotification(title: String, text: String) {
        getSystemService(NotificationManager::class.java)
            .notify(MESH_NOTIFICATION_ID, meshNotification(title, text))
    }

    private fun meshNotification(title: String, text: String): Notification =
        Notification.Builder(this, CHANNEL_SERVICE_ID)
            .setSmallIcon(R.drawable.ic_mesh_notify)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(mainActivityIntent())
            .build()

    private fun createChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "Blackout! alerts",
                    NotificationManager.IMPORTANCE_HIGH,
                ).apply {
                    description = "Signed MAALSI alerts received over the Bluetooth mesh"
                },
            )
        }
        if (manager.getNotificationChannel(CHANNEL_SERVICE_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_SERVICE_ID,
                    "Blackout! mesh service",
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    description = "Persistent status of the local Bluetooth/Wi-Fi Direct mesh service"
                    setSound(null, null)
                },
            )
        }
    }

    private fun mainActivityIntent(): PendingIntent = PendingIntent.getActivity(
        this,
        0,
        Intent(this, MainActivity::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    /** "0.4.0-p4a" → (0, 4, 0) for PRESENCE version bytes. */
    private fun parseVersion(versionName: String): Triple<Int, Int, Int> {
        val parts = versionName.split('.', '-', ' ').mapNotNull { it.trim().toIntOrNull() }
        return Triple(parts.getOrElse(0) { 0 }, parts.getOrElse(1) { 0 }, parts.getOrElse(2) { 0 })
    }

    companion object {
        private const val TAG = "MeshService"
        private val KEY_WIFI_DIRECT_ENABLED = booleanPreferencesKey("wifi_direct_enabled")

        /** Flux réactif de la préférence d'activation du transport Wi-Fi Direct. */
        fun wifiDirectEnabledFlow(context: Context): Flow<Boolean> =
            context.meshSettingsStore.data.map { prefs -> prefs[KEY_WIFI_DIRECT_ENABLED] ?: true }

        /** Met à jour le toggle Wi-Fi Direct et reconfigure les transports à chaud si actif. */
        fun setWifiDirectEnabled(context: Context, enabled: Boolean) {
            meshToggleScope.launch {
                context.meshSettingsStore.edit { it[KEY_WIFI_DIRECT_ENABLED] = enabled }
                instance?.reconfigureTransports()
            }
        }

        /** Notification channel for mesh alerts (incoming alerts + private messages). */
        const val CHANNEL_ID = "blackout_alerts"

        /** Canal dédié à la notification persistante du service foreground (silencieux). */
        const val CHANNEL_SERVICE_ID = "blackout_mesh_service"

        private const val MESH_NOTIFICATION_ID = 1

        /**
         * Fixed ID of the persistent alert notification ("LA"): every inbound
         * alert — and every revision — replaces the previous one in place.
         */
        const val ALERT_NOTIFICATION_ID = 0x4C41

        /** P4b: inbound private-message notifications ("MS") — never stack
         *  over the persistent alert (distinct ID, auto-cancel). */
        const val MESSAGE_NOTIFICATION_ID = 0x4D53

        private val BLUETOOTH_RUNTIME_PERMISSIONS = arrayOf(
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.BLUETOOTH_ADVERTISE,
        )

        /** Tracer loop period: one location report per admin peer per 5 min. */
        private const val TRACER_INTERVAL_MS = 5 * 60_000L

        /**
         * Location providers the tracer may read, best fix first. FusedLocation
         * is not a dependency, so plain [LocationManager] providers are used
         * (GPS, then network, then passive — no extra permission needed for
         * the last two beyond ACCESS_FINE_LOCATION/COARSE).
         */
        private val LAST_KNOWN_PROVIDERS = listOf(
            LocationManager.GPS_PROVIDER,
            LocationManager.NETWORK_PROVIDER,
            LocationManager.PASSIVE_PROVIDER,
        )

        /** A last-known fix older than this is stale — request a fresh one. */
        private const val MAX_LAST_KNOWN_AGE_MS = 10 * 60_000L

        /** Upper bound on waiting for the first GPS/network fix per report. */
        private const val FIRST_FIX_TIMEOUT_MS = 20_000L

        @Volatile
        private var instance: MeshService? = null

        /** Start the mesh service if needed (call from the UI — foreground-safe). */
        fun ensureRunning(context: Context) {
            try {
                context.startForegroundService(Intent(context, MeshService::class.java))
            } catch (e: Exception) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    e is ForegroundServiceStartNotAllowedException
                ) {
                    Log.w(TAG, "Démarrage FGS refusé par le système : ${e.message}")
                } else if (e is SecurityException) {
                    Log.w(TAG, "Permission manquante pour démarrer le FGS : ${e.message}")
                } else {
                    throw e
                }
            }
        }

        /**
         * Settings "Mesh radio" toggle: persist the flag, then (re)start the
         * engine through the normal boot path (identity, transport, tracer if
         * enabled). Off: persist and stop everything the engine owns
         * ([MeshService.stopMesh]). Safe to call repeatedly and from anywhere
         * (service may not be running yet — [ensureRunning] triggers the boot
         * which honours the flag).
         */
        fun setMeshEnabled(context: Context, enabled: Boolean) {
            // Demo-critical fix: persist FIRST, then act on the result. The
            // previous version launched the DataStore write and the engine
            // restart concurrently — bootIfPossible() could read the stale
            // pref and abort with "Mesh radio is turned off" even though the
            // user had just switched it ON (observed on hardware: the toggle
            // needed two taps). Chaining inside the same coroutine removes
            // the race; the write is a fast disk op, the delay is invisible.
            meshToggleScope.launch {
                context.meshSettingsStore.edit { it[KEY_MESH_ENABLED] = enabled }
                val service = instance
                if (service == null) {
                    if (enabled) ensureRunning(context)
                    return@launch
                }
                if (enabled) {
                    service.scope.launch { service.bootIfPossible() }
                } else {
                    service.stopMesh()
                }
            }
        }

        /**
         * Settings "Tracer mode" toggle: persist the flag and, when the mesh
         * is up, start the location-sharing loop. Off: stop the loop (the
         * mesh engine itself keeps running). The loop also stops whenever the
         * mesh is switched off ([MeshService.stopMesh]).
         */
        fun setTracerEnabled(context: Context, enabled: Boolean) {
            meshToggleScope.launch {
                context.meshSettingsStore.edit { it[KEY_TRACER_ENABLED] = enabled }
            }
            val service = instance ?: return
            if (enabled) {
                if (service.engine != null) service.startTracer()
            } else {
                service.stopTracer()
            }
        }

        /**
         * Admin composer: build + sign an [AlertV2] with the MAALSI demo key
         * and queue it for broadcast. [reviseOf] != null revises an existing
         * alert (same alertId, revision + 1). Fire-and-forget — progress is
         * visible on the Transmissions screen.
         */
        fun composeAlert(
            text: String?,
            durationMin: Int?,
            ttlSec: Int,
            severity: Int,
            category: Int,
            textRef: Int = 0,
            reviseOf: AlertHistoryRecord? = null,
        ) {
            val service = instance ?: return
            service.scope.launch {
                val engine = service.engine ?: return@launch
                val alertId = reviseOf?.alertId ?: Random.nextLong(1, Long.MAX_VALUE)
                // Wire revision is u8 (AlertV2Codec): saturate at 255 instead of
                // letting Int overflow silently wrap around the wire byte.
                val revision = ((reviseOf?.revision ?: 0) + 1).coerceAtMost(0xFF)
                val payload = AlertV2(
                    alertId = alertId,
                    issuedAt = reviseOf?.issuedAt ?: System.currentTimeMillis() / 1_000L,
                    ttlSec = ttlSec,
                    severity = severity,
                    category = category,
                    langId = 1,
                    textRef = if (text.isNullOrBlank()) reviseOf?.textRef ?: textRef else 0,
                    revision = revision,
                    durationMin = durationMin,
                    text = text?.takeIf { it.isNotBlank() },
                    signature = ByteArray(AlertV2.SIGNATURE_SIZE),
                )
                val signed = AlertCrypto.signV2(DemoSigningKeys.MAALSI_DEMO_SEED, payload)
                val body = AlertV2Codec.encode(signed)
                val label = payload.text?.take(40) ?: "template ${payload.textRef}"
                engine.publishSignedAlert(body, label)
                if (category == AlertV2.CATEGORY_NORMALIZATION) {
                    service.getSystemService(NotificationManager::class.java)
                        .cancel(ALERT_NOTIFICATION_ID)
                }
                MeshUiState.bumpAlerts()
            }
        }

        /** Transmissions screen: re-queue a FAILED transmission (retry). */
        fun retryTransmission(id: Long) {
            val service = instance ?: return
            service.scope.launch { service.engine?.queue?.retry(id) }
        }

        /**
         * P4b thread screen: encrypt a private message for [peerFingerprint]
         * (resolve the peer's X25519 key from the registry), queue it for
         * broadcast and record the OUT row. If the peer key is unknown (no
         * PRESENCE with a key heard yet), the failure surfaces through
         * [MeshUiState.messageError] instead of crashing.
         */
        fun sendMessage(peerFingerprint: String, text: String) {
            val service = instance ?: return
            service.scope.launch {
                val engine = service.engine
                val priv = service.myPrivateKey
                if (priv == null) {
                    MeshUiState.publishMessageError("Mesh identity not ready yet — retry in a moment")
                    return@launch
                }
                val peer = engine?.registry?.peers()?.firstOrNull { entry ->
                    val pub = entry.x25519Pub
                    pub != null && x25519Fingerprint(pub) == peerFingerprint
                }
                val msgStore = AppStores.messageStore(service)
                val peerPub = peer?.x25519Pub
                if (engine != null && peerPub != null) {
                    val peerName = peer.name ?: peerFingerprint
                    val messageId = msgStore.insertMessage(
                        MessageRecord(
                            id = 0,
                            peerFingerprint = peerFingerprint,
                            peerName = peerName,
                            direction = MessageRecord.DIR_OUT,
                            text = text,
                            sentAtMs = System.currentTimeMillis(),
                            readAtMs = null,
                            status = MessageRecord.STATUS_PENDING,
                        ),
                    )
                    service.dispatchOutboundMessage(
                        engine = engine,
                        priv = priv,
                        peerPub = peerPub,
                        messageId = messageId,
                        peerName = peerName,
                        text = text,
                    )
                } else {
                    val peerName = msgStore.thread(peerFingerprint).lastOrNull()?.peerName ?: peerFingerprint
                    msgStore.insertMessage(
                        MessageRecord(
                            id = 0,
                            peerFingerprint = peerFingerprint,
                            peerName = peerName,
                            direction = MessageRecord.DIR_OUT,
                            text = text,
                            sentAtMs = System.currentTimeMillis(),
                            readAtMs = null,
                            status = MessageRecord.STATUS_WAITING_PEER,
                        ),
                    )
                }
                MeshUiState.bumpMessages()
            }
        }

        /**
         * Thread screen "Share current location" (P4b): best-effort fix for
         * the UI — null when the permission is missing, location services
         * are off or no fix arrives within the bounded wait. See
         * [currentLocation] for the tracer's own usage.
         */
        suspend fun fetchCurrentLocation(): Pair<Double, Double>? =
            instance?.currentLocation()

        /** Admin "Resolve alert": mark history resolved + drop the persistent alert. */
        fun resolveAlert(alertId: Long) {
            val service = instance ?: return
            service.scope.launch {
                service.storeRef?.setHistoryStatus(
                    alertId,
                    AlertHistoryRecord.STATUS_RESOLVED,
                    System.currentTimeMillis() / 1_000L,
                )
                service.getSystemService(NotificationManager::class.java)
                    .cancel(ALERT_NOTIFICATION_ID)
                MeshUiState.bumpAlerts()
            }
        }

        /** Admin "Clear all": mark every active alert resolved locally + drop the persistent notification. */
        fun resolveAllAlerts() {
            val service = instance ?: return
            service.scope.launch {
                service.storeRef?.resolveAllActive(System.currentTimeMillis() / 1_000L)
                service.getSystemService(NotificationManager::class.java)
                    .cancel(ALERT_NOTIFICATION_ID)
                MeshUiState.bumpAlerts()
            }
        }
    }
}