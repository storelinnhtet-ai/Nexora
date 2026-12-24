package com.example.nexora.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import com.example.R
import com.example.nexora.NexoraAppContainer
import com.example.nexora.data.db.CategoryEntity
import com.example.nexora.data.db.CustomerEntity
import com.example.nexora.data.db.FinancialAccountEntity
import com.example.nexora.data.db.ProductEntity
import com.example.nexora.data.db.ProductUnitEntity
import com.example.nexora.data.db.SaleEntity
import com.example.nexora.data.prefs.AppPreferences
import com.example.nexora.data.repo.SaleDetailBundle

@Composable
fun SalesScreen(
    container: NexoraAppContainer,
    prefs: AppPreferences,
    products: List<ProductEntity>,
    categories: List<CategoryEntity>,
    units: List<ProductUnitEntity>,
    customers: List<CustomerEntity>,
    accounts: List<FinancialAccountEntity>,
    sales: List<SaleEntity>,
    onMessage: (String) -> Unit
) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var receiptBundle by remember { mutableStateOf<SaleDetailBundle?>(null) }

    Column(modifier = Modifier.fillMaxSize()) {
        TabRow(
            selectedTabIndex = tab,
            containerColor = Color.Transparent,
            contentColor = MaterialTheme.colorScheme.primary
        ) {
            Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text(stringResource(R.string.tab_pos), maxLines = 1) })
            Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text(stringResource(R.string.tab_customers), maxLines = 1) })
            Tab(selected = tab == 2, onClick = { tab = 2 }, text = { Text(stringResource(R.string.tab_history), maxLines = 1) })
        }

        when (tab) {
            0 -> SalesPosTab(
                container = container,
                prefs = prefs,
                products = products,
                categories = categories,
                units = units,
                customers = customers,
                accounts = accounts,
                onSaleCompleted = { receiptBundle = it },
                onMessage = onMessage
            )
            1 -> SalesCustomersTab(container, customers, accounts, onMessage)
            2 -> SalesHistoryTab(container, sales, onSelectSale = { receiptBundle = it })
        }
    }

    receiptBundle?.let { bundle ->
        ReceiptDetailDialog(
            container = container,
            prefs = prefs,
            bundle = bundle,
            accounts = accounts,
            onDismiss = { receiptBundle = null },
            onMessage = onMessage
        )
    }
}
