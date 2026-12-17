package com.maalsi.blackout.p2p

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertisingSet
import android.bluetooth.le.AdvertisingSetCallback
import android.bluetooth.le.AdvertisingSetParameters
import android.bluetooth.le.BluetoothLeAdvertiser
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.os.ParcelUuid
import android.util.Log
import com.juul.kable.Filter
import com.juul.kable.Scanner
import com.juul.kable.UnmetRequirementException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.uuid.Uuid
import kotlin.uuid.toJavaUuid

/**
 * Mesh service UUID, version 16 bits (P4a, docs/P4A-PLAN.md §2): `0xB10A`, a
 * project-local custom value (not a Bluetooth SIG allocation — demo-only, to
 * be revisited before any store publication).
 *
 * Why 16 bits: a legacy 31-byte advertisement with a 128-bit UUID leaves only
 * 8 service-data bytes (flags 3 + AD header 2 + UUID 16 + data), forcing
 * 8-byte slices; with the 16-bit form the same budget leaves 20 data bytes
 * (flags 3 + AD header 2 + UUID 2 + data) → MAX_SLICE = 20, i.e. ~2× fewer
 * chunks per envelope and ~2× faster transmissions.
 *
 * On the wire the controller emits the shortest representation (AD type 0x16,
 * 2-byte UUID); Android's scanner expands 16-bit UUIDs to the SIG base form,
 * so both sides use the expanded UUID below.
 */
object MeshUuid {
    /** 0xB10A expanded to the Bluetooth SIG base UUID (what scanners see). */
    val uuid: Uuid = Uuid.parse("0000b10a-0000-1000-8000-00805f9b34fb")
    val parcel: ParcelUuid = ParcelUuid(uuid.toJavaUuid())
}

/**
 * Production [BleTransport] on Android.
 *
 * The two roles are split according to Kable's actual capabilities (see the
 * [BleTransport] docstring and docs/DEMO-P2.md):
 *
 * - **Inbound (scan)** — Kable [Scanner] with `SCAN_MODE_LOW_LATENCY`.
 *   Registers a native `ScanFilter` on `ServiceData` for [MeshUuid.uuid] with
 *   a 1-byte zero mask (`data = [0]`, `dataMask = [0]`) through Kable's
 *   `filters { }` DSL. Because both `data` and `dataMask` are non-null, this
 *   avoids the `ScanFilter.matchesPartialData` NPE on API 36+ while matching
 *   every advertisement carrying AD Type `0x16` (Service Data, ≥ 1 byte) for
 *   the mesh UUID directly in the controller — fewer wakeups and less
 *   exposure to OEM scan throttling. `.mapNotNull` on `serviceData(MeshUuid)`
 *   remains as defence in depth.
 *
 * - **Outbound (advertise)** — `android.bluetooth.le.BluetoothLeAdvertiser`
 *   advertising sets; Kable does not implement the GAP advertiser role. One
 *   advertising set is started on demand (first chunk of a broadcast) and kept
 *   running; every chunk is then pushed with `AdvertisingSet.setAdvertisingData`
 *   while the set advertises (live updates are supported, up to 251 bytes).
 *
 *   Advertisements are always sent in **legacy mode** (31-byte payloads, LE
 *   1M PHY): BLE 5 extended advertising is invisible to legacy scanners and
 *   Kable does not surface extended-advertisement payloads to the inbound
 *   flow (verified on a Pixel 9 Pro → Galaxy A54 hardware test: the receiver's
 *   controller logged extended-advertisement reports while the app received
 *   nothing). Legacy mode is universally parseable and the 20-byte chunks fit
 *   the legacy budget with the 16-bit mesh UUID (flags + AD header + 2-byte
 *   UUID + 20 data bytes = 27 ≤ 31).
 */
class AndroidBleTransport(context: Context) : BleTransport {

    private val tag = "AndroidBleTransport"
    private val appContext = context.applicationContext

