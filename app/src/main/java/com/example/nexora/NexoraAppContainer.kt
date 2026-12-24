package com.example.nexora

import android.content.Context
import com.example.nexora.data.db.NexoraDatabase
import com.example.nexora.data.media.ImageStorageHelper
import com.example.nexora.data.prefs.PreferencesStore
import com.example.nexora.data.repo.BackupAndToolsRepository
import com.example.nexora.data.repo.FinanceRepository
import com.example.nexora.data.repo.InventoryRepository
import com.example.nexora.data.repo.SalesRepository
import com.example.nexora.platform.ReceiptPlatformService

/** Simple constructor-injection container keeping NEXORA offline-first and easily testable. */
class NexoraAppContainer(context: Context) {
    private val appContext = context.applicationContext
    val database: NexoraDatabase = NexoraDatabase.getInstance(appContext)
    val preferences: PreferencesStore = PreferencesStore(appContext)
    val imageStorage: ImageStorageHelper = ImageStorageHelper(appContext)
    val inventoryRepo: InventoryRepository = InventoryRepository(database)
    val salesRepo: SalesRepository = SalesRepository(database)
    val financeRepo: FinanceRepository = FinanceRepository(database)
    val backupRepo: BackupAndToolsRepository = BackupAndToolsRepository(appContext, database, imageStorage)
    val receiptService: ReceiptPlatformService = ReceiptPlatformService(appContext)
}
