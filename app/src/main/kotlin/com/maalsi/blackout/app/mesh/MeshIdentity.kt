package com.maalsi.blackout.app.mesh

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.maalsi.blackout.p2p.PresenceRecord
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlin.random.Random

private val Context.meshIdentityStore: DataStore<Preferences> by preferencesDataStore(
    name = "mesh_identity",
)

/**
 * P4a device identity (docs/P4A-PLAN.md §3): the name advertised in PRESENCE
 * records and shown in peers' DHT-lite registries, plus the local admin flag
 * (admins may compose/revise alerts and view the network registry).
 *
 * Defaults: a random `MAALSI-XXXX` name (4 hex uppercase) generated on first
 * use and persisted; admin = false. The name is a display hint only — alert
 * trust anchors on the pinned MAALSI key, never on this name.
 */
object MeshIdentity {

    private val KEY_NAME = stringPreferencesKey("device_name")
    private val KEY_ADMIN = booleanPreferencesKey("is_admin")

    /** Reactive persisted name (null until [ensureName] ran once). */
    fun nameFlow(context: Context): Flow<String?> =
        context.meshIdentityStore.data.map { it[KEY_NAME] }

    /** Reactive admin flag. */
    fun adminFlow(context: Context): Flow<Boolean> =
        context.meshIdentityStore.data.map { it[KEY_ADMIN] ?: false }

    /** Current name, generating + persisting the random default on first use. */
    suspend fun ensureName(context: Context): String {
        val store = context.meshIdentityStore
        val existing = store.data.first().get(KEY_NAME)
        return existing ?: randomName().also { name -> store.edit { it[KEY_NAME] = name } }
    }

    suspend fun isAdmin(context: Context): Boolean =
        context.meshIdentityStore.data.first().get(KEY_ADMIN) ?: false

    suspend fun setName(context: Context, name: String) {
        val clean = name.trim().take(PresenceRecord.MAX_NAME_LEN).ifEmpty { randomName() }
        context.meshIdentityStore.edit { prefs -> prefs[KEY_NAME] = clean }
    }

    suspend fun setAdmin(context: Context, admin: Boolean) {
        context.meshIdentityStore.edit { prefs -> prefs[KEY_ADMIN] = admin }
    }

    /** Random default name: `MAALSI-` + 4 uppercase hex digits. */
    fun randomName(): String {
        val hex = "0123456789ABCDEF"
        val suffix = (1..4).map { hex[Random.nextInt(16)] }.joinToString("")
        return "MAALSI-$suffix"
    }

    /** Role byte for PRESENCE, derived from the admin flag. */
    fun roleOf(admin: Boolean): Int =
        if (admin) PresenceRecord.ROLE_ADMIN else PresenceRecord.ROLE_USER
}