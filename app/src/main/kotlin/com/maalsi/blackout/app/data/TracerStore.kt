package com.maalsi.blackout.app.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.maalsi.blackout.data.SharedPosition
import com.maalsi.blackout.data.retained
import com.maalsi.blackout.p2p.x25519Fingerprint
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.tracerDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "blackout_tracer",
)

/**
 * Local storage of the positions received through the tracer (and the single
 * entry point a future admin-only "Shared positions" screen must read from).
 *
 * Storage choice: androidx DataStore Preferences, ONE string key holding a
 * line-per-peer dump — chosen over a SQLDelight table because it needs no
 * schema migration (the blackout.db schema stays untouched) and the payload
 * is tiny (one point per known admin).
 *
 * Wire format of the stored string (readable, dependency-free — no JSON
 * library is on the classpath):
 *
 * ```
 * <fingerprint>|<lat>|<lon>|<tsEpochSec>|<name>|<typed 0/1>
 * ```
 *
 * one line per peer fingerprint; [name] may be empty and the trailing
 * [typed] flag (security fix #4: 1 = legacy comma marker, shown with a
 * "typed" badge) defaults to 0 for rows written before this field existed.
 * Lines are ordered by insertion, newest report for a fingerprint REPLACES
 * its previous line.
 */
object TracerStore {

    private val KEY_POSITIONS = stringPreferencesKey("shared_positions")

    // Retention (age + future-skew filter + hard 100-entry LRU cap) lives in
    // shared (com.maalsi.blackout.data.retained) so it is unit-testable —
    // security fix #4.

    /**
     * Reactive list of every stored position (fingerprint-keyed). Entry
     * point for the future admin "Shared positions" view:
     * `TracerStore.positionsFlow(context).collectAsState()`.
     */
    fun positionsFlow(context: Context): Flow<List<SharedPosition>> =
        context.tracerDataStore.data.map { prefs ->
            decode(prefs[KEY_POSITIONS].orEmpty()).retained(System.currentTimeMillis())
        }

    /** Insert or replace the position reported by [position.fingerprint]. */
    suspend fun upsert(context: Context, position: SharedPosition) {
        context.tracerDataStore.edit { prefs ->
            val now = System.currentTimeMillis()
            val lines = decode(prefs[KEY_POSITIONS].orEmpty())
                .retained(now)
                .filterNot { it.fingerprint == position.fingerprint }
                .toMutableList()
            lines.add(position)
            prefs[KEY_POSITIONS] = lines.joinToString("\n") { encode(it) }
        }
    }

    private fun encode(p: SharedPosition): String = buildString {
        append(p.fingerprint)
        append('|').append(p.lat)
        append('|').append(p.lon)
        append('|').append(p.tsEpochSec)
        append('|').append(p.name.orEmpty().replace('|', ' ').replace('\n', ' ').take(40))
        append('|').append(if (p.typed) 1 else 0)
    }

    private fun decode(raw: String): List<SharedPosition> =
        raw.lineSequence()
            .mapNotNull { line ->
                val parts = line.split('|')
                if (parts.size < 4) return@mapNotNull null
                val fp = parts[0]
                val lat = parts[1].toDoubleOrNull() ?: return@mapNotNull null
                val lon = parts[2].toDoubleOrNull() ?: return@mapNotNull null
                val ts = parts[3].toLongOrNull() ?: return@mapNotNull null
                SharedPosition(
                    fingerprint = fp,
                    lat = lat,
                    lon = lon,
                    tsEpochSec = ts,
                    name = parts.getOrNull(4)?.ifBlank { null },
                    typed = parts.getOrNull(5) == "1",
                )
            }
            .toList()

    /** Fingerprint helper re-exported for callers that only have a raw key. */
    fun fingerprintOf(x25519Pub: ByteArray): String = x25519Fingerprint(x25519Pub)
}