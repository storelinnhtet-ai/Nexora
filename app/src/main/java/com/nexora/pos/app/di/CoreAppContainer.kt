package com.nexora.pos.app.di

import android.content.Context
import com.nexora.pos.core.common.Clock
import com.nexora.pos.core.common.DefaultDispatcherProvider
import com.nexora.pos.core.common.DispatcherProvider
import com.nexora.pos.core.common.IdGenerator
import com.nexora.pos.core.common.LocalRingBufferLogger
import com.nexora.pos.core.common.NexoraLogger
import com.nexora.pos.core.common.SystemClock
import com.nexora.pos.core.common.UuidGenerator
import com.nexora.pos.core.data.finance.ExpenseRepository
import com.nexora.pos.core.data.finance.FinanceAccountRepository
import com.nexora.pos.core.data.finance.IncomeRepository
import com.nexora.pos.core.data.inventory.CatalogAndInventoryRepository
import com.nexora.pos.core.data.receipt.ReceiptRepository
import com.nexora.pos.core.data.reports.DailySalesReportRepository
import com.nexora.pos.core.data.reports.DashboardRepository
import com.nexora.pos.core.data.sales.CustomerRepository
import com.nexora.pos.core.data.sales.RefundRepository
import com.nexora.pos.core.data.sales.SalesRepository
import com.nexora.pos.core.database.NexoraDatabase
import com.nexora.pos.core.datastore.SettingsStore
import com.nexora.pos.core.printer.AndroidBluetoothEscPosPrinter
import com.nexora.pos.core.printer.ThermalPrinterClient

/**
 * Manual constructor-injected dependency container for the clean-rebuild NEXORA core.
 *
 * Keeps zero heavy DI frameworks while supporting deterministic fakes in unit/Robolectric tests.
 */
class CoreAppContainer(
    context: Context,
    val isDebug: Boolean = false,
    val clock: Clock = SystemClock,
    val idGenerator: IdGenerator = UuidGenerator,
    val dispatchers: DispatcherProvider = DefaultDispatcherProvider,
    val database: NexoraDatabase = NexoraDatabase.create(context.applicationContext),
    val settingsStore: SettingsStore = SettingsStore(context.applicationContext),
    val logger: NexoraLogger = LocalRingBufferLogger(isDebug = isDebug, clock = clock),
    thermalPrinterClientOverride: ThermalPrinterClient? = null
) {
    private val appContext: Context = context.applicationContext

    val inventoryRepository: CatalogAndInventoryRepository by lazy {
        CatalogAndInventoryRepository(
            db = database,
            clock = clock,
            idGenerator = idGenerator,
            logger = logger
        )
    }

    val customerRepository: CustomerRepository by lazy {
        CustomerRepository(
            db = database,
            clock = clock,
            idGenerator = idGenerator,
            logger = logger
        )
    }

    val salesRepository: SalesRepository by lazy {
        SalesRepository(
            db = database,
            clock = clock,
            idGenerator = idGenerator,
            logger = logger
        )
    }

    val refundRepository: RefundRepository by lazy {
        RefundRepository(
            db = database,
            clock = clock,
            idGenerator = idGenerator,
            logger = logger
        )
    }

    val financeAccountRepository: FinanceAccountRepository by lazy {
        FinanceAccountRepository(
            db = database,
            clock = clock,
            idGenerator = idGenerator,
            logger = logger
        )
    }

    val incomeRepository: IncomeRepository by lazy {
        IncomeRepository(
            db = database,
            clock = clock,
            idGenerator = idGenerator,
            logger = logger
        )
    }

    val expenseRepository: ExpenseRepository by lazy {
        ExpenseRepository(
            db = database,
            clock = clock,
            idGenerator = idGenerator,
            logger = logger
        )
    }

    val dailySalesReportRepository: DailySalesReportRepository by lazy {
        DailySalesReportRepository(db = database)
    }

    val dailyClosingRepository: com.nexora.pos.core.data.reports.DailyClosingRepository by lazy {
        com.nexora.pos.core.data.reports.DailyClosingRepository(
            db = database,
            clock = clock,
            idGenerator = idGenerator,
            logger = logger
        )
    }

    val backupV2Repository: com.nexora.pos.core.data.backup.BackupV2Repository by lazy {
        com.nexora.pos.core.data.backup.BackupV2Repository(
            context = appContext,
            db = database,
            settingsStore = settingsStore,
            clock = clock
        )
    }

    val legacyMigrationRepository: com.nexora.pos.core.data.migration.LegacyMigrationRepository by lazy {
        com.nexora.pos.core.data.migration.LegacyMigrationRepository(
            context = appContext,
            destDb = database,
            settingsStore = settingsStore,
            clock = clock
        )
    }

    val dashboardRepository: DashboardRepository by lazy {
        DashboardRepository(
            db = database,
            clock = clock,
            reportRepository = dailySalesReportRepository
        )
    }

    val receiptRepository: ReceiptRepository by lazy {
        ReceiptRepository(db = database)
    }

    val thermalPrinterClient: ThermalPrinterClient by lazy {
        thermalPrinterClientOverride ?: AndroidBluetoothEscPosPrinter(context = appContext)
    }

    fun createSettingsViewModel(): com.nexora.pos.feature.settings.SettingsViewModel =
        com.nexora.pos.feature.settings.SettingsViewModel(
            settingsStore = settingsStore,
            printerClient = thermalPrinterClient
        )

    fun close() {
        if (database.isOpen) {
            database.close()
        }
    }
}
