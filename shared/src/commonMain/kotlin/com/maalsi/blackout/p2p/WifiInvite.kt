package com.maalsi.blackout.p2p

/**
 * Invitation de connexion à un groupe Wi-Fi Direct annoncée par un Group Owner (GO).
 *
 * Contient l'empreinte du GO, le port TCP d'écoute, le SSID (`DIRECT-...`) et la
 * phrase secrète WPA2 nécessaires aux clients pour rejoindre le groupe.
 */
data class WifiInvite(
    val goFingerprint: String,
    val port: Int,
    val ssid: String,
    val passphrase: String,
    val isAdmin: Boolean = false,
) {
    /** Masque la phrase secrète WPA2 dans la représentation textuelle pour éviter toute fuite dans les logs. */
    override fun toString(): String =
        "WifiInvite(goFingerprint=$goFingerprint, port=$port, ssid=$ssid, isAdmin=$isAdmin, passphrase=***)"

    companion object {
        /** Version v1 du format binaire d'invitation (sans champ `isAdmin`). */
        const val VERSION_V1: Byte = 0x01

        /** Version v2 du format binaire d'invitation (avec octet `flags`). */
        const val VERSION_V2: Byte = 0x02

        /** Version courante du format binaire d'invitation. */
        const val VERSION: Byte = VERSION_V2

        /** Encode [invite] au format binaire compact. */
        fun encode(invite: WifiInvite): ByteArray = WifiInviteCodec.encode(invite)

        /** Décode une invitation binaire, ou retourne `null` si la trame est invalide. */
        fun decode(bytes: ByteArray): WifiInvite? = WifiInviteCodec.decode(bytes)
    }
}

/**
 * Codec binaire pour [WifiInvite].
 *
 * Layout v2 :
 * `[version=0x02][flags u8 (bit 0 = isAdmin)][port u16 BE][fpLen u8][goFingerprint UTF-8][ssidLen u8][ssid UTF-8][passLen u8][pass UTF-8]`
 *
 * Layout v1 (rétro-compatible en lecture, `isAdmin = false`) :
 * `[version=0x01][port u16 BE][fpLen u8][goFingerprint UTF-8][ssidLen u8][ssid UTF-8][passLen u8][pass UTF-8]`
 */
object WifiInviteCodec {

    /** Version v1 du format d'invitation. */
    const val VERSION_V1: Byte = 0x01

    /** Version v2 du format d'invitation. */
    const val VERSION_V2: Byte = 0x02

    /** Version courante du format d'invitation. */
    const val VERSION: Byte = VERSION_V2

    /** Masque du bit 0 de l'octet `flags` indiquant le statut administrateur. */
    private const val FLAG_IS_ADMIN: Int = 0x01

    /** Taille minimale v1 : version(1) + port(2) + fpLen(1) + ssidLen(1) + passLen(1). */
    private const val MIN_ENCODED_SIZE_V1: Int = 6

    /** Taille minimale v2 : version(1) + flags(1) + port(2) + fpLen(1) + ssidLen(1) + passLen(1). */
    private const val MIN_ENCODED_SIZE_V2: Int = 7

    /** Taille maximale d'un SSID Wi-Fi en octets UTF-8 (norme IEEE 802.11). */
    private const val MAX_SSID_BYTES: Int = 32

    private val FINGERPRINT_REGEX = Regex("^[0-9a-fA-F]{1,16}$")
    private val SSID_PREFIX_REGEX = Regex("^DIRECT-[A-Za-z0-9]{2}.*")

    /**
     * Valide les contraintes métier et de protocole d'une invitation.
     *
     * @return Un message d'erreur explicite si invalide, ou `null` si tous les champs sont valides.
     */
    private fun validateFields(
        goFingerprint: String,
        port: Int,
        ssid: String,
        passphrase: String,
    ): String? {
        if (port !in 1..65_535) {
            return "port invalide : $port (attendu 1..65535)"
        }
        if (!FINGERPRINT_REGEX.matches(goFingerprint)) {
            return "goFingerprint invalide : attendu 1..16 caractères hexadécimaux"
        }
        if (!isPrintableAscii(ssid) || !SSID_PREFIX_REGEX.matches(ssid)) {
            return "le SSID Wi-Fi Direct doit être en ASCII imprimable et commencer par 'DIRECT-xx' (2 alphanumériques)"
        }
        if (ssid.encodeToByteArray().size > MAX_SSID_BYTES) {
            return "le SSID dépasse $MAX_SSID_BYTES octets UTF-8"
        }
        if (passphrase.length !in 8..63 || !isPrintableAscii(passphrase)) {
            return "passphrase invalide : attendu 8..63 caractères ASCII imprimables"
        }
        return null
    }

