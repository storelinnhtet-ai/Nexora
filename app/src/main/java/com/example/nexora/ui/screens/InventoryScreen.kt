package com.example.nexora.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.nexora.NexoraAppContainer
import com.example.nexora.data.db.CategoryEntity
import com.example.nexora.data.db.FinancialAccountEntity
import com.example.nexora.data.db.ProductEntity
import com.example.nexora.data.db.ProductUnitEntity
import com.example.nexora.data.db.StockMovementEntity
import com.example.nexora.data.db.SupplierEntity

@Composable
fun InventoryScreen(
    container: NexoraAppContainer,
    products: List<ProductEntity>,
    categories: List<CategoryEntity>,
    suppliers: List<SupplierEntity>,
    units: List<ProductUnitEntity>,
    accounts: List<FinancialAccountEntity>,
    movements: List<StockMovementEntity>,
    onMessage: (String) -> Unit
) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val tabs = listOf(
        R.string.tab_catalog,
        R.string.tab_categories,
        R.string.tab_suppliers,
        R.string.tab_stock
    )

    Column(modifier = Modifier.fillMaxSize()) {
        ScrollableTabRow(
            selectedTabIndex = tab,
            containerColor = Color.Transparent,
            contentColor = MaterialTheme.colorScheme.primary,
            edgePadding = 12.dp
        ) {
            tabs.forEachIndexed { idx, res ->
                Tab(
                    selected = tab == idx,
                    onClick = { tab = idx },
                    text = { Text(stringResource(res), maxLines = 1) }
                )
            }
        }
        when (tab) {
            0 -> InventoryProductsTab(container, products, categories, suppliers, units, onMessage)
            1 -> InventoryCategoriesTab(container, categories, onMessage)
            2 -> InventorySuppliersTab(container, suppliers, accounts, onMessage)
            3 -> InventoryStockTab(container, products, suppliers, accounts, movements, onMessage)
        }
    }
}
