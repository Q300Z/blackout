package com.maalsi.blackout.app.mesh

import android.content.Context
import android.util.Base64
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.maalsi.blackout.p2p.AlertCrypto
import com.maalsi.blackout.p2p.MessageCrypto
import com.maalsi.blackout.p2p.x25519Fingerprint
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.meshKeysStore: DataStore<Preferences> by preferencesDataStore(
    name = "mesh_keys",
)

/**
 * P4b per-device X25519 key pair (docs/P4B-PLAN.md §1): the stable identity
 * used for private 1-à-1 messaging. The BLE deviceId is a rotating RPA, so
 * the public key — and its [x25519Fingerprint] (first 4 SHA-256 bytes, hex) —
 * is the durable peer identity shown in conversations and the network
 * registry. Trust model: TOFU (trust on first use).
 *
 * The private key never leaves the device (DataStore `mesh_keys`, no backup
 * of interest for the demo). Generated once on first use; a corrupted store
 * entry regenerates (old conversations become undecryptable — accepted for
 * the demo).
 */
object MeshKeys {

    private val KEY_PRIV = stringPreferencesKey("x25519_priv")
    private val KEY_PUB = stringPreferencesKey("x25519_pub")

    // Security fix #1: Ed25519 signing identity for v2 signed PRESENCE
    // records — same DataStore (`mesh_keys`), generated on first use.
    private val KEY_ED_PRIV = stringPreferencesKey("ed25519_priv")
    private val KEY_ED_PUB = stringPreferencesKey("ed25519_pub")

    /** Reactive public key (null until [ensureKeyPair] ran once). */
    fun publicKeyFlow(context: Context): Flow<ByteArray?> =
        context.meshKeysStore.data.map { prefs ->
            prefs[KEY_PUB]?.let { runCatching { Base64.decode(it, Base64.NO_WRAP) }.getOrNull() }
        }

    /** Reactive fingerprint of our public key (null until the key exists). */
    fun fingerprintFlow(context: Context): Flow<String?> =
        publicKeyFlow(context).map { it?.let(::x25519Fingerprint) }

    /** Current key pair, generating + persisting on first use. */
    suspend fun ensureKeyPair(context: Context): Pair<ByteArray, ByteArray> {
        val store = context.meshKeysStore
        val privB64 = store.data.first()[KEY_PRIV]
        if (privB64 != null) {
            val priv = runCatching { Base64.decode(privB64, Base64.NO_WRAP) }.getOrNull()
            if (priv != null && priv.size == 32) {
                val pub = runCatching { MessageCrypto.publicKeyFromPrivate(priv) }.getOrNull()
                if (pub != null) return priv to pub
            }
        }
        return regenerate(context)
    }

    /**
     * Security fix #1: current Ed25519 key pair (seed, public key), generating
     * + persisting on first use. The seed signs v2 PRESENCE records; peers pin
     * the public half TOFU-style (see PeerKeyStore) and verify each signature.
     */
    suspend fun ensureEd25519KeyPair(context: Context): Pair<ByteArray, ByteArray> {
        val store = context.meshKeysStore
        val seedB64 = store.data.first()[KEY_ED_PRIV]
        if (seedB64 != null) {
            val seed = runCatching { Base64.decode(seedB64, Base64.NO_WRAP) }.getOrNull()
            if (seed != null && seed.size == 32) {
                val pub = runCatching { AlertCrypto.publicKeyFromSeed(seed) }.getOrNull()
                if (pub != null) return seed to pub
            }
        }
        val seed = AlertCrypto.generateSeed()
        val pub = AlertCrypto.publicKeyFromSeed(seed)
        store.edit { prefs ->
            prefs[KEY_ED_PRIV] = Base64.encodeToString(seed, Base64.NO_WRAP)
            prefs[KEY_ED_PUB] = Base64.encodeToString(pub, Base64.NO_WRAP)
        }
        return seed to pub
    }

    /** Our fingerprint (8 hex chars), generating the key on first call. */
    suspend fun fingerprint(context: Context): String =
        x25519Fingerprint(ensureKeyPair(context).second)

    private suspend fun regenerate(context: Context): Pair<ByteArray, ByteArray> {
        val (priv, pub) = MessageCrypto.generateKeyPair()
        context.meshKeysStore.edit { prefs ->
            prefs[KEY_PRIV] = Base64.encodeToString(priv, Base64.NO_WRAP)
            prefs[KEY_PUB] = Base64.encodeToString(pub, Base64.NO_WRAP)
        }
        return priv to pub
    }
}