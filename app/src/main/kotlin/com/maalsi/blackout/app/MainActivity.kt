package com.maalsi.blackout.app

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import com.maalsi.blackout.app.mesh.MeshService
import com.maalsi.blackout.app.navigation.BlackoutApp
import com.maalsi.blackout.app.theme.BlackoutTheme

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

    private fun requestMeshPermissionsThenStartMesh() {
        val missing = missingRuntimePermissions()
        if (missing.isEmpty()) {
            MeshService.ensureRunning(this)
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
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            missing += Manifest.permission.POST_NOTIFICATIONS
        }
        return missing
    }
}