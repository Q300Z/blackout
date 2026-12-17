package com.maalsi.blackout.app.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.maalsi.blackout.p2p.x25519Fingerprint
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

private val Context.peerKeyDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "blackout_peerkeys",
)

/**
 * F5 fix — TOFU (trust-on-first-use) pin store.
 *
 * Security fix #1 upgraded PRESENCE to a signed v2 format, but TOFU stays the
 * detection layer: the first X25519 public key seen for a BLE deviceId is
 * PINNED here (legacy line format), and — since security fix #1 — the first
 * Ed25519 signing key is pinned per deviceId as well (separate line store).
 * If a deviceId later advertises a DIFFERENT key, it is a key-substitution
 * attempt (or an RPA collision — see limits) and is reported via
 * [checkPeer] → [securityAlerts] (UI badge) and the MeshService log.
 *
 * Pin format (readable, one line per device):
 *
 * ```
 * <deviceId>|<x25519Fingerprint>
 * ```
 *
 * Limits (honest scope, demo trust model):
 * - BLE RPAs rotate, so the deviceId↔key binding only covers the pin's
 *   lifetime window; a fully rotated device simply gets pinned as new.
 * - The fingerprint is derived FROM the key, so this detects a device
 *   identity swap, NOT a forged key presented under a stolen fingerprint.
 *   Only signed PRESENCE (v3) closes that gap.
 * - A mismatch does NOT auto-trust-update: the pin is kept and every
 *   mismatching report is logged, so the substitution stays visible.
 */
/**
 * Security fix #1/#3: a TOFU mismatch surfaced to the UI. [keyType] tells
 * which half of the peer identity changed ("X25519" or "Ed25519"); the peer
 * rows (MeshScreen, NewConversation) render a discreet ⚠ "Key changed"
 * badge from [PeerKeyStore.securityAlerts].
 */
data class PeerKeyAlert(
    val deviceId: String,
    val keyType: String,
)

object PeerKeyStore {

    private val KEY_PINS = stringPreferencesKey("pins")

    /** Security fix #1: Ed25519 pins, same line format as [KEY_PINS]. */
    private val KEY_ED_PINS = stringPreferencesKey("ed_pins")

    /**
     * Security fix #3: live TOFU alerts (deviceId → alert), fed by the
     * registry poll in [com.maalsi.blackout.app.mesh.MeshService] and
     * consumed by the peer-row badges. In-memory on purpose: the badge is a
     * session-level signal, the durable pin itself lives in DataStore.
     */
    private val _securityAlerts = MutableStateFlow<Map<String, PeerKeyAlert>>(emptyMap())
    val securityAlerts: StateFlow<Map<String, PeerKeyAlert>> = _securityAlerts.asStateFlow()

    /** Reactive map deviceId → pinned fingerprint (for diagnostics screens). */
    fun pinsFlow(context: Context): Flow<Map<String, String>> =
        context.peerKeyDataStore.data.map { prefs ->
            prefs[KEY_PINS].orEmpty().lines()
                .filter { it.contains('|') }
                .mapNotNull { line ->
                    val (id, fp) = line.split('|', limit = 2)
                    if (id.isNotBlank() && fp.isNotBlank()) id to fp else null
                }
                .toMap()
        }

    /**
     * Security fix #1: TOFU check for one PRESENCE report, now covering BOTH
     * identity halves — X25519 (private messaging, fingerprinted) and
     * Ed25519 (v2 signed presence, pinned per deviceId). Returns which half
     * (if any) mismatches its pin. First use pins; a later swap never
     * auto-updates the pin — the substitution stays visible ([securityAlerts]
     * + MeshService SECURITY log).
     *
     * [ed25519Pub] is null for legacy/unsigned peers: only the X25519 half
     * is then checked, as before. Called from the registry poll in
     * [com.maalsi.blackout.app.mesh.MeshService].
     */
    suspend fun checkPeer(
        context: Context,
        deviceId: String,
        x25519Pub: ByteArray?,
        ed25519Pub: ByteArray?,
    ): PeerKeyAlert? {
        if (deviceId.isBlank()) return null
        var alert: PeerKeyAlert? = null
        if (x25519Pub != null) {
            // NB: X25519 pins keep the legacy x25519Fingerprint format so
            // pins written by older builds still match after upgrade.
            if (!tofuCheck(context, KEY_PINS, deviceId, x25519Fingerprint(x25519Pub))) {
                alert = PeerKeyAlert(deviceId, "X25519")
            }
        }
        if (ed25519Pub != null) {
            if (!tofuCheck(context, KEY_ED_PINS, deviceId, ed25519Pub.hex())) {
                alert = PeerKeyAlert(deviceId, "Ed25519")
            }
        }
        // Surface the FIRST mismatching half to the UI (badge stays up until
        // the service restarts; a durable log line lives in MeshService).
        if (alert != null) _securityAlerts.update { it + (alert.deviceId to alert) }
        return alert
    }

    /**
     * Backwards-compatible wrapper (legacy records only): true when the
     * X25519 key matches the pin or was just pinned.
     */
    suspend fun verifyPeer(context: Context, deviceId: String, x25519Pub: ByteArray): Boolean =
        checkPeer(context, deviceId, x25519Pub, ed25519Pub = null) == null

    /** Pin-or-check one (deviceId → hex) pair inside [key]; false = substitution. */
    private suspend fun tofuCheck(
        context: Context,
        key: Preferences.Key<String>,
        deviceId: String,
        valueHex: String,
    ): Boolean {
        var matches = true
        context.peerKeyDataStore.edit { prefs ->
            val pins = prefs[key].orEmpty().lines()
                .filter { it.isNotBlank() && it.contains('|') }
                .toMutableList()
            val index = pins.indexOfFirst { it.substringBefore('|') == deviceId }
            if (index >= 0) {
                matches = pins[index].substringAfter('|') == valueHex
            } else {
                pins.add("$deviceId|$valueHex")
                matches = true
            }
            prefs[key] = pins.joinToString("\n")
        }
        return matches
    }

    private fun ByteArray.hex(): String = joinToString("") { "%02x".format(it) }
}