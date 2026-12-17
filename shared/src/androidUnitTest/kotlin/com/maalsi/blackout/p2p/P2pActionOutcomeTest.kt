package com.maalsi.blackout.p2p

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/**
 * Audit 2026-12 — mapping du résultat brut de `withTimeoutOrNull` vers le
 * contrat des méthodes `*Suspending` ([resolveP2pActionOutcome]).
 *
 * Genre du bug corrigé (template de l'audit) : `withTimeoutOrNull {
 * cont.resume(null) } ?: -1` transformait un onSuccess() en timeout parce que
 * `null` servait à la fois de « callback pas encore appelé » et de marqueur de
 * succès. La sentinelle [-100] ([P2P_ACTION_SUCCESS]) écarte structurellement
 * cette confusion ; ces tests verrouillent le contrat.
 */
class P2pActionOutcomeTest {

    @Test
    fun `success sentinel maps to null (success)`() {
        assertEquals(null, resolveP2pActionOutcome(P2P_ACTION_SUCCESS))
    }

    @Test
    fun `null outcome maps to -1 (platform timeout)`() {
        assertEquals(-1, resolveP2pActionOutcome(null))
    }

    @Test
    fun `WifiP2pManager failure codes pass through unchanged`() {
        // Codes d'échec négatifs documentés par WifiP2pManager.
        for (reason in listOf(-1, -2, -3, -4, -5)) {
            assertEquals(reason, resolveP2pActionOutcome(reason))
        }
    }

    @Test
    fun `arbitrary failure codes pass through unchanged`() {
        assertEquals(42, resolveP2pActionOutcome(42))
        assertEquals(1234, resolveP2pActionOutcome(1234))
    }

    @Test
    fun `success sentinel never collides with timeout or SecurityException codes`() {
        // Regression directe du bug sentinelle : -100 ne doit jamais ressembler
        // ni au timeout (-1), ni au refus SecurityException local (-2), ni aux
        // codes d'échec WifiP2pManager connus (-1 à -5).
        assertNotEquals(-1, P2P_ACTION_SUCCESS)
        assertNotEquals(-2, P2P_ACTION_SUCCESS)
        for (reason in listOf(-1, -2, -3, -4, -5)) {
            assertNotEquals(reason, P2P_ACTION_SUCCESS)
        }
    }

    @Test
    fun `success is never mapped to the timeout code`() {
        // Le bug d'origine : un onSuccess() finishait en `?: -1`.
        val outcome: Int? = P2P_ACTION_SUCCESS
        assertEquals(null, resolveP2pActionOutcome(outcome))
        assertNotEquals(-1, resolveP2pActionOutcome(outcome))
    }
}