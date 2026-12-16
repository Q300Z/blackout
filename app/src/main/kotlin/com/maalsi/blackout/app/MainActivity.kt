package com.maalsi.blackout.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.maalsi.blackout.app.navigation.BlackoutApp
import com.maalsi.blackout.app.theme.BlackoutTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            BlackoutTheme {
                BlackoutApp()
            }
        }
    }
}