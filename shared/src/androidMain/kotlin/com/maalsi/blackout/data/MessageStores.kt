package com.maalsi.blackout.data

import android.content.Context
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import com.maalsi.blackout.data.db.BlackoutDb

/**
 * P4b production wiring: SQLDelight-backed [MessageStore] on the same
 * `blackout.db` file as [createAlertStore] (v2 schema — the messages table
 * is created by `1.sqm` on upgrade, by the .sq schema on fresh install).
 *
 * AppStores owns a single instance process-wide (the SQLite file locks per
 * connection — mirror of the alertStore singleton pattern).
 */
fun createMessageStore(context: Context): MessageStore =
    SqlMessageStore(BlackoutDb(AndroidSqliteDriver(BlackoutDb.Schema, context, "blackout.db")))