    private val adapter: BluetoothAdapter? = run {
        val manager = appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        manager?.adapter
    }

    private val advertiser: BluetoothLeAdvertiser?
        get() = adapter?.bluetoothLeAdvertiser

    // ---- inbound: Kable Scanner ----

    override fun inbound(): Flow<RawAdvert> {
        // Construit à l'abonnement pour refléter l'état réel de l'adaptateur (ex. BT activé après démarrage).
        val scanner = Scanner {
            scanSettings = ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                .apply {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                        adapter?.isLeExtendedAdvertisingSupported == true
                    ) {
                        setLegacy(false)
                        setPhy(BluetoothDevice.PHY_LE_1M)
                    } else {
                        setLegacy(true)
                    }
                }
                .build()
            filters {
                match {
                    serviceData = serviceData + Filter.ServiceData(
                        uuid = MeshUuid.uuid,
                        // Le 1er octet (total) est dans 1..64 donc bit 7 == 0 : évite NPE API 36+ et rejet APCF tout-à-zéro.
                        data = byteArrayOf(0x00),
                        dataMask = byteArrayOf(0x80.toByte()),
                    )
                }
            }
        }
        return scanner.advertisements
            .mapNotNull { advert ->
                val data = advert.serviceData(MeshUuid.uuid) ?: return@mapNotNull null
                RawAdvert(sourceId = advert.identifier, rssi = advert.rssi, data = data)
            }
            .catch { error ->
                // Audit fix 1: map the platform's "scan refused" failure to
                // ScanUnavailableException so the engine's supervision loop
                // retries on a fixed calm interval and surfaces the reason in
                // the status/diagnostics (was: silent Log.w + dead flow — the
                // "Galaxy emits but never receives" symptom).
                if (error is UnmetRequirementException) {
                    throw ScanUnavailableException(error.message ?: "scan refused by the platform")
                } else {
                    throw error
                }
            }
    }

    // ---- outbound: Android advertising set ----

    private val setCallback = object : AdvertisingSetCallback() {
        override fun onAdvertisingSetStarted(set: AdvertisingSet, txPower: Int, status: Int) {
            val deferred = startDeferred
            if (status == AdvertisingSetCallback.ADVERTISE_SUCCESS) {
                if (deferred == null || !deferred.complete(set)) {
                    // Démarrage expiré ou annulé : libère immédiatement le slot HCI pour éviter une fuite.
                    try {
                        advertiser?.stopAdvertisingSet(this)
                    } catch (_: Exception) {
                    }
                }
            } else {
                val message = "advertising set start failed: ${describeStatus(status)}"
                Log.w(tag, message)
                deferred?.completeExceptionally(IllegalStateException(message))
            }
        }

        override fun onAdvertisingEnabled(set: AdvertisingSet, enabled: Boolean, status: Int) {
            if (status != AdvertisingSetCallback.ADVERTISE_SUCCESS) {
                Log.w(tag, "advertising enabled=$enabled failed: ${describeStatus(status)}")
            }
            enableDeferred?.complete(status)
        }

        override fun onAdvertisingSetStopped(set: AdvertisingSet) {
            Log.i(tag, "advertising set stopped")
            started = null
        }

        override fun onAdvertisingDataSet(set: AdvertisingSet, status: Int) {
            if (status != AdvertisingSetCallback.ADVERTISE_SUCCESS) {
                Log.w(tag, "advertising data update failed: ${describeStatus(status)}")
            }
        }

        override fun onAdvertisingParametersUpdated(set: AdvertisingSet, txPower: Int, status: Int) {
            if (status != AdvertisingSetCallback.ADVERTISE_SUCCESS) {
                Log.w(tag, "advertising parameters update failed: ${describeStatus(status)}")
            }
            paramsUpdatedDeferred?.complete(status)
        }
    }

    private val legacyMutex = Mutex()

    @Volatile
    private var started: AdvertisingSet? = null

    /**
     * TX power level for the advertising set, lowered at runtime until the
     * controller accepts one. Samsung SM-S711B firmware rejects HIGH and
     * MEDIUM synchronously ("unknown txPowerLevel N"), which would
     * otherwise kill every advertisement on that device; the first level
     * accepted is remembered for the rest of the process.
     */
    @Volatile
    private var txPowerLevel = AdvertisingSetParameters.TX_POWER_HIGH

    /**
     * Audit cause #8 — current controller-side advertising interval (ms),
     * moved by [applyAdvertisingIntervalMs] between 100 ms (busy mesh) and
     * 2.5 s (idle duty cycle). Starts at the LOW_LATENCY default.
     */
    @Volatile
    private var currentIntervalMs = 100L

    /** Audit fix 1/4 — diagnostics: null while no advertising set is active. */
    override val advertisingTxPowerLevel: Int?
        get() = if (started != null) txPowerLevel else null

    @Volatile
    private var startDeferred: CompletableDeferred<AdvertisingSet>? = null

    @Volatile
    private var enableDeferred: CompletableDeferred<Int>? = null

    @Volatile
    private var paramsUpdatedDeferred: CompletableDeferred<Int>? = null

    // ---- outbound BLE 5 Extended Advertising (S1) ----

    private val extendedMutex = Mutex()

    @Volatile
    private var extendedSet: AdvertisingSet? = null

    @Volatile
    private var extendedSetDisabled = false

    @Volatile
    private var extendedStartDeferred: CompletableDeferred<AdvertisingSet>? = null

    private val extendedCallback = object : AdvertisingSetCallback() {
        override fun onAdvertisingSetStarted(set: AdvertisingSet, txPower: Int, status: Int) {
            val deferred = extendedStartDeferred
            if (status == AdvertisingSetCallback.ADVERTISE_SUCCESS) {
                if (deferred == null || !deferred.complete(set)) {
                    // Démarrage expiré ou annulé : libère immédiatement le slot HCI pour éviter une fuite.
                    try {
                        advertiser?.stopAdvertisingSet(this)
                    } catch (_: Exception) {
                    }
                }
            } else {
                if (status == AdvertisingSetCallback.ADVERTISE_FAILED_FEATURE_UNSUPPORTED) {
                    extendedSetDisabled = true
                }
                val message = "extended advertising set start failed: ${describeStatus(status)}"
                Log.w(tag, message)
                deferred?.completeExceptionally(IllegalStateException(message))
            }
        }

        override fun onAdvertisingEnabled(set: AdvertisingSet, enabled: Boolean, status: Int) {
            if (status != AdvertisingSetCallback.ADVERTISE_SUCCESS) {
                Log.w(tag, "extended advertising enabled=$enabled failed: ${describeStatus(status)}")
            }
        }

        override fun onAdvertisingSetStopped(set: AdvertisingSet) {
            Log.i(tag, "extended advertising set stopped")
            extendedSet = null
        }

        override fun onAdvertisingDataSet(set: AdvertisingSet, status: Int) {
            if (status != AdvertisingSetCallback.ADVERTISE_SUCCESS) {
                if (status == AdvertisingSetCallback.ADVERTISE_FAILED_FEATURE_UNSUPPORTED) {
                    extendedSetDisabled = true
                }
                Log.w(tag, "extended advertising data update failed: ${describeStatus(status)}")
            }
        }
    }

    /** Calcule la taille maximale d'enveloppe acceptée selon la capacité matérielle du contrôleur. */
    private fun maxExtendedEnvelopeBytes(): Int =
        minOf(
            MAX_EXTENDED_ENVELOPE_BYTES,
            ((adapter?.leMaximumAdvertisingDataLength ?: 0) - EXTENDED_AD_OVERHEAD_BYTES).coerceAtLeast(0),
        )

    /** Indique si le contrôleur permet l'envoi d'enveloppes complètes en BLE 5 Extended Advertising. */
    override val supportsExtendedPayload: Boolean
        get() = !extendedSetDisabled &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            adapter?.isLeExtendedAdvertisingSupported == true &&
            maxExtendedEnvelopeBytes() >= 150

    override suspend fun sendAdvChunk(chunk: ByteArray) {
        legacyMutex.withLock {
            try {
                val data = AdvertiseData.Builder()
                    .addServiceData(MeshUuid.parcel, chunk)
                    .build()
                val existing = started
                if (existing == null) {
                    // ensureAdvertisingSetLocked démarre déjà le set avec `data` : pas de second setAdvertisingData.
                    ensureAdvertisingSetLocked(data)
                    return
                }
                existing.setAdvertisingData(data)
            } catch (error: Exception) {
                // Never propagate: one failed chunk must not kill the engine's
                // broadcast coroutine — the engine re-broadcasts every round.
                Log.w(tag, "sendAdvChunk failed: ${error.message}")
            }
        }
    }

    /**
     * Envoie une enveloppe complète en un seul paquet BLE 5 Extended Advertising
     * au format `[total=1][seq=0][envelope]` compatible avec `FragmentAssembler`.
     */
    override suspend fun sendExtendedEnvelope(envelope: ByteArray) {
        if (!supportsExtendedPayload || envelope.size > maxExtendedEnvelopeBytes()) return
        val packet = ByteArray(2 + envelope.size)
        packet[0] = 1
        packet[1] = 0
        envelope.copyInto(packet, 2)
        val data = AdvertiseData.Builder()
            .addServiceData(MeshUuid.parcel, packet)
            .build()

        extendedMutex.withLock {
            if (extendedSetDisabled) return
            val existing = extendedSet
            if (existing != null) {
                try {
                    existing.setAdvertisingData(data)
                } catch (error: Exception) {
                    Log.w(tag, "extended advertising data update failed: ${error.message}")
                }
                return
            }

            // Le set legacy est prioritaire pour ne pas lui voler le dernier slot matériel.
            if (started == null) return

            val advertiser = this.advertiser ?: run {
                Log.w(tag, "no BluetoothLeAdvertiser on this device")
                return
            }

            val startIndex = TX_POWER_LEVELS.indexOf(txPowerLevel).coerceAtLeast(0)
            for (i in startIndex until TX_POWER_LEVELS.size) {
                val level = TX_POWER_LEVELS[i]
                when (val result = tryStartExtendedSet(advertiser, data, level)) {
                    is StartResult.Started -> {
                        extendedSet = result.set
                        Log.i(tag, "extended advertising set started (txPowerLevel=$level)")
                        return
                    }
                    is StartResult.TxPowerRejected -> continue
                    is StartResult.Failed -> return
                }
            }
            Log.w(tag, "extended advertising set could not start: every tx power level rejected")
        }
    }

    /** Arrête le set BLE 5 Extended Advertising en cours pour libérer le slot HCI. */
    override suspend fun stopExtendedAdvertising() {
        extendedMutex.withLock {
            if (extendedSet != null) {
                try {
                    advertiser?.stopAdvertisingSet(extendedCallback)
                } catch (_: Exception) {
                    // Bluetooth éteint ou périphérique indisponible.
                }
                extendedSet = null
            }
        }
    }

    /** Une tentative de démarrage du set Extended Advertising au niveau TX donné. */
    private suspend fun tryStartExtendedSet(
        advertiser: BluetoothLeAdvertiser,
        initialData: AdvertiseData,
        level: Int,
    ): StartResult {
        val deferred = CompletableDeferred<AdvertisingSet>()
        extendedStartDeferred = deferred
        val outcome: StartResult = try {
            advertiser.startAdvertisingSet(
                buildExtendedParameters(level),
                initialData,
                /* scanResponse = */ null,
                /* periodicParameters = */ null,
                /* periodicData = */ null,
                extendedCallback,
            )
            val set = withTimeoutOrNull(SET_START_TIMEOUT_MS) { deferred.await() }
            if (set != null) StartResult.Started(set) else StartResult.Failed
        } catch (error: Exception) {
            if (error.message?.contains("txPowerLevel") == true) {
                Log.w(tag, "extended txPowerLevel $level rejected (${error.message})")
                StartResult.TxPowerRejected
            } else {
                Log.w(tag, "extended advertising set start failed: ${error::class.simpleName}: ${error.message}")
                StartResult.Failed
            }
        } finally {
            extendedStartDeferred = null
        }
        return outcome
    }

    /**
     * Starts the (single) advertising set with [initialData] — the first chunk
     * of the broadcast — and awaits `onAdvertisingSetStarted` (bounded).
     *
     * Doit être appelée sous [legacyMutex].
     */
    private suspend fun ensureAdvertisingSetLocked(initialData: AdvertiseData): AdvertisingSet? {
        started?.let { return it }
        val advertiser = this.advertiser ?: run {
            Log.w(tag, "no BluetoothLeAdvertiser on this device")
            return null
        }
        val startIndex = TX_POWER_LEVELS.indexOf(txPowerLevel).coerceAtLeast(0)
        for (i in startIndex until TX_POWER_LEVELS.size) {
            val level = TX_POWER_LEVELS[i]
            when (val result = tryStartSet(advertiser, initialData, level)) {
                is StartResult.Started -> {
                    txPowerLevel = level
                    Log.i(tag, "advertising set started (txPowerLevel=$level)")
                    started = result.set
                    return result.set
                }
                is StartResult.TxPowerRejected -> continue
                is StartResult.Failed -> return null
            }
        }
        Log.w(tag, "advertising set could not start: every tx power level rejected")
        return null
    }

    /** One `startAdvertisingSet` attempt at the given TX power level. */
    private suspend fun tryStartSet(
        advertiser: BluetoothLeAdvertiser,
        initialData: AdvertiseData,
        level: Int,
    ): StartResult {
        val deferred = CompletableDeferred<AdvertisingSet>()
        startDeferred = deferred
        val outcome: StartResult = try {
            advertiser.startAdvertisingSet(
                buildParameters(level),
                initialData,
                /* scanResponse = */ null,
                /* periodicParameters = */ null,
                /* periodicData = */ null,
                setCallback,
            )
            val set = withTimeoutOrNull(SET_START_TIMEOUT_MS) { deferred.await() }
            if (set != null) StartResult.Started(set) else StartResult.Failed
        } catch (error: Exception) {
            // Samsung throws synchronously from startAdvertisingSet for
            // rejected levels ("unknown txPowerLevel N"); a failure status
            // arrives via onAdvertisingSetStarted instead.
            if (error.message?.contains("txPowerLevel") == true) {
                Log.w(tag, "txPowerLevel $level rejected (${error.message})")
                StartResult.TxPowerRejected
            } else {
                Log.w(tag, "advertising set start failed: ${error::class.simpleName}: ${error.message}")
                StartResult.Failed
            }
        }
        startDeferred = null
        return outcome
    }

    private sealed interface StartResult {
        data class Started(val set: AdvertisingSet) : StartResult
        object TxPowerRejected : StartResult
        object Failed : StartResult
    }

    private fun buildParameters(txPowerLevel: Int): AdvertisingSetParameters =
        buildParameters(txPowerLevel, currentIntervalMs)

    private fun buildParameters(txPowerLevel: Int, intervalMs: Long): AdvertisingSetParameters {
        val builder = AdvertisingSetParameters.Builder()
            .setConnectable(false)
            .setScannable(false)
            .setInterval(msToIntervalUnits(intervalMs)) // default: 100 ms, LOW_LATENCY
            .setTxPowerLevel(txPowerLevel)
        // Always legacy: extended advertisements are not reliably delivered to
        // scanner apps across generations (see class KDoc).
        builder.setLegacyMode(true)
        return builder.build()
    }

    private fun buildExtendedParameters(txPowerLevel: Int): AdvertisingSetParameters =
        AdvertisingSetParameters.Builder()
            .setLegacyMode(false)
            .setPrimaryPhy(BluetoothDevice.PHY_LE_1M)
            .setSecondaryPhy(BluetoothDevice.PHY_LE_1M)
            .setInterval(msToIntervalUnits(MIN_ADVERTISE_INTERVAL_MS))
            .setTxPowerLevel(txPowerLevel)
            .setConnectable(false)
            .setScannable(false)
            .build()

    /**
     * Audit cause #8 — advertising duty cycle: move the advertising to a new
     * controller-side interval (see [AdvertiseScheduler]). Exécute une séquence
     * HCI callback-driven (désactivation → paramètres → réactivation) sous
     * [legacyMutex] ; en cas d'échec, le set est arrêté pour garantir une
     * auto-récupération au prochain [sendAdvChunk].
     */
    override suspend fun applyAdvertisingIntervalMs(intervalMs: Long) {
        legacyMutex.withLock {
            val clamped = intervalMs.coerceIn(MIN_ADVERTISE_INTERVAL_MS, MAX_ADVERTISE_INTERVAL_MS)
            if (clamped == currentIntervalMs) return
            val set = started
            if (set == null) {
                currentIntervalMs = clamped
                return
            }
            try {
                // 1. Désactivation du set avant mise à jour des paramètres HCI
                val disableDeferred = CompletableDeferred<Int>()
                enableDeferred = disableDeferred
                set.enableAdvertising(false, 0, 0)
                val disableStatus = withTimeoutOrNull(HCI_OP_TIMEOUT_MS) { disableDeferred.await() }
                enableDeferred = null
                if (disableStatus != AdvertisingSetCallback.ADVERTISE_SUCCESS) {
                    Log.w(tag, "interval update: disable failed (status=$disableStatus)")
                    stopLegacySetLocked()
                    return
                }

                // 2. Mise à jour des paramètres avec le nouvel intervalle
                val paramsDeferred = CompletableDeferred<Int>()
                paramsUpdatedDeferred = paramsDeferred
                set.setAdvertisingParameters(buildParameters(txPowerLevel, clamped))
                val paramsStatus = withTimeoutOrNull(HCI_OP_TIMEOUT_MS) { paramsDeferred.await() }
                paramsUpdatedDeferred = null
                if (paramsStatus != AdvertisingSetCallback.ADVERTISE_SUCCESS) {
                    Log.w(tag, "interval update: setAdvertisingParameters failed (status=$paramsStatus)")
                    val reenableDeferred = CompletableDeferred<Int>()
                    enableDeferred = reenableDeferred
                    set.enableAdvertising(true, 0, 0)
                    val reenableStatus = withTimeoutOrNull(HCI_OP_TIMEOUT_MS) { reenableDeferred.await() }
                    enableDeferred = null
                    if (reenableStatus != AdvertisingSetCallback.ADVERTISE_SUCCESS) {
                        stopLegacySetLocked()
                    }
                    return
                }

                // 3. Réactivation du set
                val reenableDeferred = CompletableDeferred<Int>()
                enableDeferred = reenableDeferred
                set.enableAdvertising(true, 0, 0)
                val reenableStatus = withTimeoutOrNull(HCI_OP_TIMEOUT_MS) { reenableDeferred.await() }
                enableDeferred = null
                if (reenableStatus != AdvertisingSetCallback.ADVERTISE_SUCCESS) {
                    Log.w(tag, "interval update: re-enable failed (status=$reenableStatus)")
                    stopLegacySetLocked()
                    return
                }

                currentIntervalMs = clamped
            } catch (error: Exception) {
                Log.w(tag, "advertising interval update failed: ${error.message}")
                stopLegacySetLocked()
            } finally {
                enableDeferred = null
                paramsUpdatedDeferred = null
            }
        }
    }

    /** Arrête le set legacy et réinitialise `started` (à appeler sous [legacyMutex]). */
    private fun stopLegacySetLocked() {
        try {
            advertiser?.stopAdvertisingSet(setCallback)
        } catch (_: Exception) {
            // Bluetooth off / device gone — nothing left to clean up.
        }
        started = null
    }

    /** Advertising interval in 0.625 ms units (the platform's unit). */
    private fun msToIntervalUnits(intervalMs: Long): Int =
        (intervalMs * 1000 / 625).toInt().coerceAtLeast(1)

    /** Stops both legacy and extended advertising sets (best effort; safe to call repeatedly). */
    override fun close() {
        val locked = legacyMutex.tryLock()
        try {
            startDeferred?.cancel()
            startDeferred = null
            enableDeferred?.cancel()
            enableDeferred = null
            paramsUpdatedDeferred?.cancel()
            paramsUpdatedDeferred = null
            try {
                advertiser?.stopAdvertisingSet(setCallback)
            } catch (_: Exception) {
                // Bluetooth off / device gone — nothing left to clean up.
            }
            started = null
        } finally {
            if (locked) legacyMutex.unlock()
        }

        val extLocked = extendedMutex.tryLock()
        try {
            extendedStartDeferred?.cancel()
            extendedStartDeferred = null
            try {
                advertiser?.stopAdvertisingSet(extendedCallback)
            } catch (_: Exception) {
                // Bluetooth off / device gone — nothing left to clean up.
            }
            extendedSet = null
        } finally {
            if (extLocked) extendedMutex.unlock()
        }
    }

    private fun describeStatus(status: Int): String = when (status) {
        AdvertisingSetCallback.ADVERTISE_FAILED_DATA_TOO_LARGE -> "DATA_TOO_LARGE"
        AdvertisingSetCallback.ADVERTISE_FAILED_TOO_MANY_ADVERTISERS -> "TOO_MANY_ADVERTISERS"
        AdvertisingSetCallback.ADVERTISE_FAILED_ALREADY_STARTED -> "ALREADY_STARTED"
        AdvertisingSetCallback.ADVERTISE_FAILED_INTERNAL_ERROR -> "INTERNAL_ERROR"
        AdvertisingSetCallback.ADVERTISE_FAILED_FEATURE_UNSUPPORTED -> "FEATURE_UNSUPPORTED"
        else -> "status=$status"
    }

    private companion object {
        /** Duty-cycle bounds (audit cause #8): never faster than LOW_LATENCY. */
        const val MIN_ADVERTISE_INTERVAL_MS = 100L
        const val MAX_ADVERTISE_INTERVAL_MS = 2_500L

        /** Upper bound for `onAdvertisingSetStarted` (controller hiccup guard). */
        const val SET_START_TIMEOUT_MS = 5_000L

        /** Délai maximal d'attente pour les callbacks HCI (`onAdvertisingEnabled`, `onAdvertisingParametersUpdated`). */
        const val HCI_OP_TIMEOUT_MS = 1_500L

        /** Surcoût octets de l'en-tête AD + UUID 16 bits + en-tête paquet pour l'Extended Advertising. */
        const val EXTENDED_AD_OVERHEAD_BYTES = 12

        /** Taille maximale d'enveloppe acceptée en Extended Advertising (en-tête 2 octets inclus <= 222). */
        const val MAX_EXTENDED_ENVELOPE_BYTES = 220

        /** Niveaux de puissance TX ordonnés du plus fort au plus faible pour `AdvertisingSetParameters`. */
        val TX_POWER_LEVELS = listOf(
            AdvertisingSetParameters.TX_POWER_HIGH,
            AdvertisingSetParameters.TX_POWER_MEDIUM,
            AdvertisingSetParameters.TX_POWER_LOW,
            AdvertisingSetParameters.TX_POWER_ULTRA_LOW,
        )
    }
}