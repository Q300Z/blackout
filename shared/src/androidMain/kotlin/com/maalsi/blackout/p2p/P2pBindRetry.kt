package com.maalsi.blackout.p2p

import kotlinx.coroutines.delay
import java.io.IOException

/**
 * Audit 2026-12 — retry du bind côté Group Owner sur EADDRNOTAVAIL.
 *
 * La confirmation de groupe (WIFI_P2P_CONNECTION_CHANGED_ACTION →
 * requestConnectionInfo) peut arriver avant que l'interface p2p0 n'ait reçu son
 * adresse 192.168.49.1 : le bind du ServerSocket GO échoue alors avec
 * EADDRNOTAVAIL (errno 99), observé sur le terrain puis résolu ~3 s plus tard.
 * Le client retryait déjà l'obtention de son adresse (P2P_ADDR_RETRY_DELAYS_MS) ;
 * le GO applique désormais la même politique.
 *
 * La politique est volontairement pure et injectable (délais, clock et hook de
 * log en paramètres) pour être testable sans appareil — même pattern que
 * [ScanBackoff].
 */
internal object P2pBindRetry {

    /**
     * Vrai si [error] correspond à une adresse non assignable (EADDRNOTAVAIL).
     * Le message varie selon le kernel/OEM (« EADDRNOTAVAIL », « Cannot assign
     * requested address »…) : les deux marqueurs sont matchés, insensibles à la
     * casse, quel que soit le sous-type d'IOException.
     */
    fun isRetryableAddressError(error: IOException): Boolean {
        val message = error.message ?: return false
        return message.contains("EADDRNOTAVAIL", ignoreCase = true) ||
            message.contains("cannot assign requested address", ignoreCase = true)
    }

    /**
     * Exécute [block] (typiquement un `bind`) en retentant uniquement sur les
     * erreurs d'adresse, selon [delaysMs] (un délai par retry, après l'essai
     * initial). Toute autre IOException — ou l'épuisement du schedule — est
     * relevée telle quelle, pour que l'appelant conserve son chemin d'échec
     * existant (removeGroup + IDLE + health).
     */
    suspend fun <T> retryOnAddressError(
        delaysMs: LongArray,
        delayFn: suspend (Long) -> Unit = { delay(it) },
        onRetry: (attempt: Int, error: IOException, delayMs: Long) -> Unit = { _, _, _ -> },
        block: () -> T,
    ): T {
        var attempt = 0
        while (true) {
            try {
                return block()
            } catch (error: IOException) {
                if (!isRetryableAddressError(error) || attempt >= delaysMs.size) throw error
                val waitMs = delaysMs[attempt]
                onRetry(attempt + 1, error, waitMs)
                delayFn(waitMs)
                attempt++
            }
        }
    }
}