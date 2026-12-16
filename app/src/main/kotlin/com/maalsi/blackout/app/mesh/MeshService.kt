package com.maalsi.blackout.app.mesh

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.LocationManager
import android.os.Build
import android.os.IBinder
import android.util.Log
import com.maalsi.blackout.app.MainActivity
import com.maalsi.blackout.app.R
import com.maalsi.blackout.data.ReceivedAlert
import com.maalsi.blackout.data.createAlertStore
import com.maalsi.blackout.p2p.AlertTemplates
import com.maalsi.blackout.p2p.AndroidBleTransport
import com.maalsi.blackout.p2p.DemoSigningKeys
import com.maalsi.blackout.p2p.GossipConfig
import com.maalsi.blackout.p2p.GossipEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Foreground service hosting the P2P mesh: BLE scan + advertise + epidemic
 * relay, wired around [GossipEngine] with the SQLDelight inbox
 * ([createAlertStore]) and the pinned-key verifier ([DemoSigningKeys.PINNED_VERIFIER]).
 *
 * Lifecycle: started from the UI via [ensureRunning] (startForegroundService),
 * posts the persistent "Mesh active" notification on channel [CHANNEL_ID] and
 * turns every verified, deduped inbound alert into a local notification. The
 * demo sender (Mesh screen, DM-2) broadcasts through [sendSigned].
 */
class MeshService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var transport: AndroidBleTransport? = null
    private var engine: GossipEngine? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Foreground contract: post the persistent notification immediately,
        // then (re)start the engine only if it is not running yet.
        startForegroundNotification()
        if (engine == null) {
            val problem = meshProblem()
            if (problem == null) {
                startEngine()
                val detail = "Listening for signed MAALSI alerts over Bluetooth"
                updateMeshNotification("Mesh active", detail)
                MeshUiState.publishStatus(MeshUiState.Status(active = true, detail = detail))
            } else {
                Log.w(TAG, "mesh not started: $problem")
                updateMeshNotification("Mesh inactive", problem)
                MeshUiState.publishStatus(MeshUiState.Status(active = false, detail = problem))
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        transport?.close()
        transport = null
        engine = null
        instance = null
        MeshUiState.publishStatus(MeshUiState.Status(active = false, detail = "Mesh service stopped"))
        super.onDestroy()
    }

    // ---- engine wiring ----

    private fun startEngine() {
        val bleTransport = AndroidBleTransport(this)
        transport = bleTransport
        val gossipEngine = GossipEngine(
            transport = bleTransport,
            store = createAlertStore(this),
            verifier = DemoSigningKeys.PINNED_VERIFIER,
            nowSeconds = { System.currentTimeMillis() / 1_000L },
            nowMs = { System.currentTimeMillis() },
            onAlert = { alert -> notifyAlert(alert) },
            onPeerSeen = { sourceId, rssi -> MeshUiState.publishPeerSeen(sourceId, rssi) },
        )
        engine = gossipEngine
        gossipEngine.start(scope)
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

    /** Local notification for a verified, deduped inbound alert (engine callback). */
    private fun notifyAlert(alert: ReceivedAlert) {
        MeshUiState.publishAlert(alert)
        val notification = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_mesh_notify)
            .setContentTitle(AlertTemplates.titleFor(alert.textRef))
            .setContentText(AlertTemplates.textFor(alert.textRef))
            .setAutoCancel(true)
            .setContentIntent(mainActivityIntent())
            .build()
        getSystemService(NotificationManager::class.java).notify(alert.alertId.toInt(), notification)
    }

    private fun startForegroundNotification() {
        createChannel()
        val notification = meshNotification("Mesh active", "Starting the Bluetooth mesh…")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                MESH_NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
            )
        } else {
            startForeground(MESH_NOTIFICATION_ID, notification)
        }
    }

    private fun updateMeshNotification(title: String, text: String) {
        getSystemService(NotificationManager::class.java)
            .notify(MESH_NOTIFICATION_ID, meshNotification(title, text))
    }

    private fun meshNotification(title: String, text: String): Notification =
        Notification.Builder(this, CHANNEL_ID)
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
    }

    private fun mainActivityIntent(): PendingIntent = PendingIntent.getActivity(
        this,
        0,
        Intent(this, MainActivity::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    companion object {
        private const val TAG = "MeshService"

        /** Notification channel for mesh alerts (persistent + incoming alerts). */
        const val CHANNEL_ID = "blackout_alerts"

        private const val MESH_NOTIFICATION_ID = 1

        private val BLUETOOTH_RUNTIME_PERMISSIONS = arrayOf(
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.BLUETOOTH_ADVERTISE,
        )

        @Volatile
        private var instance: MeshService? = null

        /** Start the mesh service if needed (call from the UI — foreground-safe). */
        fun ensureRunning(context: Context) {
            context.startForegroundService(Intent(context, MeshService::class.java))
        }

        /**
         * Demo sender (DM-2): broadcast an already-signed 85-byte payload for
         * [durationMs]. No-op when the mesh service is not running.
         */
        fun sendSigned(payload: ByteArray, durationMs: Long = GossipConfig().senderBroadcastMs) {
            val service = instance ?: return
            service.scope.launch { service.engine?.publishSigned(payload, durationMs) }
        }
    }
}