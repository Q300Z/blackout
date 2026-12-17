package com.maalsi.blackout.app.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.util.UUID

private val Context.alertPresetsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "blackout_alert_presets",
)

/**
 * A reusable alert the admin can queue in one tap from the composer's
 * "Preset alert" mode. [category]/[severity] follow the mesh wire enum
 * (see [com.maalsi.blackout.p2p.AlertV2]); [durationMin] is null when the
 * alert has no expected end. [isDefault] marks the four built-in presets
 * (always present, not deletable) vs. user-saved ones (DataStore-backed).
 */
data class AlertPreset(
    val id: String,
    val name: String,
    val category: Int,
    val severity: Int,
    val durationMin: Int?,
    val message: String,
    val isDefault: Boolean = false,
)

/**
 * Local storage of alert presets for the admin composer.
 *
 * Storage choice: androidx DataStore Preferences, ONE string key holding a
 * line-per-preset dump — same pattern as [TracerStore] and chosen for the
 * same reasons (no SQLDelight schema migration, tiny payload, trivial
 * dependency-free parsing).
 *
 * Wire format of the stored string (pipe-delimited, one line per preset):
 *
 * ```
 * <id>|<name>|<category>|<severity>|<durationMin>|<message>
 * ```
 *
 * [durationMin] is empty when unspecified; `|` and newlines are stripped
 * from [name]/[message] on write so the split is always exact. The four
 * [DEFAULT_PRESETS] are NOT stored — they are virtual and always prepended
 * to [presetsFlow], which keeps them non-deletable and schema-free.
 */
object AlertPresetsStore {

    private val KEY_PRESETS = stringPreferencesKey("alert_presets")

    /** Max sizes enforced on write (message cap mirrors the composer's 200). */
    const val MAX_NAME = 40
    const val MAX_MESSAGE = 200

    /**
     * The four built-in presets aligned on the validated mockup
     * (.stitch/screens/st_alert_presets.html). Severity mapping mockup →
     * wire enum (0 Advisory / 1 Warning / 2 Critical): info → 0, moderate → 1,
     * severe → 2 (cf. AlertTemplates "Grid outage confirmed" = severity 2),
     * critical → 2. No medical category exists on the wire enum, so
     * "Medical help needed" falls back to grid outage (category 1).
     */
    val DEFAULT_PRESETS: List<AlertPreset> = listOf(
        AlertPreset(
            id = "default-blackout-downtown",
            name = "Blackout — downtown",
            category = 1, // Grid outage
            severity = 2, // severe → critical
            durationMin = 360,
            message = "Power outage in the downtown area. Keep your fridge closed and stay tuned for updates.",
            isDefault = true,
        ),
        AlertPreset(
            id = "default-water-shortage",
            name = "Water shortage",
            category = 5, // Water supply
            severity = 1, // moderate → warning
            durationMin = 720,
            message = "Water supply interrupted in parts of the district. Ration stored water and report shortages to your local group.",
            isDefault = true,
        ),
        AlertPreset(
            id = "default-medical-help",
            name = "Medical help needed",
            category = 1, // no medical category on the wire enum → grid outage
            severity = 2, // critical
            durationMin = 120,
            message = "Medical assistance is needed nearby. Clear the route, help if trained, and follow responder instructions.",
            isDefault = true,
        ),
        AlertPreset(
            id = "default-all-clear",
            name = "All clear",
            category = 3, // All clear
            severity = 0, // info → advisory
            durationMin = null,
            message = "The situation is under control in your area. Normal activities may resume — stay informed.",
            isDefault = true,
        ),
    )

    /** Fresh id for a user-saved preset (UUID is fine on Android). */
    fun newId(): String = UUID.randomUUID().toString()

    /**
     * Reactive list of every preset: the four defaults first, then the
     * user-saved ones in insertion order.
     */
    fun presetsFlow(context: Context): Flow<List<AlertPreset>> =
        context.alertPresetsDataStore.data.map { prefs ->
            DEFAULT_PRESETS + decode(prefs[KEY_PRESETS].orEmpty())
        }

    /** Insert a user preset (replaces any line sharing the same [AlertPreset.id]). */
    suspend fun upsert(context: Context, preset: AlertPreset) {
        val clean = preset.copy(
            name = sanitize(preset.name).take(MAX_NAME),
            message = sanitize(preset.message).take(MAX_MESSAGE),
            isDefault = false, // defaults are virtual: never persisted
        )
        context.alertPresetsDataStore.edit { prefs ->
            val lines = decode(prefs[KEY_PRESETS].orEmpty()).toMutableList()
            lines.removeAll { it.id == clean.id }
            lines.add(clean)
            prefs[KEY_PRESETS] = lines.joinToString("\n") { encode(it) }
        }
    }

    /** Remove a user preset; no-op for the virtual defaults. */
    suspend fun delete(context: Context, id: String) {
        if (id in DEFAULT_PRESETS.map { it.id }) return
        context.alertPresetsDataStore.edit { prefs ->
            val lines = decode(prefs[KEY_PRESETS].orEmpty())
                .filterNot { it.id == id }
            prefs[KEY_PRESETS] = lines.joinToString("\n") { encode(it) }
        }
    }

    private fun encode(p: AlertPreset): String = buildString {
        append(p.id)
        append('|').append(sanitize(p.name))
        append('|').append(p.category)
        append('|').append(p.severity)
        append('|').append(p.durationMin?.toString().orEmpty())
        append('|').append(sanitize(p.message))
    }

    private fun decode(raw: String): List<AlertPreset> =
        raw.lineSequence()
            .mapNotNull { line ->
                val parts = line.split('|')
                if (parts.size < 6) return@mapNotNull null
                val id = parts[0]
                if (id.isBlank()) return@mapNotNull null
                val category = parts[2].toIntOrNull() ?: return@mapNotNull null
                val severity = parts[3].toIntOrNull() ?: return@mapNotNull null
                AlertPreset(
                    id = id,
                    name = parts[1],
                    category = category,
                    severity = severity,
                    durationMin = parts[4].toIntOrNull(),
                    message = parts.drop(5).joinToString("|"),
                )
            }
            .toList()

    /** Keeps the pipe-delimited wire format intact. */
    private fun sanitize(value: String): String =
        value.replace('|', ' ').replace('\n', ' ').replace('\r', ' ')
}