package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import com.nexora.pos.app.NexoraApplication
import com.nexora.pos.app.navigation.NexoraMainApp

/**
 * Clean-rebuild NEXORA launcher activity.
 *
 * Uses the single process-scoped [NexoraApplication.container] and renders the Phase 9
 * Navigation Compose shell ([NexoraMainApp]) backed by `nexora_clean_v1.db`.
 *
 * Rollback safety: all legacy `com.example.nexora.*` source files and the on-disk
 * `nexora_pos.db` database remain completely untouched.
 */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val container = (application as NexoraApplication).container
        setContent {
            CompositionLocalProvider(
                LocalActivityResultRegistryOwner provides this@MainActivity,
                LocalOnBackPressedDispatcherOwner provides this@MainActivity
            ) {
                NexoraMainApp(container = container)
            }
        }
    }
}
