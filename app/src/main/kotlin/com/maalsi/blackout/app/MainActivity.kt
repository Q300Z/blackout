package com.maalsi.blackout.app

import android.content.ActivityNotFoundException
import android.content.Intent
import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import com.maalsi.blackout.app.mesh.MeshService
import com.maalsi.blackout.app.mesh.isBatteryPromptShown
import com.maalsi.blackout.app.mesh.isIgnoringBatteryOptimizations
import com.maalsi.blackout.app.mesh.markBatteryPromptShown
import com.maalsi.blackout.app.navigation.BlackoutApp
import com.maalsi.blackout.app.theme.BlackoutTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {

    /**
     * Runtime permission gate for the P2 mesh: BLE scan/advertise permissions
     * (API 31+) and POST_NOTIFICATIONS (API 33+). The mesh service is started
     * either way — it reports its exact status (permissions missing, Bluetooth
     * off…) in its persistent notification.
     */
    private val meshPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            MeshService.ensureRunning(this)
            maybeShowBatteryPrompt()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            BlackoutTheme {
                BlackoutApp()
            }
        }
        requestMeshPermissionsThenStartMesh()
    }

    /**
     * Audit fix 3 — first launch only: ask the user to exempt the app from
     * battery optimizations (demo reliability: the OEM LMK must not kill the
     * mesh foreground service). Shown once, non-blocking: refusal changes
     * nothing, and Settings → "Demo & battery" keeps the status + button
     * available forever. Marked as shown *before* launching so a crash in
     * between does not re-prompt.
     */
    private fun maybeShowBatteryPrompt() {
        // Ne pas solliciter l'utilisateur si l'exemption batterie est déjà accordée.
        if (isIgnoringBatteryOptimizations(this)) return
        lifecycleScope.launch {
            val alreadyShown =
                withContext(Dispatchers.IO) { isBatteryPromptShown(this@MainActivity) }
            if (alreadyShown) return@launch
            try {
                startActivity(
                    Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                        .setData(Uri.parse("package:$packageName")),
                )
                // Marquer comme affiché uniquement après ouverture réussie de l'écran système.
                markBatteryPromptShown(this@MainActivity)
            } catch (_: ActivityNotFoundException) {
                // Some OEMs strip this settings screen — the permanent
                // Settings entry covers them.
            }
        }
    }

    private fun requestMeshPermissionsThenStartMesh() {
        val missing = missingRuntimePermissions()
        if (missing.isEmpty()) {
            MeshService.ensureRunning(this)
            maybeShowBatteryPrompt()
        } else {
            meshPermissionLauncher.launch(missing.toTypedArray())
        }
    }

    private fun missingRuntimePermissions(): List<String> {
        val missing = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            for (permission in arrayOf(
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.BLUETOOTH_ADVERTISE,
            )) {
                if (checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
                    missing += permission
                }
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            // API 33+ : notifications + appareils Wi-Fi à proximité (remplace la localisation).
            for (permission in arrayOf(
                Manifest.permission.POST_NOTIFICATIONS,
                Manifest.permission.NEARBY_WIFI_DEVICES,
            )) {
                if (checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
                    missing += permission
                }
            }
        } else {
            // API <= 32 : Wi-Fi Direct (API 29–32) et scan BLE (API <= 30) exigent
            // la localisation précise au runtime.
            if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                missing += Manifest.permission.ACCESS_FINE_LOCATION
            }
        }
        return missing
    }
}