package com.maalsi.blackout.app.mesh

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * F7a fix — restart the mesh after a device reboot / process kill.
 *
 * Without this receiver the app was dead on arrival after a reboot (no
 * BOOT_COMPLETED listener anywhere), which for a "blackout" resilience app
 * is the worst possible failure mode.
 *
 * Design notes:
 * - [MeshService.ensureRunning] → startForegroundService; the service's
 *   bootIfPossible() honours the "Mesh radio" toggle, so a device with the
 *   radio OFF comes back with the service up but idle ("Mesh radio is turned
 *   off" notification) — same philosophy as MainActivity's startup path.
 * - Android 12+ background-FGS-start restrictions have an explicit exemption
 *   for receivers of the BOOT_COMPLETED broadcast, so this is legal.
 * - Permissions (location, notifications) are NOT re-requested here: the app
 *   can't show UI from a receiver; the service reports missing permissions in
 *   its notification, and MainActivity's gate re-asks on next launch.
 */
class BootCompletedReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        try {
            MeshService.ensureRunning(context)
        } catch (e: Exception) {
            // Android 12–17 / Samsung Deep Sleep : le démarrage FGS depuis BOOT_COMPLETED
            // peut être refusé (ForegroundServiceStartNotAllowedException ou SecurityException).
            Log.w(TAG, "Impossible de démarrer MeshService après boot : ${e.message}", e)
        }
    }

    private companion object {
        private const val TAG = "BootCompletedReceiver"
    }
}