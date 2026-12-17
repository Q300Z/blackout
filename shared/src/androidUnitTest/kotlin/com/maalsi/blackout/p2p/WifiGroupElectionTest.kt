package com.maalsi.blackout.p2p

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Tests unitaires de l'élection déterministe du Group Owner ([WifiGroupElection]). */
class WifiGroupElectionTest {

    @Test
    fun aucunPairRetourneNull() {
        val self = Candidate(fingerprint = "ffffffff", isAdmin = true)
        assertNull(WifiGroupElection.electGroupOwner(self, emptyList()))
    }

    @Test
    fun adminPrimeSurUtilisateurStandard() {
        val selfUser = Candidate(fingerprint = "ffffffff", isAdmin = false)
        val peerAdmin = Candidate(fingerprint = "00000001", isAdmin = true)
        val peerUser = Candidate(fingerprint = "eeeeeeee", isAdmin = false)

        val elected = WifiGroupElection.electGroupOwner(selfUser, listOf(peerUser, peerAdmin))
        assertEquals(peerAdmin, elected)
    }

    @Test
    fun tieBreakParFingerprintLexicographiqueLePlusEleve() {
        val self = Candidate(fingerprint = "a0000002", isAdmin = false)
        val lowerPeer = Candidate(fingerprint = "a0000001", isAdmin = false)
        val higherPeer = Candidate(fingerprint = "b0000000", isAdmin = false)

        assertEquals(
            higherPeer,
            WifiGroupElection.electGroupOwner(self, listOf(lowerPeer, higherPeer)),
        )
        assertEquals(
            self,
            WifiGroupElection.electGroupOwner(self, listOf(lowerPeer)),
        )
    }

    @Test
    fun shouldYieldGroupOwnershipAntiSplitBrain() {
        val userSelf = Candidate(fingerprint = "ffffffff", isAdmin = false)
        val adminSelf = Candidate(fingerprint = "10000000", isAdmin = true)

        val lowFpInvite = WifiInvite(
            goFingerprint = "00000001",
            port = 40_000,
            ssid = "DIRECT-01-Mesh",
            passphrase = "password123",
        )
        val highFpInvite = WifiInvite(
            goFingerprint = "ffffffff",
            port = 40_000,
            ssid = "DIRECT-02-Mesh",
            passphrase = "password123",
        )

        // Un utilisateur cède toujours face à un admin distant, même avec un fingerprint plus petit.
        assertTrue(WifiGroupElection.shouldYieldGroupOwnership(userSelf, lowFpInvite, remoteIsAdmin = true))

        // Un admin ne cède pas face à un utilisateur distant, même avec un fingerprint plus élevé.
        assertFalse(WifiGroupElection.shouldYieldGroupOwnership(adminSelf, highFpInvite, remoteIsAdmin = false))

        // À rôle égal, le fingerprint le plus élevé l'emporte.
        assertTrue(WifiGroupElection.shouldYieldGroupOwnership(adminSelf, highFpInvite, remoteIsAdmin = true))
        assertFalse(WifiGroupElection.shouldYieldGroupOwnership(adminSelf, lowFpInvite, remoteIsAdmin = true))

        // Même fingerprint et même rôle -> ne cède pas.
        val sameFpInvite = lowFpInvite.copy(goFingerprint = adminSelf.fingerprint)
        assertFalse(WifiGroupElection.shouldYieldGroupOwnership(adminSelf, sameFpInvite, remoteIsAdmin = true))

        // Utilisation de remoteInvite.isAdmin par défaut.
        val remoteAdminInvite = lowFpInvite.copy(isAdmin = true)
        assertTrue(WifiGroupElection.shouldYieldGroupOwnership(userSelf, remoteAdminInvite))
        assertFalse(WifiGroupElection.shouldYieldGroupOwnership(adminSelf, remoteAdminInvite))
    }

    @Test
    fun isHigherPriorityCompareAdminPuisFingerprint() {
        val userLow = Candidate(fingerprint = "00000001", isAdmin = false)
        val userHigh = Candidate(fingerprint = "ffffffff", isAdmin = false)
        val adminLow = Candidate(fingerprint = "00000001", isAdmin = true)
        val adminHigh = Candidate(fingerprint = "ffffffff", isAdmin = true)

        assertTrue(WifiGroupElection.isHigherPriority(adminLow, userHigh))
        assertFalse(WifiGroupElection.isHigherPriority(userHigh, adminLow))
        assertTrue(WifiGroupElection.isHigherPriority(userHigh, userLow))
        assertTrue(WifiGroupElection.isHigherPriority(adminHigh, adminLow))
        assertFalse(WifiGroupElection.isHigherPriority(adminLow, adminLow))
    }

    @Test
    fun shouldTearDownIdleGoRespecteLeTimeout() {
        // Des clients connectés empêchent la dissolution.
        assertFalse(
            WifiGroupElection.shouldTearDownIdleGo(
                connectedPeers = 1,
                idleSinceMs = 0L,
                nowMs = 200_000L,
            ),
        )

        // Pas encore marqué inactif -> false.
        assertFalse(
            WifiGroupElection.shouldTearDownIdleGo(
                connectedPeers = 0,
                idleSinceMs = null,
                nowMs = 200_000L,
            ),
        )

        // Juste avant le timeout par défaut (180 000 ms) -> false.
        assertFalse(
            WifiGroupElection.shouldTearDownIdleGo(
                connectedPeers = 0,
                idleSinceMs = 1_000L,
                nowMs = 180_999L,
            ),
        )

        // Exactement au timeout -> true.
        assertTrue(
            WifiGroupElection.shouldTearDownIdleGo(
                connectedPeers = 0,
                idleSinceMs = 1_000L,
                nowMs = 181_000L,
            ),
        )
    }
}