    private fun isPrintableAscii(value: String): Boolean =
        value.all { it.code in 0x20..0x7E }

    /**
     * Sérialise [invite] au format v2 en validant strictement ses champs.
     *
     * @throws IllegalArgumentException si un champ ne respecte pas les contraintes du protocole.
     */
    fun encode(invite: WifiInvite): ByteArray {
        val error = validateFields(
            goFingerprint = invite.goFingerprint,
            port = invite.port,
            ssid = invite.ssid,
            passphrase = invite.passphrase,
        )
        require(error == null) { error!! }

        val fpBytes = invite.goFingerprint.encodeToByteArray()
        val ssidBytes = invite.ssid.encodeToByteArray()
        val passBytes = invite.passphrase.encodeToByteArray()

        val out = ByteArray(MIN_ENCODED_SIZE_V2 + fpBytes.size + ssidBytes.size + passBytes.size)
        var offset = 0
        out[offset++] = VERSION_V2
        out[offset++] = if (invite.isAdmin) FLAG_IS_ADMIN.toByte() else 0x00
        out[offset++] = (invite.port ushr 8).toByte()
        out[offset++] = invite.port.toByte()
        out[offset++] = fpBytes.size.toByte()
        fpBytes.copyInto(out, destinationOffset = offset)
        offset += fpBytes.size
        out[offset++] = ssidBytes.size.toByte()
        ssidBytes.copyInto(out, destinationOffset = offset)
        offset += ssidBytes.size
        out[offset++] = passBytes.size.toByte()
        passBytes.copyInto(out, destinationOffset = offset)
        return out
    }

    /**
     * Décode [bytes] en [WifiInvite] (v1 ou v2), ou retourne `null` en cas de troncature,
     * de version inconnue, de longueur incohérente ou de contrainte métier violée.
     */
    fun decode(bytes: ByteArray): WifiInvite? {
        if (bytes.size < MIN_ENCODED_SIZE_V1) return null
        var offset = 0

        val version = bytes[offset++]
        val isAdmin = when (version) {
            VERSION_V1 -> false
            VERSION_V2 -> {
                if (bytes.size < MIN_ENCODED_SIZE_V2) return null
                val flags = bytes[offset++].toInt() and 0xFF
                (flags and FLAG_IS_ADMIN) != 0
            }
            else -> return null
        }

        val port = ((bytes[offset++].toInt() and 0xFF) shl 8) or
            (bytes[offset++].toInt() and 0xFF)

        val fpLen = bytes[offset++].toInt() and 0xFF
        if (fpLen == 0 || offset + fpLen + 2 > bytes.size) return null
        val goFingerprint = decodeUtf8OrNull(bytes, offset, offset + fpLen) ?: return null
        offset += fpLen

        val ssidLen = bytes[offset++].toInt() and 0xFF
        if (ssidLen == 0 || offset + ssidLen + 1 > bytes.size) return null
        val ssid = decodeUtf8OrNull(bytes, offset, offset + ssidLen) ?: return null
        offset += ssidLen

        val passLen = bytes[offset++].toInt() and 0xFF
        if (passLen == 0 || offset + passLen != bytes.size) return null
        val passphrase = decodeUtf8OrNull(bytes, offset, offset + passLen) ?: return null

        if (validateFields(goFingerprint, port, ssid, passphrase) != null) {
            return null
        }

        return WifiInvite(
            goFingerprint = goFingerprint,
            port = port,
            ssid = ssid,
            passphrase = passphrase,
            isAdmin = isAdmin,
        )
    }

    private fun decodeUtf8OrNull(bytes: ByteArray, start: Int, end: Int): String? =
        try {
            bytes.decodeToString(startIndex = start, endIndex = end, throwOnInvalidSequence = true)
        } catch (_: Exception) {
            null
        }
}
