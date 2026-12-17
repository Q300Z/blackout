package com.maalsi.blackout.p2p

import kotlinx.coroutines.flow.Flow

/** One inbound BLE advertisement carrying a fragment of the mesh envelope. */
data class RawAdvert(
    /** Stable per-peer id (Android: MAC / random address as reported by the scanner). */
    val sourceId: String,
    val rssi: Int,
    /** Service data of the mesh UUID: one [Fragmenter] chunk. */
    val data: ByteArray,
) {
    override fun equals(other: Any?): Boolean =
        this === other || (other is RawAdvert &&
            sourceId == other.sourceId && rssi == other.rssi && data.contentEquals(other.data))

    override fun hashCode(): Int = 31 * sourceId.hashCode() + data.contentHashCode()
}

/**
 * Transport abstraction for the gossip engine — scan and advertising are
 * injectable so the whole engine is unit-testable with [FakeTransport].
 *
 * Production impl (androidMain): Kable `Scanner` for inbound advertisements
 * (scan/central role) + `android.bluetooth.le.BluetoothLeAdvertiser` for the
 * advertising role. See docs/DEMO-P2.md for the Kable-vs-advertiser rationale:
 * Kable 0.46 "peripheral builder" configures a REMOTE GATT peripheral
 * (mtu/phy/autoConnect), it does not advertise — the GAP advertiser role is
 * not covered by Kable.
 */
interface BleTransport {
    /** Inbound advertisements matching the mesh service UUID. */
    fun inbound(): Flow<RawAdvert>

    /**
     * Push one chunk as the advertisement payload (broadcast). Implementations
     * throttle internally; the engine calls this once per chunk, round after
     * round, for the broadcast duration.
     */
    suspend fun sendAdvChunk(chunk: ByteArray)

    /**
     * Audit fix 1/4 — diagnostics: TX power level of the currently active
     * advertising set (`AdvertiseSettings.ADVERTISE_TX_POWER_*` or
     * `AdvertisingSetParameters.TX_POWER_*` constant);
     * null when no set is advertising. Sampled by the engine's health pump.
     */
    val advertisingTxPowerLevel: Int? get() = null

    /**
     * Audit cause #8 — advertising duty cycle: apply a new controller-side
     * advertising interval (ms) to the running advertising set (see
     * [AdvertiseScheduler]). Default is a no-op for transports that keep a
     * fixed interval or have no advertising set.
     */
    suspend fun applyAdvertisingIntervalMs(intervalMs: Long) {}

    /** Indique si le contrôleur supporte l'envoi d'enveloppes BLE 5 non fragmentées. */
    val supportsExtendedPayload: Boolean get() = false

    /** Envoie une enveloppe complète en un seul paquet BLE 5 Extended Advertising. */
    suspend fun sendExtendedEnvelope(envelope: ByteArray) {}

    /** Arrête la diffusion BLE 5 Extended Advertising en cours (no-op par défaut). */
    suspend fun stopExtendedAdvertising() {}

    fun close()
}

/**
 * Audit fix 1 — the scan is unavailable for a *state* reason the app cannot
 * fix by retrying fast (missing/revoked permissions, Bluetooth off, location
 * services off on API ≤ 30…). [BleTransport.inbound] implementations map
 * platform-specific failures (Kable `UnmetRequirementException`) to this, so
 * the engine's supervision loop retries on a fixed calm interval and the
 * reason becomes visible in the status/diagnostics instead of dying silently.
 */
class ScanUnavailableException(message: String) : Exception(message)