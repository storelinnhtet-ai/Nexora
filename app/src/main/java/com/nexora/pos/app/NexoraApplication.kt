package com.nexora.pos.app

import android.app.Application
import com.nexora.pos.app.di.CoreAppContainer

/**
 * Single lifecycle-safe Application entry point for the clean-rebuild NEXORA stack.
 *
 * Guarantees:
 * - Exactly one [CoreAppContainer], Room database (`nexora_clean_v1.db`), and DataStore
 *   (`nexora_core_settings`) instance per process.
 * - Strictly isolated from the legacy `com.example.nexora` database (`nexora_pos.db`) so
 *   existing legacy user data on disk is never overwritten or destroyed.
 */
class NexoraApplication : Application() {

    val container: CoreAppContainer by lazy {
        CoreAppContainer(
            context = applicationContext,
            isDebug = false
        )
    }

    override fun onTerminate() {
        super.onTerminate()
        container.close()
    }
}
