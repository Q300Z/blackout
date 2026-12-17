package com.maalsi.blackout.p2p

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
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

    private val advertiser: BluetoothLeAdvertiser? = adapter?.bluetoothLeAdvertiser

    /** BLE 5 extended advertising available? (API 33+ only.) */
    private val extendedAdvertising: Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            adapter?.isLeExtendedAdvertisingSupported == true

    // ---- inbound: Kable Scanner ----

    private val scanner = Scanner {
        scanSettings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        filters {
            match {
                serviceData = serviceData + Filter.ServiceData(
                    uuid = MeshUuid.uuid,
                    data = byteArrayOf(0),
                    dataMask = byteArrayOf(0),
                )
            }
        }
    }

    override fun inbound(): Flow<RawAdvert> = scanner.advertisements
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

    // ---- outbound: Android advertising set ----

    private val setCallback = object : AdvertisingSetCallback() {
        override fun onAdvertisingSetStarted(set: AdvertisingSet, txPower: Int, status: Int) {
            if (status == AdvertisingSetCallback.ADVERTISE_SUCCESS) {
                startDeferred?.complete(set)
            } else {
                val message = "advertising set start failed: ${describeStatus(status)}"
                Log.w(tag, message)
                startDeferred?.completeExceptionally(IllegalStateException(message))
            }
        }

        override fun onAdvertisingEnabled(set: AdvertisingSet, enabled: Boolean, status: Int) {
            if (!enabled && status != AdvertisingSetCallback.ADVERTISE_SUCCESS) {
                Log.w(tag, "advertising disabled: ${describeStatus(status)}")
            }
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
    }

    private val startMutex = Mutex()

    @Volatile
    private var started: AdvertisingSet? = null

    /**
     * TX power level for the advertising set, lowered at runtime until the
     * controller accepts one. Samsung SM-S711B firmware rejects HIGH (3) and
     * MEDIUM (2) synchronously ("unknown txPowerLevel N"), which would
     * otherwise kill every advertisement on that device; the first level
     * accepted is remembered for the rest of the process.
     */
    @Volatile
    private var txPowerLevel = AdvertiseSettings.ADVERTISE_TX_POWER_HIGH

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

    private var startDeferred: CompletableDeferred<AdvertisingSet>? = null

    override suspend fun sendAdvChunk(chunk: ByteArray) {
        try {
            val data = AdvertiseData.Builder()
                .addServiceData(MeshUuid.parcel, chunk)
                .build()
            val set = started ?: ensureAdvertisingSet(data) ?: return
            set.setAdvertisingData(data)
        } catch (error: Exception) {
            // Never propagate: one failed chunk must not kill the engine's
            // broadcast coroutine — the engine re-broadcasts every round.
            Log.w(tag, "sendAdvChunk failed: ${error.message}")
        }
    }

    /**
     * Starts the (single) advertising set with [initialData] — the first chunk
     * of the broadcast — and awaits `onAdvertisingSetStarted` (bounded).
     *
     * TX power levels are walked from [txPowerLevel] down to ULTRA_LOW: some
     * controllers reject HIGH/MEDIUM synchronously (see [txPowerLevel] KDoc).
     * A non-tx-power failure gives up for this round (the engine retries on
     * the next broadcast); a rejected level simply moves to the next one.
     */
    private suspend fun ensureAdvertisingSet(initialData: AdvertiseData): AdvertisingSet? {
        val advertiser = this.advertiser ?: run {
            Log.w(tag, "no BluetoothLeAdvertiser on this device")
            return null
        }
        return startMutex.withLock {
            started ?: run {
                var level = txPowerLevel
                while (level >= AdvertiseSettings.ADVERTISE_TX_POWER_ULTRA_LOW) {
                    when (val result = tryStartSet(advertiser, initialData, level)) {
                        is StartResult.Started -> {
                            txPowerLevel = level
                            Log.i(tag, "advertising set started (txPowerLevel=$level)")
                            started = result.set
                            return@run result.set
                        }
                        is StartResult.TxPowerRejected -> level--
                        is StartResult.Failed -> return@run null
                    }
                }
                Log.w(tag, "advertising set could not start: every tx power level rejected")
                null
            }
        }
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

    /**
     * Audit cause #8 — advertising duty cycle: move the advertising to a new
     * controller-side interval (see [AdvertiseScheduler]). The desired
     * interval is remembered even while no set is active (a set started later
     * picks it up); with a set running, the parameters are applied live. A
     * rejected change reverts the field so the engine's next tick retries.
     */
    override fun applyAdvertisingIntervalMs(intervalMs: Long) {
        val clamped = intervalMs.coerceIn(MIN_ADVERTISE_INTERVAL_MS, MAX_ADVERTISE_INTERVAL_MS)
        if (clamped == currentIntervalMs) return
        val previous = currentIntervalMs
        currentIntervalMs = clamped
        val set = started ?: return // no set yet: applied on next start
        try {
            set.setAdvertisingParameters(buildParameters(txPowerLevel, clamped))
        } catch (error: Exception) {
            // Same tolerance as txPowerLevel walking: one rejected change must
            // never break the engine — revert and let the next tick retry.
            currentIntervalMs = previous
            Log.w(tag, "advertising interval update failed: ${error.message}")
        }
    }

    /** Advertising interval in 0.625 ms units (the platform's unit). */
    private fun msToIntervalUnits(intervalMs: Long): Int =
        (intervalMs * 1000 / 625).toInt().coerceAtLeast(1)

    /** Stops the advertising set (best effort; safe to call repeatedly). */
    override fun close() {
        val set = started
        started = null
        startDeferred = null
        if (set != null) {
            try {
                advertiser?.stopAdvertisingSet(setCallback)
            } catch (_: Exception) {
                // Bluetooth off / device gone — nothing left to clean up.
            }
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
    }
}