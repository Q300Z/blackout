package com.maalsi.blackout.p2p

/**
 * Audit 2026-12 — sentinelle de succès pour les appels WifiP2pManager pontifiés
 * en coroutines (createGroup / connect via suspendCancellableCoroutine +
 * withTimeoutOrNull).
 *
 * Genre du bug corrigé : `withTimeoutOrNull { cont.resume(null) } ?: -1`
 * transformait un onSuccess() en timeout parce que null servait à la fois de
 * « callback pas encore appelé » et de marqueur. La sentinelle -100 ne
 * chevauche ni le timeout interne (-1), ni le refus SecurityException (-2),
 * ni aucun code d'échec WifiP2pManager connu (dont les valeurs négatives
 * documentées vont de -1 à -5).
 */
internal const val P2P_ACTION_SUCCESS = -100

/**
 * Mappe le résultat brut de [withTimeoutOrNull] vers le contrat des méthodes
 * `*Suspending` : `null` = succès, `-1` = timeout plateforme, autre = code
 * d'échec tel quel.
 */
internal fun resolveP2pActionOutcome(outcome: Int?): Int? = when (outcome) {
    P2P_ACTION_SUCCESS -> null
    null -> -1
    else -> outcome
}