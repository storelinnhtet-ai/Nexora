package com.nexora.pos.core

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.navigation.NavHostController
import androidx.navigation.compose.rememberNavController
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.nexora.pos.app.NexoraApplication
import com.nexora.pos.app.di.CoreAppContainer
import com.nexora.pos.app.navigation.NexoraDestination
import com.nexora.pos.app.navigation.NexoraMainApp
import com.nexora.pos.core.common.Clock
import com.nexora.pos.core.common.IdGenerator
import com.nexora.pos.core.common.LocalRingBufferLogger
import com.nexora.pos.core.common.NexoraResult
import com.nexora.pos.core.database.NexoraDatabase
import com.nexora.pos.core.datastore.AccentTheme
import com.nexora.pos.core.datastore.SettingsStore
import com.nexora.pos.core.datastore.ThemeMode
import com.nexora.pos.core.domain.model.CostingPolicy
import com.nexora.pos.core.domain.model.MoneyMinor
import com.nexora.pos.core.domain.model.PriceTier
import com.nexora.pos.core.domain.model.QtyMilli
import com.nexora.pos.core.domain.model.RateBps
import com.nexora.pos.core.domain.repository.SalePaymentLeg
import com.nexora.pos.core.domain.repository.SaleRequestLine
import com.nexora.pos.core.localization.NexoraHubStrings
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicLong

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36]) // Keep pinned to 36; Robolectric 4.16.1 does not support API 37
class Phase9IntegrationV2Test {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var db: NexoraDatabase
    private lateinit var settingsStore: SettingsStore
    private lateinit var container: CoreAppContainer
    private val seq = AtomicLong(1L)
    private val nowMs = AtomicLong(1_735_000_000_000L)

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, NexoraDatabase::class.java)
            .addCallback(NexoraDatabase.Companion.DatabaseInitCallback)
            .allowMainThreadQueries()
            .build()
        db.openHelper.writableDatabase

        val clock = object : Clock { override fun nowEpochMs(): Long = nowMs.get() }
        val ids = object : IdGenerator { override fun nextId(): String = "p9_${seq.getAndIncrement()}" }
        val logger = LocalRingBufferLogger(isDebug = true, clock = clock)
        settingsStore = SettingsStore(context = context)
        runBlocking {
            settingsStore.setLanguage("my")
            settingsStore.setTheme(ThemeMode.LIGHT, AccentTheme.GOLD)
        }
        container = CoreAppContainer(
            context = context,
            isDebug = true,
            clock = clock,
            idGenerator = ids,
            database = db,
            settingsStore = settingsStore,
            logger = logger
        )
    }

    @After
    fun tearDown() {
        runBlocking {
            settingsStore.setLanguage("my")
            settingsStore.setTheme(ThemeMode.SYSTEM, AccentTheme.GOLD)
        }
        container.close()
    }

    @Test
    fun `NexoraApplication provides single container and isolates clean DB from legacy DB`() {
        val app = context.applicationContext as NexoraApplication
        assertSame(app.container, app.container)

        // Strict preservation guarantee: clean DB and legacy DB must NEVER share a file name
        assertEquals("nexora_clean_v1.db", NexoraDatabase.DB_FILE_NAME)
        assertEquals("nexora_pos.db", com.example.nexora.data.db.NexoraDatabase.DB_NAME)
        assertNotEquals(
            NexoraDatabase.DB_FILE_NAME,
            com.example.nexora.data.db.NexoraDatabase.DB_NAME
        )

        // Verify all 5 top-level navigation destinations exist with unique routes
        val routes = NexoraDestination.entries.map { it.route }
        assertEquals(5, routes.size)
        assertEquals(5, routes.toSet().size)
        assertEquals(
            listOf("dashboard", "sales", "inventory", "finance", "tools_settings"),
            routes
        )
    }

    @Test
    fun `Clean DB starts with zero fake sales and balanced seeded accounts after real operations`() = runBlocking {
        // Fresh seeded DB has zero sales, zero expenses, and balanced accounts
        val initialDash = container.dashboardRepository.observeDashboard(anchorEpochMs = nowMs.get()).first()
        assertEquals(0L, initialDash.todayReport.grossSalesMinor)
        assertEquals(0L, initialDash.todayReport.netSalesMinor)
        assertEquals(0L, initialDash.todayReport.operatingExpensesMinor)
        assertEquals(0L, initialDash.balances.grandTotalMinor)
        assertTrue(container.financeAccountRepository.verifyAllAccountBalances().all { it.balanced })

        // Perform a real category + product + sale + inter-account transfer
        val catId = (container.inventoryRepository.saveCategory(null, "Kitchenware") as NexoraResult.Success).value
        val prodId = (container.inventoryRepository.saveProduct(
            null, "KW-100", "8859001", "Gold Lid Pot", catId, null, "pcs",
            MoneyMinor(2_000L), MoneyMinor(3_500L), MoneyMinor(3_000L), QtyMilli.ofWhole(3),
            openingStock = QtyMilli.ofWhole(10)
        ) as NexoraResult.Success).value

        val saleRes = container.salesRepository.completeSale(
            clientRequestId = "p9_sale_1",
            customerId = null,
            priceTier = PriceTier.RETAIL,
            lines = listOf(
                SaleRequestLine(
                    productId = prodId,
                    unitName = "pcs",
                    factorMilli = QtyMilli.ONE.value,
                    qty = QtyMilli.ofWhole(2),
                    unitPrice = MoneyMinor(3_500L),
                    lineDiscount = MoneyMinor.ZERO,
                    priceTier = PriceTier.RETAIL
                )
            ),
            orderDiscount = MoneyMinor.ZERO,
            taxEnabled = false,
            taxRate = RateBps.ZERO,
            taxInclusive = false,
            paymentLegs = listOf(SalePaymentLeg(NexoraDatabase.ACCOUNT_CASH_ID, MoneyMinor(7_000L))),
            cashTendered = MoneyMinor(7_000L),
            allowNegativeStock = false,
            costingPolicy = CostingPolicy.WAC,
            note = "Phase 9 integration check"
        )
        assertTrue(saleRes is NexoraResult.Success)

        val transferRes = container.financeAccountRepository.transferBetweenAccounts(
            clientRequestId = "p9_xfer_1",
            fromAccountId = NexoraDatabase.ACCOUNT_CASH_ID,
            toAccountId = NexoraDatabase.ACCOUNT_KBZ_ID,
            amount = MoneyMinor(2_500L),
            note = "Counter deposit"
        )
        assertTrue(transferRes is NexoraResult.Success)

        // Verify dashboard reflects exact integer MMK values (no Float/Double drift)
        val updatedDash = container.dashboardRepository.observeDashboard(anchorEpochMs = nowMs.get()).first()
        assertEquals(7_000L, updatedDash.todayReport.grossSalesMinor)
        assertEquals(7_000L, updatedDash.todayReport.netSalesMinor)
        assertEquals(4_000L, updatedDash.todayReport.netCogsMinor)
        assertEquals(3_000L, updatedDash.todayReport.grossProfitMinor)
        assertEquals(3_000L, updatedDash.todayReport.netProfitMinor)
        assertEquals(7_000L, updatedDash.balances.grandTotalMinor)

        // Transfer keeps ledger invariant balanced across every account
        val checks = container.financeAccountRepository.verifyAllAccountBalances()
        assertTrue(checks.isNotEmpty())
        assertTrue(checks.all { it.balanced })
    }

    @Test
    fun `Navigation switches across all 5 groups without duplicates and handles back stack and locale switch`() {
        runBlocking {
            // Seed a real sale so Dashboard shows non-zero MMK figures matching the DB
            val catId = (container.inventoryRepository.saveCategory(null, "Plastic") as NexoraResult.Success).value
            val prodId = (container.inventoryRepository.saveProduct(
                null, "PL-1", "8859111", "Water Jug", catId, null, "pcs",
                MoneyMinor(1_000L), MoneyMinor(2_500L), MoneyMinor(2_000L), QtyMilli.ofWhole(2),
                openingStock = QtyMilli.ofWhole(20)
            ) as NexoraResult.Success).value
            val saleRes = container.salesRepository.completeSale(
                clientRequestId = "p9_ui_sale",
                customerId = null,
                priceTier = PriceTier.RETAIL,
                lines = listOf(
                    SaleRequestLine(
                        productId = prodId,
                        unitName = "pcs",
                        factorMilli = QtyMilli.ONE.value,
                        qty = QtyMilli.ofWhole(2),
                        unitPrice = MoneyMinor(2_500L),
                        lineDiscount = MoneyMinor.ZERO,
                        priceTier = PriceTier.RETAIL
                    )
                ),
                orderDiscount = MoneyMinor.ZERO,
                taxEnabled = false,
                taxRate = RateBps.ZERO,
                taxInclusive = false,
                paymentLegs = listOf(SalePaymentLeg(NexoraDatabase.ACCOUNT_CASH_ID, MoneyMinor(5_000L))),
                cashTendered = MoneyMinor(5_000L),
                allowNegativeStock = false,
                costingPolicy = CostingPolicy.WAC,
                note = ""
            )
            assertTrue(saleRes is NexoraResult.Success)
            settingsStore.setTheme(ThemeMode.LIGHT, AccentTheme.GOLD)
        }

        lateinit var navController: NavHostController
        composeRule.setContent {
            navController = rememberNavController()
            NexoraMainApp(container = container, navController = navController)
        }

        // Wait for Dashboard to load real 5,000 figure
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithText("5,000 Ks", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(NexoraDestination.DASHBOARD.route, navController.currentDestination?.route)

        // Switch across all 5 navigation groups
        composeRule.onNodeWithTag("nav_sales").performClick()
        composeRule.waitForIdle()
        assertEquals(NexoraDestination.SALES.route, navController.currentDestination?.route)

        // Tapping same tab again must NOT create duplicate destinations
        composeRule.onNodeWithTag("nav_sales").performClick()
        composeRule.waitForIdle()
        assertEquals(
            1,
            navController.currentBackStack.value.count { it.destination.route == NexoraDestination.SALES.route }
        )

        composeRule.onNodeWithTag("nav_inventory").performClick()
        composeRule.waitForIdle()
        assertEquals(NexoraDestination.INVENTORY.route, navController.currentDestination?.route)

        composeRule.onNodeWithTag("nav_finance").performClick()
        composeRule.waitForIdle()
        assertEquals(NexoraDestination.FINANCE.route, navController.currentDestination?.route)

        composeRule.onNodeWithTag("nav_tools_settings").performClick()
        composeRule.waitForIdle()
        assertEquals(NexoraDestination.TOOLS_SETTINGS.route, navController.currentDestination?.route)

        // Verify Tools tab displays honest legacy preservation notice & integrity check trigger
        composeRule.onNodeWithTag("tools_tab_exports").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("tools_run_integrity").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        // Pop back returns cleanly to start destination (Dashboard)
        composeRule.runOnUiThread { navController.popBackStack() }
        composeRule.waitForIdle()
        assertEquals(NexoraDestination.DASHBOARD.route, navController.currentDestination?.route)

        // Verify live Burmese -> English switch updates hub labels and Dark theme renders cleanly
        runBlocking {
            settingsStore.setLanguage("en")
            settingsStore.setTheme(ThemeMode.DARK, AccentTheme.GOLD)
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithText(NexoraHubStrings.English.navDashboard).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("nav_dashboard").assertIsDisplayed()
        composeRule.onNodeWithTag("nav_sales").assertIsDisplayed()
        composeRule.onNodeWithTag("nav_inventory").assertIsDisplayed()
        composeRule.onNodeWithTag("nav_finance").assertIsDisplayed()
        composeRule.onNodeWithTag("nav_tools_settings").assertIsDisplayed()
    }
}
