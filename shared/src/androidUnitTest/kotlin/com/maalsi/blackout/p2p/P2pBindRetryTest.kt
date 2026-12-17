package com.maalsi.blackout.p2p

import kotlinx.coroutines.test.runTest
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Audit 2026-12 — politique de retry du bind côté Group Owner sur
 * EADDRNOTAVAIL ([P2pBindRetry]).
 *
 * Le bug corrigé : le GO bindait son ServerSocket en un seul essai ; la
 * confirmation de groupe peut arriver avant que p2p0 ait son adresse
 * 192.168.49.1 → IOException « Cannot assign requested address » → groupe
 * détruit et rôle IDLE au lieu d'un simple retry (observé sur le terrain,
 * résolu ~3 s plus tard). Le client retryait déjà son adresse via
 * P2P_ADDR_RETRY_DELAYS_MS ; le GO applique la même politique.
 */
class P2pBindRetryTest {

    private val delays = longArrayOf(300L, 500L, 800L)

    // ---- isRetryableAddressError ----

    @Test
    fun `recognizes EADDRNOTAVAIL errno marker`() {
        assertTrue(P2pBindRetry.isRetryableAddressError(IOException("bind failed: EADDRNOTAVAIL (99)")))
        // Insensible à la casse (message varies according to kernel/OEM).
        assertTrue(P2pBindRetry.isRetryableAddressError(IOException("Eaddrnotavail")))
    }

    @Test
    fun `recognizes strerror form of the same errno`() {
        assertTrue(
            P2pBindRetry.isRetryableAddressError(
                IOException("bind: Cannot assign requested address"),
            ),
        )
        assertTrue(
            P2pBindRetry.isRetryableAddressError(
                IOException("java.net.BindException: Cannot assign requested address"),
            ),
        )
    }

    @Test
    fun `does not retry other IO errors or missing message`() {
        assertFalse(P2pBindRetry.isRetryableAddressError(IOException("Connection reset by peer")))
        assertFalse(P2pBindRetry.isRetryableAddressError(IOException("Address already in use")))
        assertFalse(P2pBindRetry.isRetryableAddressError(IOException())) // message == null
    }

    // ---- retryOnAddressError ----

    @Test
    fun `succeeds on first attempt without any delay`() = runTest {
        val delays = mutableListOf<Long>()
        val result = P2pBindRetry.retryOnAddressError(
            delaysMs = this@P2pBindRetryTest.delays,
            delayFn = { delays += it },
        ) { "ok" }
        assertEquals("ok", result)
        assertTrue(delays.isEmpty())
    }

    @Test
    fun `retries with the exact schedule until success`() = runTest {
        val delays = mutableListOf<Long>()
        val attempts = mutableListOf<Int>()
        var calls = 0
        val result = P2pBindRetry.retryOnAddressError(
            delaysMs = this@P2pBindRetryTest.delays,
            delayFn = { delays += it },
            onRetry = { attempt, _, _ -> attempts += attempt },
        ) {
            calls++
            if (calls < 3) throw IOException("EADDRNOTAVAIL")
            "bound"
        }
        assertEquals("bound", result)
        assertEquals(3, calls)
        // Le schedule est consommé dans l'ordre, un délai par retry.
        assertEquals(listOf(300L, 500L), delays)
        assertEquals(listOf(1, 2), attempts)
    }

    @Test
    fun `rethrows non-retryable IOException immediately`() = runTest {
        val delays = mutableListOf<Long>()
        var calls = 0
        val error = assertFailsWith<IOException> {
            P2pBindRetry.retryOnAddressError(
                delaysMs = this@P2pBindRetryTest.delays,
                delayFn = { delays += it },
            ) {
                calls++
                throw IOException("Connection reset by peer")
            }
        }
        assertEquals("Connection reset by peer", error.message)
        assertEquals(1, calls)
        assertTrue(delays.isEmpty())
    }

    @Test
    fun `rethrows the last error once the schedule is exhausted`() = runTest {
        val delays = mutableListOf<Long>()
        var calls = 0
        val error = assertFailsWith<IOException> {
            P2pBindRetry.retryOnAddressError(
                delaysMs = this@P2pBindRetryTest.delays,
                delayFn = { delays += it },
            ) {
                calls++
                throw IOException("EADDRNOTAVAIL")
            }
        }
        assertEquals("EADDRNOTAVAIL", error.message)
        // Essai initial + retries bornés par la taille du schedule : pas de boucle infinie.
        assertEquals(this@P2pBindRetryTest.delays.size + 1, calls)
        assertEquals(this@P2pBindRetryTest.delays.toList(), delays)
    }

    @Test
    fun `works with the real production schedule`() = runTest {
        // Le schedule réellement utilisé côté GO (P2P_ADDR_RETRY_DELAYS_MS).
        val productionDelays = longArrayOf(300L, 500L, 800L, 1_000L, 1_000L)
        val delays = mutableListOf<Long>()
        var calls = 0
        val result = P2pBindRetry.retryOnAddressError(
            delaysMs = productionDelays,
            delayFn = { delays += it },
        ) {
            calls++
            if (calls <= productionDelays.size) throw IOException("bind: Cannot assign requested address")
            "bound after ${productionDelays.size} retries"
        }
        assertEquals("bound after ${productionDelays.size} retries", result)
        assertEquals(productionDelays.toList(), delays)
    }

    @Test
    fun `preserves the exception subtype for callers`() = runTest {
        // L'appelant GO distingue les BindException (retry) des autres IOException
        // via le message ; le sous-type doit donc survivre tel quel.
        val error = assertFailsWith<java.net.BindException> {
            P2pBindRetry.retryOnAddressError(
                delaysMs = longArrayOf(0L),
                delayFn = {},
            ) {
                throw java.net.BindException("Cannot assign requested address")
            }
        }
        assertTrue(error.message!!.contains("Cannot assign requested address"))
    }
}