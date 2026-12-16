package com.maalsi.blackout.p2p

import android.content.Context
import java.io.File

/**
 * Per-device Ed25519 identity, generated on FIRST LAUNCH (contract item: "clé
 * de dev générée au premier lancement"). Stored in app-private storage
 * (filesDir, not world-readable).
 *
 * Purpose in P2: device identity shown on the Mesh screen and used as the
 * stable peer label in logs. P3 can reuse it to sign user-to-user content.
 * Alert TRUST, by contrast, anchors exclusively on [PinnedKeys.MAALSI_PUBLIC_KEY].
 */
class DeviceIdentity private constructor(context: Context) {

    /** Raw 32-byte public key of this device (first-launch generated). */
    val publicKey: ByteArray

    val publicKeyHex: String
        get() = PinnedKeys.bytesToHex(publicKey)

    init {
        val file = File(context.filesDir, "device_identity.key")
        val seed = if (file.exists()) {
            PinnedKeys.hexToBytes(file.readText().trim())
        } else {
            AlertCrypto.generateSeed().also { file.writeText(PinnedKeys.bytesToHex(it)) }
        }
        publicKey = AlertCrypto.publicKeyFromSeed(seed)
    }

    companion object {
        @Volatile
        private var instance: DeviceIdentity? = null

        fun get(context: Context): DeviceIdentity =
            instance ?: synchronized(this) {
                instance ?: DeviceIdentity(context.applicationContext).also { instance = it }
            }
    }
}