package com.maalsi.blackout.app.ui.alerts

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.maalsi.blackout.app.data.AppStores
import com.maalsi.blackout.data.AlertHistoryRecord

/**
 * Single source of truth for "is the grid under alert": an alert is *active*
 * while its history row still carries [AlertHistoryRecord.STATUS_ACTIVE].
 *
 * Pull-based on purpose — the SQLDelight store has no reactive flow, callers
 * re-invoke this whenever something they observe changes (new inbound alert,
 * screen resume…).
 */
suspend fun activeAlertCount(context: Context): Int =
    AppStores.alertStore(context).history(limit = 50)
        .count { it.status == AlertHistoryRecord.STATUS_ACTIVE }

/**
 * The ACTIVE history rows themselves (newest first), not just the count —
 * the Home grid-status banner renders the most recent one (category/text).
 * Same pull-based contract as [activeAlertCount].
 */
suspend fun activeAlertRecords(context: Context): List<AlertHistoryRecord> =
    AppStores.alertStore(context).history(limit = 50)
        .filter { it.status == AlertHistoryRecord.STATUS_ACTIVE }
        .sortedByDescending { it.issuedAt }

/**
 * [activeAlertCount] as observed state: recomputed whenever [trigger] changes
 * (e.g. the size of the inbound-alert list) and whenever the lifecycle owner
 * reaches RESUMED, so the banner and the header dot always reflect the
 * current history rows.
 */
@Composable
fun rememberActiveAlertCount(trigger: Any? = Unit): Int {
    val context = LocalContext.current
    var count by remember { mutableStateOf(0) }
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner, trigger) {
        count = activeAlertCount(context)
    }
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            count = activeAlertCount(context)
        }
    }
    return count
}

/**
 * [activeAlertRecords] as observed state: same re-query triggers as
 * [rememberActiveAlertCount] (trigger change + RESUMED), so the banner and
 * the header dot always reflect the current history rows.
 */
@Composable
fun rememberActiveAlerts(trigger: Any? = Unit): List<AlertHistoryRecord> {
    val context = LocalContext.current
    var records by remember { mutableStateOf<List<AlertHistoryRecord>>(emptyList()) }
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner, trigger) {
        records = activeAlertRecords(context)
    }
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            records = activeAlertRecords(context)
        }
    }
    return records
}