package com.maalsi.blackout.data

import android.content.Context
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import com.maalsi.blackout.data.db.BlackoutDb

/**
 * Production wiring: SQLDelight BlackoutDb on top of the Android SQLite driver,
 * stored in the app-private database file `blackout.db`.
 */
fun createAlertStore(context: Context): AlertStore =
    SqlAlertStore(BlackoutDb(AndroidSqliteDriver(BlackoutDb.Schema, context, "blackout.db")))