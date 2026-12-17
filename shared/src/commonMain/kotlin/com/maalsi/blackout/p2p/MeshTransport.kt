package com.maalsi.blackout.p2p

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/**
 * Type de transport réseau utilisé pour acheminer une enveloppe mesh.
 */
enum class TransportKind {
    BLE,
    WIFI_DIRECT,
}

/**
 * Enveloppe brute reçue depuis un transport mesh ([BLE] ou [WIFI_DIRECT]).
 */
data class InboundEnvelope(
    val sourceId: String,
    val envelope: ByteArray,
    val transport: TransportKind,
    val rssi: Int? = null,
) {
    override fun equals(other: Any?): Boolean =
        this === other || (
            other is InboundEnvelope &&
                sourceId == other.sourceId &&
                envelope.contentEquals(other.envelope) &&
                transport == other.transport &&
                rssi == other.rssi
            )

    override fun hashCode(): Int {
        var result = sourceId.hashCode()
        result = 31 * result + envelope.contentHashCode()
        result = 31 * result + transport.hashCode()
        result = 31 * result + (rssi ?: 0)
        return result
    }
}

/**
 * État de santé observable du transport Wi-Fi Direct (diagnostic et UI).
 */
data class WifiDirectHealth(
    val enabled: Boolean = false,
    val available: Boolean = false,
    val role: String = "Idle",
    val state: String = "Inactive",
    val connectedPeers: Int = 0,
    val envelopesReceived: Long = 0L,
    val envelopesSent: Long = 0L,
    val lastError: String? = null,
)

/**
 * Abstraction commune d'un transport d'enveloppes mesh complètes (ex. Wi-Fi Direct).
 *
 * Contrairement à [BleTransport] qui manipule des fragments de publicités BLE,
 * [EnvelopeTransport] échange des enveloppes entières déjà cadrées.
 */
interface EnvelopeTransport {
    /** Nature du transport implémenté. */
    val kind: TransportKind

    /** État de santé courant exposé aux couches supérieures. */
    val health: StateFlow<WifiDirectHealth>

    /** Flux des enveloppes entrantes décodées depuis ce transport. */
    fun inbound(): Flow<InboundEnvelope>

    /**
     * Diffuse une enveloppe sérialisée vers les pairs connectés.
     *
     * @param envelope Octets complets de l'enveloppe mesh.
     * @param excludeSourceId Identifiant optionnel du pair émetteur à exclure (anti-écho).
     * @return `true` si l'envoi a été accepté par au moins un canal, `false` sinon.
     */
    suspend fun send(envelope: ByteArray, excludeSourceId: String? = null): Boolean

    /**
     * Indice de présence issu du registre des pairs BLE pour piloter l'élection GO.
     */
    fun onPeerPresenceHint(
        peers: List<PeerRegistry.Entry>,
        selfFingerprint: String?,
        selfIsAdmin: Boolean,
    ) {}

    /**
     * Notification d'une invitation Wi-Fi Direct reçue via le canal de signalisation BLE.
     */
    fun onWifiInviteReceived(invite: WifiInvite) {}

    /** Libère les ressources et ferme les sockets/groupes actifs. */
    fun close()
}
