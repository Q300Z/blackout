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
 * Project-local 128-bit mesh service UUID (randomly generated for P2; not a
 * Bluetooth SIG allocation — demo-only). Carried as 128-bit SERVICE_DATA
 * (AD type 0x21) in every advertisement.
 */
object MeshUuid {
    val uuid: Uuid = Uuid.parse("9659a312-5a52-4ec1-bd2e-fe6d20bd040b")
    val parcel: ParcelUuid = ParcelUuid(uuid.toJavaUuid())
}

/**
 * Production [BleTransport] on Android.
 *
 * The two roles are split according to Kable's actual capabilities (see the
 * [BleTransport] docstring and docs/DEMO-P2.md):
 *
 * - **Inbound (scan)** — Kable [Scanner] with `SCAN_MODE_LOW_LATENCY`, no
 *   native `ScanFilter`: `Filter.ServiceData` rejects empty data, and on
 *   API 36+ a UUID-only service-data filter risks an NPE inside
 *   `ScanFilter.matchesPartialData` when Kable passes `null` data (verified
 *   against the android-36.1 sources). The mesh filter therefore runs in
 *   Kotlin on `serviceData(MeshUuid)`; the extra advertisements reaching the
 *   app during a 30 s demo window are negligible.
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
 *   nothing). Legacy mode is universally parseable and the 10-byte chunks
 *   fit the legacy budget exactly (flags + 128-bit UUID + 10 data bytes = 31).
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

    // ---- inbound: Kable Scanner, flow-level mesh filter ----

    private val scanner = Scanner {
        scanSettings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
    }

    override fun inbound(): Flow<RawAdvert> = scanner.advertisements
        .mapNotNull { advert ->
            val data = advert.serviceData(MeshUuid.uuid) ?: return@mapNotNull null
            RawAdvert(sourceId = advert.identifier, rssi = advert.rssi, data = data)
        }
        .catch { error ->
            // UnmetRequirementException: scan unavailable (missing permissions,
            // Bluetooth off, or location services off on API <= 30). Log and
            // end the flow instead of crashing the engine's collector.
            if (error is UnmetRequirementException) {
                Log.w(tag, "scan unavailable: ${error.message}")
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

    private fun buildParameters(txPowerLevel: Int): AdvertisingSetParameters {
        val builder = AdvertisingSetParameters.Builder()
            .setConnectable(false)
            .setScannable(false)
            .setInterval(ADVERTISE_INTERVAL_0_625_MS) // 160 * 0.625 ms = 100 ms
            .setTxPowerLevel(txPowerLevel)
        // Always legacy: extended advertisements are not reliably delivered to
        // scanner apps across generations (see class KDoc).
        builder.setLegacyMode(true)
        return builder.build()
    }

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
        /** Advertising interval in 0.625 ms units (160 → 100 ms, LOW_LATENCY). */
        const val ADVERTISE_INTERVAL_0_625_MS = 160

        /** Upper bound for `onAdvertisingSetStarted` (controller hiccup guard). */
        const val SET_START_TIMEOUT_MS = 5_000L
    }
}