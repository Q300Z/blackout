package com.maalsi.blackout.p2p

import com.maalsi.blackout.data.InMemoryAlertStore
import com.maalsi.blackout.data.ReceivedAlert
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Tests d'intégration du moteur hybride BLE + Wi-Fi Direct et des optimisations BLE.
 */
class GossipEngineHybridTest {

    /**
     * Faux [EnvelopeTransport] en mémoire pour simuler les échanges Wi-Fi Direct.
     */
    private class FakeWifiTransport(
        var sendResult: Boolean = true,
    ) : EnvelopeTransport {
        override val kind: TransportKind = TransportKind.WIFI_DIRECT

        private val _health = MutableStateFlow(WifiDirectHealth(enabled = true, available = true))
        override val health: StateFlow<WifiDirectHealth> = _health.asStateFlow()

        private val inboundChannel = Channel<InboundEnvelope>(capacity = 64)

        val sentEnvelopes = mutableListOf<ByteArray>()
        val sentExcludeSourceIds = mutableListOf<String?>()
        val receivedInvites = mutableListOf<WifiInvite>()
        var closed = false
            private set

        override fun inbound(): Flow<InboundEnvelope> = inboundChannel.receiveAsFlow()

        override suspend fun send(envelope: ByteArray, excludeSourceId: String?): Boolean {
            sentEnvelopes += envelope.copyOf()
            sentExcludeSourceIds += excludeSourceId
            return sendResult
        }

        override fun onWifiInviteReceived(invite: WifiInvite) {
            receivedInvites += invite
        }

        override fun close() {
            closed = true
        }

        fun emitInbound(sourceId: String, envelope: ByteArray, rssi: Int? = -42) {
            check(inboundChannel.trySend(InboundEnvelope(sourceId, envelope, TransportKind.WIFI_DIRECT, rssi)).isSuccess)
        }
    }

    private var nowSec = 1_765_000_000L
    private var nowMillis = 0L

    private fun signedPayload(alertId: Long = 101L): AlertV2 = AlertCrypto.signV2(
        DemoSigningKeys.MAALSI_DEMO_SEED,
        AlertV2(
            alertId = alertId,
            issuedAt = nowSec - 10,
            ttlSec = 21_600,
            severity = 2,
            category = 1,
            langId = 1,
            textRef = 1,
            revision = 0,
            durationMin = null,
            text = null,
            signature = ByteArray(AlertV2.SIGNATURE_SIZE),
        ),
    )

    private fun signedAlertEnvelope(hops: Int = 0, alertId: Long = 101L): ByteArray =
        EnvelopeV2.wrap(EnvelopeV2.TYPE_ALERT, hops, AlertV2Codec.encode(signedPayload(alertId)))

    private suspend fun TestScope.settle() {
        advanceTimeBy(40_000)
    }

    @Test
    fun wifiDirectAlertDeduplicatesSubsequentBleDelivery() = runTest {
        val ble = FakeTransport()
        val wifi = FakeWifiTransport()
        val store = InMemoryAlertStore()
        val received = mutableListOf<ReceivedAlert>()

        val engine = GossipEngine(
            transport = ble,
            store = store,
            verifier = DemoSigningKeys.PINNED_V2_VERIFIER,
            nowSeconds = { nowSec },
            nowMs = { nowMillis },
            onAlert = { received += it },
            localDevice = { LocalDevice(name = "HYBRID-SELF") },
            config = GossipConfig(presenceIntervalMs = 3_600_000),
            wifiTransport = wifi,
        )
        engine.start(backgroundScope)

        val alertEnv = signedAlertEnvelope(hops = 0, alertId = 505L)
        wifi.emitInbound("WIFI-PEER", alertEnv)
        advanceTimeBy(500)

        // Arrivée ultérieure du même paquet par BLE : déduplication silencieuse attendue.
        ble.emitEnvelope(alertEnv, "BLE-PEER")
        settle()

        assertEquals(1, store.inbox().size)
        assertEquals(1, received.size)
        assertEquals(505L, received[0].alertId)

        engine.stop()
    }

