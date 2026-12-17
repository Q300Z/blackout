package com.maalsi.blackout.app.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * P1 progression persistence: kit checklist state + quiz result.
 * androidx DataStore Preferences, fully local — no account, no network.
 * (P2 may add SQLDelight for the P2P gossip store; that is out of P1 scope.)
 */
val Context.progressDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "blackout_progress"
)

object ProgressKeys {
    val KIT_CHECKED = stringSetPreferencesKey("kit_checked")
    val QUIZ_BEST = intPreferencesKey("quiz_best")
    val QUIZ_LAST = intPreferencesKey("quiz_last")
    val QUIZ_ATTEMPTS = intPreferencesKey("quiz_attempts")

    /** Guide sections the user has opened at least once (ids as strings —
     *  DataStore only offers string-set keys). */
    val READ_SECTIONS = stringSetPreferencesKey("read_sections")
}

fun setKitItem(context: Context, scope: CoroutineScope, id: String, checked: Boolean) {
    scope.launch {
        context.progressDataStore.edit { prefs ->
            val current = prefs[ProgressKeys.KIT_CHECKED] ?: emptySet()
            prefs[ProgressKeys.KIT_CHECKED] =
                if (checked) current + id else current - id
        }
    }
}

fun saveQuizResult(context: Context, scope: CoroutineScope, score: Int, total: Int) {
    scope.launch {
        context.progressDataStore.edit { prefs ->
            val attempts = (prefs[ProgressKeys.QUIZ_ATTEMPTS] ?: 0) + 1
            val best = maxOf(prefs[ProgressKeys.QUIZ_BEST] ?: 0, score)
            prefs[ProgressKeys.QUIZ_ATTEMPTS] = attempts
            prefs[ProgressKeys.QUIZ_BEST] = best
            prefs[ProgressKeys.QUIZ_LAST] = score
        }
    }
}

/** Marks a guide section as read (called when the reader screen is opened). */
fun markSectionRead(context: Context, scope: CoroutineScope, sectionId: Int) {
    scope.launch {
        context.progressDataStore.edit { prefs ->
            val current = prefs[ProgressKeys.READ_SECTIONS] ?: emptySet()
            prefs[ProgressKeys.READ_SECTIONS] = current + sectionId.toString()
        }
    }
}