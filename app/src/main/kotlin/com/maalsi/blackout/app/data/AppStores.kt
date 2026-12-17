package com.maalsi.blackout.app.data

import android.content.Context
import com.maalsi.blackout.data.AlertStore
import com.maalsi.blackout.data.MessageStore
import com.maalsi.blackout.data.createAlertStore
import com.maalsi.blackout.data.createMessageStore

/**
 * Process-wide singletons for app-owned stores. [createAlertStore] and
 * [createMessageStore] open a fresh SQLDelight connection per call; the mesh
 * service, screens and composer must share ONE instance to avoid SQLite lock
 * contention (same `blackout.db` file, v2 schema).
 */
object AppStores {

    @Volatile
    private var alertStore: AlertStore? = null

    fun alertStore(context: Context): AlertStore =
        alertStore ?: synchronized(this) {
            alertStore ?: createAlertStore(context.applicationContext).also { alertStore = it }
        }

    @Volatile
    private var messageStore: MessageStore? = null

    fun messageStore(context: Context): MessageStore =
        messageStore ?: synchronized(this) {
            messageStore ?: createMessageStore(context.applicationContext).also { messageStore = it }
        }
}