    @Test
    fun queueWorkerSendsOverWifiImmediatelyAndKeepsBleFallback() = runTest {
        val ble = FakeTransport()
        val wifi = FakeWifiTransport(sendResult = true)
        val store = InMemoryAlertStore()

        val engine = GossipEngine(
            transport = ble,
            store = store,
            verifier = DemoSigningKeys.PINNED_V2_VERIFIER,
            nowSeconds = { nowSec },
            nowMs = { nowMillis },
            onAlert = {},
            localDevice = { LocalDevice(name = "HYBRID-SELF") },
            config = GossipConfig(presenceIntervalMs = 3_600_000, senderBroadcastMs = 2_000L),
            wifiTransport = wifi,
        )
        engine.start(backgroundScope)

        val body = AlertV2Codec.encode(signedPayload(alertId = 777L))
        engine.publishSignedAlert(body, label = "test alert", durationMs = 2_000L)
        advanceTimeBy(5_000L)

        assertEquals(1, wifi.sentEnvelopes.size)
        assertTrue(ble.sentChunks.isNotEmpty(), "le fallback BLE doit toujours être diffusé")
        val item = engine.queue.items.value.first()
        assertEquals(TransmissionState.DONE, item.state)

        engine.stop()
    }

    @Test
    fun wifiInviteReceivedOverBleIsForwardedToWifiTransportAndNeverRelayed() = runTest {
        val ble = FakeTransport()
        val wifi = FakeWifiTransport()
        val store = InMemoryAlertStore()

        val engine = GossipEngine(
            transport = ble,
            store = store,
            verifier = DemoSigningKeys.PINNED_V2_VERIFIER,
            nowSeconds = { nowSec },
            nowMs = { nowMillis },
            onAlert = {},
            localDevice = { LocalDevice(name = "HYBRID-SELF") },
            config = GossipConfig(presenceIntervalMs = 3_600_000),
            wifiTransport = wifi,
        )
        engine.start(backgroundScope)

        val invite = WifiInvite(
            goFingerprint = "A1B2C3D4",
            port = 8988,
            ssid = "DIRECT-ab-BLACKOUT",
            passphrase = "secretpass",
        )
        val inviteEnv = EnvelopeV2.wrap(EnvelopeV2.TYPE_WIFI_INVITE, hops = 0, WifiInvite.encode(invite))
        ble.emitEnvelope(inviteEnv, "GO-PEER")
        settle()

        assertEquals(listOf(invite), wifi.receivedInvites)
        assertEquals(0, engine.relayCount)
        assertTrue(ble.sentChunks.isEmpty(), "TYPE_WIFI_INVITE ne doit jamais être relayé")

        engine.stop()
    }

    @Test
    fun deferredPresenceIsSentImmediatelyWhenQueueDrains() = runTest {
        val ble = FakeTransport()
        val store = InMemoryAlertStore()

        val engine = GossipEngine(
            transport = ble,
            store = store,
            verifier = DemoSigningKeys.PINNED_V2_VERIFIER,
            nowSeconds = { nowSec },
            nowMs = { nowMillis },
            onAlert = {},
            localDevice = { LocalDevice(name = "DEFER-SELF") },
            config = GossipConfig(
                initialPresenceDelayMs = 2_000L,
                presenceIntervalMs = 30_000L,
                presenceBroadcastMs = 600L,
            ),
        )
        engine.start(backgroundScope)

        // Occuper la queue avant le premier beat PRESENCE (t = 2 000 ms).
        advanceTimeBy(500L)
        val body = AlertV2Codec.encode(signedPayload(alertId = 888L))
        engine.publishSignedAlert(body, label = "busy job", durationMs = 4_000L)

        // À t = 2 000 ms le beat PRESENCE est différé ; à t = 6 500 ms le job est terminé
        // et le rattrapage PRESENCE doit déjà avoir eu lieu (bien avant 32 000 ms).
        advanceTimeBy(6_000L)

        val asm = FragmentAssembler(10_000L) { 0L }
        val envelopes = mutableListOf<EnvelopeV2Body>()
        for (chunk in ble.sentChunks) {
            val rawEnv = asm.offer("SELF", chunk) ?: continue
            EnvelopeV2.unwrap(rawEnv)?.let { envelopes += it }
        }
        assertTrue(
            envelopes.any { it.type == EnvelopeV2.TYPE_PRESENCE },
            "une annonce PRESENCE différée doit être émise dès que la file redevient libre",
        )

        engine.stop()
    }

    @Test
    fun relayPassesExcludeSourceIdToWifiTransport() = runTest {
        val ble = FakeTransport()
        val wifi = FakeWifiTransport(sendResult = true)
        val store = InMemoryAlertStore()

        val engine = GossipEngine(
            transport = ble,
            store = store,
            verifier = DemoSigningKeys.PINNED_V2_VERIFIER,
            nowSeconds = { nowSec },
            nowMs = { nowMillis },
            onAlert = {},
            localDevice = { LocalDevice(name = "RELAY-SELF") },
            config = GossipConfig(presenceIntervalMs = 3_600_000, relayBroadcastMs = 1_000L),
            wifiTransport = wifi,
        )
        engine.start(backgroundScope)

        val alertEnv = signedAlertEnvelope(hops = 0, alertId = 909L)
        ble.emitEnvelope(alertEnv, "BLE-SOURCE")
        settle()

        assertEquals(1, wifi.sentEnvelopes.size)
        assertEquals(listOf<String?>("BLE-SOURCE"), wifi.sentExcludeSourceIds)

        engine.stop()
    }

    @Test
    fun stopExtendedAdvertisingIsCalledAtEndOfBroadcast() = runTest {
        val ble = FakeTransport()
        val store = InMemoryAlertStore()

        val engine = GossipEngine(
            transport = ble,
            store = store,
            verifier = DemoSigningKeys.PINNED_V2_VERIFIER,
            nowSeconds = { nowSec },
            nowMs = { nowMillis },
            onAlert = {},
            localDevice = { LocalDevice(name = "EXT-STOP-SELF") },
            config = GossipConfig(presenceIntervalMs = 3_600_000, senderBroadcastMs = 1_000L),
        )
        engine.start(backgroundScope)

        val body = AlertV2Codec.encode(signedPayload(alertId = 910L))
        engine.publishSignedAlert(body, label = "ext stop test", durationMs = 1_000L)
        advanceTimeBy(3_000L)

        assertTrue(ble.extendedStops > 0, "stopExtendedAdvertising() doit être appelé en fin de broadcast")

        engine.stop()
    }

    @Test
    fun pruneExpiredRemovesStalePeersEvenWithoutWifiTransport() = runTest {
        val ble = FakeTransport()
        val store = InMemoryAlertStore()

        val engine = GossipEngine(
            transport = ble,
            store = store,
            verifier = DemoSigningKeys.PINNED_V2_VERIFIER,
            nowSeconds = { nowSec },
            nowMs = { nowMillis },
            onAlert = {},
            localDevice = { LocalDevice(name = "PRUNE-SELF") },
            config = GossipConfig(presenceIntervalMs = 3_600_000, assemblyTimeoutMs = 10_000L),
            wifiTransport = null,
        )
        engine.start(backgroundScope)

        nowMillis = 0L
        engine.registry.touchFromScan("STALE-PEER", -55)
        assertEquals(1, engine.registry.size())

        // Dépasse le TTL par défaut (90_000 ms) et laisse le ticker de 5 s s'exécuter.
        nowMillis = 95_000L
        advanceTimeBy(6_000L)

        assertEquals(0, engine.registry.size())

        engine.stop()
    }
}
