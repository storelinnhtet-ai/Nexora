package com.example.nexora.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.TrendingDown
import androidx.compose.material.icons.filled.TrendingUp
import androidx.compose.material.icons.outlined.Assessment
import androidx.compose.material.icons.outlined.Payments
import androidx.compose.material.icons.outlined.ReceiptLong
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.nexora.NexoraAppContainer
import com.example.nexora.data.db.AccountTransactionEntity
import com.example.nexora.data.db.AccountType
import com.example.nexora.data.db.DailyClosingEntity
import com.example.nexora.data.db.ExpenseCategoryEntity
import com.example.nexora.data.db.FinancialAccountEntity
import com.example.nexora.data.db.OperatingExpenseEntity
import com.example.nexora.data.db.TransactionDirection
import com.example.nexora.data.repo.PeriodFinancialReport
import com.example.nexora.data.repo.XReportSnapshot
import com.example.nexora.domain.MoneyEngine
import com.example.nexora.domain.NexoraResult
import com.example.nexora.ui.components.GlassCard
import com.example.nexora.ui.components.KpiTile
import com.example.nexora.ui.components.NexoraEmptyState
import com.example.nexora.ui.components.SectionHeader
import com.example.ui.theme.LocalNexoraColors
import com.example.ui.theme.tabular
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

@Composable
fun FinanceScreen(
    container: NexoraAppContainer,
    accounts: List<FinancialAccountEntity>,
    transactions: List<AccountTransactionEntity>,
    expenseCategories: List<ExpenseCategoryEntity>,
    expenses: List<OperatingExpenseEntity>,
    dailyClosings: List<DailyClosingEntity>,
    salesCountTrigger: Int,
    onMessage: (String) -> Unit
) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val tabs = listOf(
        R.string.tab_reports,
        R.string.tab_accounts,
        R.string.tab_expenses,
        R.string.tab_closing
    )

    Column(modifier = Modifier.fillMaxSize()) {
        ScrollableTabRow(
            selectedTabIndex = tab,
            containerColor = Color.Transparent,
            contentColor = MaterialTheme.colorScheme.primary,
            edgePadding = 12.dp
        ) {
            tabs.forEachIndexed { idx, res ->
                Tab(selected = tab == idx, onClick = { tab = idx }, text = { Text(stringResource(res), maxLines = 1) })
            }
        }
        when (tab) {
            0 -> ReportsSubTab(container, salesCountTrigger + transactions.size + expenses.size)
            1 -> AccountsSubTab(container, accounts, transactions, onMessage)
            2 -> ExpensesSubTab(container, accounts, expenseCategories, expenses, onMessage)
            3 -> ClosingSubTab(container, dailyClosings, transactions.size + expenses.size, onMessage)
        }
    }
}

@Composable
private fun ReportsSubTab(container: NexoraAppContainer, refreshKey: Int) {
    var period by rememberSaveable { mutableIntStateOf(0) } // 0=Daily, 1=Monthly, 2=Yearly
    var report by remember { mutableStateOf<PeriodFinancialReport?>(null) }

    LaunchedEffect(period, refreshKey) {
        val cal = Calendar.getInstance()
        val end = System.currentTimeMillis()
        when (period) {
            0 -> {
                cal.set(Calendar.HOUR_OF_DAY, 0)
                cal.set(Calendar.MINUTE, 0)
                cal.set(Calendar.SECOND, 0)
                cal.set(Calendar.MILLISECOND, 0)
            }
            1 -> {
                cal.set(Calendar.DAY_OF_MONTH, 1)
                cal.set(Calendar.HOUR_OF_DAY, 0)
                cal.set(Calendar.MINUTE, 0)
                cal.set(Calendar.SECOND, 0)
                cal.set(Calendar.MILLISECOND, 0)
            }
            else -> {
                cal.set(Calendar.DAY_OF_YEAR, 1)
                cal.set(Calendar.HOUR_OF_DAY, 0)
                cal.set(Calendar.MINUTE, 0)
                cal.set(Calendar.SECOND, 0)
                cal.set(Calendar.MILLISECOND, 0)
            }
        }
        report = container.financeRepo.computePeriodReport(cal.timeInMillis, end)
    }

    val extra = LocalNexoraColors.current
    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(top = 8.dp, bottom = 32.dp)
    ) {
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = period == 0, onClick = { period = 0 }, label = { Text(stringResource(R.string.report_daily)) })
                FilterChip(selected = period == 1, onClick = { period = 1 }, label = { Text(stringResource(R.string.report_monthly)) })
                FilterChip(selected = period == 2, onClick = { period = 2 }, label = { Text(stringResource(R.string.report_yearly)) })
            }
        }
        report?.let { r ->
            val pl = r.profitLoss
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    KpiTile(
                        label = stringResource(R.string.report_net_sales),
                        value = MoneyEngine.formatMoney(pl.netSalesMinor),
                        icon = Icons.Filled.TrendingUp,
                        valueColor = MaterialTheme.colorScheme.primary,
                        subtitle = "${stringResource(R.string.report_sales_count)}: ${r.salesCount}",
                        modifier = Modifier.weight(1f)
                    )
                    KpiTile(
                        label = stringResource(R.string.report_net_profit),
                        value = MoneyEngine.formatMoney(pl.netProfitMinor),
                        icon = Icons.Outlined.Assessment,
                        valueColor = if (pl.netProfitMinor >= 0L) extra.success else extra.danger,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    KpiTile(
                        label = stringResource(R.string.report_receivables),
                        value = MoneyEngine.formatMoney(r.totalReceivablesMinor),
                        icon = Icons.Outlined.Payments,
                        valueColor = extra.warning,
                        modifier = Modifier.weight(1f)
                    )
                    KpiTile(
                        label = stringResource(R.string.report_payables),
                        value = MoneyEngine.formatMoney(r.totalPayablesMinor),
                        icon = Icons.Filled.TrendingDown,
                        valueColor = extra.danger,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
            item {
                GlassCard(padding = PaddingValues(16.dp)) {
                    SectionHeader(stringResource(R.string.tab_reports))
                    Spacer(Modifier.height(8.dp))
                    SummaryRow(stringResource(R.string.report_total_sales), MoneyEngine.formatMoney(pl.totalSalesMinor))
                    SummaryRow(stringResource(R.string.report_refunds), "-${MoneyEngine.formatMoney(pl.refundsMinor)}")
                    SummaryRow(stringResource(R.string.report_net_sales), MoneyEngine.formatMoney(pl.netSalesMinor), bold = true)
                    HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp))
                    SummaryRow(stringResource(R.string.report_cogs), "-${MoneyEngine.formatMoney(pl.cogsMinor)}")
                    SummaryRow(stringResource(R.string.report_gross_profit), MoneyEngine.formatMoney(pl.grossProfitMinor), bold = true)
                    SummaryRow(stringResource(R.string.report_op_expenses), "-${MoneyEngine.formatMoney(pl.operatingExpensesMinor)}")
                    HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp))
                    SummaryRow(stringResource(R.string.report_net_profit), MoneyEngine.formatMoney(pl.netProfitMinor), bold = true)
                }
            }
            item {
                GlassCard(padding = PaddingValues(16.dp)) {
                    SectionHeader(stringResource(R.string.report_cash_flow))
                    Spacer(Modifier.height(8.dp))
                    SummaryRow(stringResource(R.string.report_cash_in), MoneyEngine.formatMoney(r.cashInflowMinor))
                    SummaryRow(stringResource(R.string.report_cash_out), "-${MoneyEngine.formatMoney(r.cashOutflowMinor)}")
                    SummaryRow(stringResource(R.string.report_supplier_payments), MoneyEngine.formatMoney(r.supplierPaymentsMinor))
                    HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp))
                    SummaryRow(stringResource(R.string.report_net_cash_flow), MoneyEngine.formatMoney(r.netCashFlowMinor), bold = true)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AccountsSubTab(
    container: NexoraAppContainer,
    accounts: List<FinancialAccountEntity>,
    transactions: List<AccountTransactionEntity>,
    onMessage: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    val totalBal = remember(accounts) { accounts.fold(0L) { acc, a -> MoneyEngine.addExact(acc, a.currentBalanceMinor) } }
    var showAddAcct by remember { mutableStateOf(false) }
    var showTransfer by remember { mutableStateOf(false) }
    var showIncome by remember { mutableStateOf(false) }
    var reconciling by remember { mutableStateOf<FinancialAccountEntity?>(null) }
    val acctMap = remember(accounts) { accounts.associateBy { it.id } }
    val dateFmt = remember { SimpleDateFormat("MM-dd HH:mm", Locale.US) }

    Scaffold(
        containerColor = Color.Transparent,
        floatingActionButton = {
            FloatingActionButton(
                onClick = { showAddAcct = true },
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary
            ) { Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.account_add)) }
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(innerPadding).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(top = 8.dp, bottom = 88.dp)
        ) {
            item {
                KpiTile(
                    label = stringResource(R.string.account_total_balance),
                    value = MoneyEngine.formatMoney(totalBal),
                    icon = Icons.Filled.AccountBalanceWallet,
                    valueColor = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.fillMaxWidth()
                )
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(onClick = { showTransfer = true }, enabled = accounts.size >= 2, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Outlined.SwapHoriz, contentDescription = null)
                        Text(" ${stringResource(R.string.action_transfer)}", maxLines = 1)
                    }
                    OutlinedButton(onClick = { showIncome = true }, enabled = accounts.isNotEmpty(), modifier = Modifier.weight(1f)) {
                        Text(stringResource(R.string.account_income), maxLines = 1)
                    }
                }
            }
            items(accounts, key = { it.id }) { acct ->
                GlassCard(padding = PaddingValues(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(acct.name, style = MaterialTheme.typography.titleMedium)
                            Text(
                                "${acct.type}${if (acct.accountNumber.isNotBlank()) " • ${acct.accountNumber}" else ""}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            Text(
                                MoneyEngine.formatMoney(acct.currentBalanceMinor),
                                style = MaterialTheme.typography.titleMedium.tabular().copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.primary
                            )
                            TextButton(onClick = { reconciling = acct }) {
                                Text(stringResource(R.string.action_reconcile))
                            }
                        }
                    }
                }
            }
            item { SectionHeader(stringResource(R.string.account_transactions)) }
            items(transactions.take(40), key = { it.id }) { t ->
                val isIn = t.direction == TransactionDirection.IN
                GlassCard(padding = PaddingValues(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(t.description.ifBlank { t.txnType }, style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "${acctMap[t.accountId]?.name.orEmpty()} • ${t.txnType} • ${dateFmt.format(Date(t.occurredAtEpochMs))}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Text(
                            "${if (isIn) "+" else "-"}${MoneyEngine.formatMoney(t.amountMinor)}",
                            style = MaterialTheme.typography.titleSmall.tabular().copy(fontWeight = FontWeight.Bold),
                            color = if (isIn) LocalNexoraColors.current.success else LocalNexoraColors.current.danger
                        )
                    }
                }
            }
        }
    }

    if (showAddAcct) {
        var name by remember { mutableStateOf("") }
        var number by remember { mutableStateOf("") }
        var openText by remember { mutableStateOf("0") }
        AlertDialog(
            onDismissRequest = { showAddAcct = false },
            title = { Text(stringResource(R.string.account_add)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text(stringResource(R.string.account_name)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = number, onValueChange = { number = it }, label = { Text(stringResource(R.string.account_number)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = openText, onValueChange = { openText = it.filter { c -> c.isDigit() } }, label = { Text(stringResource(R.string.account_opening)) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true, modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                Button(onClick = {
                    scope.launch {
                        when (val res = container.financeRepo.saveAccount(null, name, AccountType.BANK, number, MoneyEngine.parseMoneyMinor(openText) ?: 0L)) {
                            is NexoraResult.Success -> showAddAcct = false
                            is NexoraResult.Failure -> onMessage(res.error.debugMessage)
                        }
                    }
                }) { Text(stringResource(R.string.action_save)) }
            },
            dismissButton = { TextButton(onClick = { showAddAcct = false }) { Text(stringResource(R.string.action_cancel)) } }
        )
    }

    if (showTransfer && accounts.size >= 2) {
        var fromId by remember { mutableStateOf(accounts[0].id) }
        var toId by remember { mutableStateOf(accounts[1].id) }
        var amtText by remember { mutableStateOf("") }
        var note by remember { mutableStateOf("") }
        var fromExp by remember { mutableStateOf(false) }
        var toExp by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { showTransfer = false },
            title = { Text(stringResource(R.string.action_transfer)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ExposedDropdownMenuBox(expanded = fromExp, onExpandedChange = { fromExp = !fromExp }) {
                        OutlinedTextField(value = accounts.firstOrNull { it.id == fromId }?.name.orEmpty(), onValueChange = {}, readOnly = true, label = { Text(stringResource(R.string.account_from)) }, trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(fromExp) }, modifier = Modifier.menuAnchor(MenuAnchorType.PrimaryNotEditable).fillMaxWidth())
                        ExposedDropdownMenu(expanded = fromExp, onDismissRequest = { fromExp = false }) {
                            accounts.forEach { a -> DropdownMenuItem(text = { Text(a.name) }, onClick = { fromId = a.id; fromExp = false }) }
                        }
                    }
                    ExposedDropdownMenuBox(expanded = toExp, onExpandedChange = { toExp = !toExp }) {
                        OutlinedTextField(value = accounts.firstOrNull { it.id == toId }?.name.orEmpty(), onValueChange = {}, readOnly = true, label = { Text(stringResource(R.string.account_to)) }, trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(toExp) }, modifier = Modifier.menuAnchor(MenuAnchorType.PrimaryNotEditable).fillMaxWidth())
                        ExposedDropdownMenu(expanded = toExp, onDismissRequest = { toExp = false }) {
                            accounts.forEach { a -> DropdownMenuItem(text = { Text(a.name) }, onClick = { toId = a.id; toExp = false }) }
                        }
                    }
                    OutlinedTextField(value = amtText, onValueChange = { amtText = it.filter { c -> c.isDigit() } }, label = { Text(stringResource(R.string.account_amount)) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = note, onValueChange = { note = it }, label = { Text(stringResource(R.string.pos_note)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                Button(onClick = {
                    val amt = MoneyEngine.parseMoneyMinor(amtText) ?: 0L
                    scope.launch {
                        when (val res = container.financeRepo.transferBetweenAccounts(fromId, toId, amt, note)) {
                            is NexoraResult.Success -> showTransfer = false
                            is NexoraResult.Failure -> onMessage(res.error.debugMessage)
                        }
                    }
                }) { Text(stringResource(R.string.action_confirm)) }
            },
            dismissButton = { TextButton(onClick = { showTransfer = false }) { Text(stringResource(R.string.action_cancel)) } }
        )
    }

    if (showIncome && accounts.isNotEmpty()) {
        var acctId by remember { mutableStateOf(accounts.first().id) }
        var amtText by remember { mutableStateOf("") }
        var desc by remember { mutableStateOf("") }
        var exp by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { showIncome = false },
            title = { Text(stringResource(R.string.account_income)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ExposedDropdownMenuBox(expanded = exp, onExpandedChange = { exp = !exp }) {
                        OutlinedTextField(value = accounts.firstOrNull { it.id == acctId }?.name.orEmpty(), onValueChange = {}, readOnly = true, label = { Text(stringResource(R.string.account_to)) }, trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(exp) }, modifier = Modifier.menuAnchor(MenuAnchorType.PrimaryNotEditable).fillMaxWidth())
                        ExposedDropdownMenu(expanded = exp, onDismissRequest = { exp = false }) {
                            accounts.forEach { a -> DropdownMenuItem(text = { Text(a.name) }, onClick = { acctId = a.id; exp = false }) }
                        }
                    }
                    OutlinedTextField(value = amtText, onValueChange = { amtText = it.filter { c -> c.isDigit() } }, label = { Text(stringResource(R.string.account_amount)) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = desc, onValueChange = { desc = it }, label = { Text(stringResource(R.string.pos_note)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                Button(onClick = {
                    val amt = MoneyEngine.parseMoneyMinor(amtText) ?: 0L
                    scope.launch {
                        when (val res = container.financeRepo.recordAccountIncome(acctId, amt, desc)) {
                            is NexoraResult.Success -> showIncome = false
                            is NexoraResult.Failure -> onMessage(res.error.debugMessage)
                        }
                    }
                }) { Text(stringResource(R.string.action_save)) }
            },
            dismissButton = { TextButton(onClick = { showIncome = false }) { Text(stringResource(R.string.action_cancel)) } }
        )
    }

    reconciling?.let { acct ->
        var stmtText by remember { mutableStateOf(acct.currentBalanceMinor.toString()) }
        var reason by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { reconciling = null },
            title = { Text("${stringResource(R.string.action_reconcile)}: ${acct.name}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SummaryRow(stringResource(R.string.account_total_balance), MoneyEngine.formatMoney(acct.currentBalanceMinor))
                    OutlinedTextField(value = stmtText, onValueChange = { stmtText = it.filter { c -> c.isDigit() || c == '-' } }, label = { Text(stringResource(R.string.account_statement_balance)) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = reason, onValueChange = { reason = it }, label = { Text(stringResource(R.string.stock_reason)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                Button(onClick = {
                    val target = MoneyEngine.parseMoneyMinor(stmtText) ?: acct.currentBalanceMinor
                    scope.launch {
                        when (val res = container.financeRepo.reconcileAccount(acct.id, target, reason)) {
                            is NexoraResult.Success -> reconciling = null
                            is NexoraResult.Failure -> onMessage(res.error.debugMessage)
                        }
                    }
                }) { Text(stringResource(R.string.action_confirm)) }
            },
            dismissButton = { TextButton(onClick = { reconciling = null }) { Text(stringResource(R.string.action_cancel)) } }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ExpensesSubTab(
    container: NexoraAppContainer,
    accounts: List<FinancialAccountEntity>,
    categories: List<ExpenseCategoryEntity>,
    expenses: List<OperatingExpenseEntity>,
    onMessage: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    var showAdd by remember { mutableStateOf(false) }
    val catMap = remember(categories) { categories.associateBy { it.id } }
    val acctMap = remember(accounts) { accounts.associateBy { it.id } }
    val dateFmt = remember { SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US) }

    Scaffold(
        containerColor = Color.Transparent,
        floatingActionButton = {
            FloatingActionButton(
                onClick = { showAdd = true },
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary
            ) { Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.expense_add)) }
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(innerPadding).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(top = 8.dp, bottom = 88.dp)
        ) {
            item {
                GlassCard(padding = PaddingValues(12.dp)) {
                    Text(
                        stringResource(R.string.expense_note_isolation),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            if (expenses.isEmpty()) {
                item { NexoraEmptyState(icon = Icons.Outlined.ReceiptLong, message = stringResource(R.string.expense_empty)) }
            } else {
                items(expenses, key = { it.id }) { exp ->
                    GlassCard(padding = PaddingValues(14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(exp.title, style = MaterialTheme.typography.titleMedium)
                                Text(
                                    "${catMap[exp.categoryId]?.name.orEmpty()} • ${acctMap[exp.accountId]?.name.orEmpty()} • ${dateFmt.format(Date(exp.expenseAtEpochMs))}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Text(
                                "-${MoneyEngine.formatMoney(exp.amountMinor)}",
                                style = MaterialTheme.typography.titleMedium.tabular().copy(fontWeight = FontWeight.Bold),
                                color = LocalNexoraColors.current.danger
                            )
                        }
                    }
                }
            }
        }
    }

    if (showAdd && accounts.isNotEmpty() && categories.isNotEmpty()) {
        var title by remember { mutableStateOf("") }
        var amtText by remember { mutableStateOf("") }
        var note by remember { mutableStateOf("") }
        var catId by remember { mutableStateOf(categories.first().id) }
        var acctId by remember { mutableStateOf(accounts.first().id) }
        var catExp by remember { mutableStateOf(false) }
        var acctExp by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { showAdd = false },
            title = { Text(stringResource(R.string.expense_add)) },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text(stringResource(R.string.expense_title)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = amtText, onValueChange = { amtText = it.filter { c -> c.isDigit() } }, label = { Text(stringResource(R.string.account_amount)) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true, modifier = Modifier.fillMaxWidth())
                    ExposedDropdownMenuBox(expanded = catExp, onExpandedChange = { catExp = !catExp }) {
                        OutlinedTextField(value = catMap[catId]?.name.orEmpty(), onValueChange = {}, readOnly = true, label = { Text(stringResource(R.string.expense_category)) }, trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(catExp) }, modifier = Modifier.menuAnchor(MenuAnchorType.PrimaryNotEditable).fillMaxWidth())
                        ExposedDropdownMenu(expanded = catExp, onDismissRequest = { catExp = false }) {
                            categories.forEach { c -> DropdownMenuItem(text = { Text(c.name) }, onClick = { catId = c.id; catExp = false }) }
                        }
                    }
                    ExposedDropdownMenuBox(expanded = acctExp, onExpandedChange = { acctExp = !acctExp }) {
                        OutlinedTextField(value = acctMap[acctId]?.name.orEmpty(), onValueChange = {}, readOnly = true, label = { Text(stringResource(R.string.stock_payment_account)) }, trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(acctExp) }, modifier = Modifier.menuAnchor(MenuAnchorType.PrimaryNotEditable).fillMaxWidth())
                        ExposedDropdownMenu(expanded = acctExp, onDismissRequest = { acctExp = false }) {
                            accounts.forEach { a -> DropdownMenuItem(text = { Text(a.name) }, onClick = { acctId = a.id; acctExp = false }) }
                        }
                    }
                    OutlinedTextField(value = note, onValueChange = { note = it }, label = { Text(stringResource(R.string.pos_note)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                Button(onClick = {
                    val amt = MoneyEngine.parseMoneyMinor(amtText) ?: 0L
                    scope.launch {
                        when (val res = container.financeRepo.recordOperatingExpense(catId, acctId, title, amt, note)) {
                            is NexoraResult.Success -> showAdd = false
                            is NexoraResult.Failure -> onMessage(res.error.debugMessage)
                        }
                    }
                }) { Text(stringResource(R.string.action_save)) }
            },
            dismissButton = { TextButton(onClick = { showAdd = false }) { Text(stringResource(R.string.action_cancel)) } }
        )
    }
}

@Composable
private fun ClosingSubTab(
    container: NexoraAppContainer,
    closings: List<DailyClosingEntity>,
    refreshKey: Int,
    onMessage: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    var xReport by remember { mutableStateOf<XReportSnapshot?>(null) }
    var countedText by remember { mutableStateOf("") }
    var varianceNote by remember { mutableStateOf("") }
    val msgSuccess = stringResource(R.string.closing_success)
    val dateFmt = remember { SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US) }

    LaunchedEffect(refreshKey, closings.size) {
        val x = container.financeRepo.generateXReport()
        xReport = x
        if (countedText.isEmpty()) countedText = x.expectedCashMinor.toString()
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(top = 8.dp, bottom = 32.dp)
    ) {
        xReport?.let { x ->
            val counted = MoneyEngine.parseMoneyMinor(countedText) ?: 0L
            val variance = MoneyEngine.subtractExact(counted, x.expectedCashMinor)
            item {
                GlassCard(padding = PaddingValues(16.dp)) {
                    SectionHeader(stringResource(R.string.closing_x_report))
                    Spacer(Modifier.height(8.dp))
                    SummaryRow(stringResource(R.string.report_total_sales), MoneyEngine.formatMoney(x.report.profitLoss.totalSalesMinor))
                    SummaryRow(stringResource(R.string.report_refunds), "-${MoneyEngine.formatMoney(x.report.profitLoss.refundsMinor)}")
                    SummaryRow(stringResource(R.string.report_net_sales), MoneyEngine.formatMoney(x.report.profitLoss.netSalesMinor), bold = true)
                    SummaryRow(stringResource(R.string.report_net_profit), MoneyEngine.formatMoney(x.report.profitLoss.netProfitMinor))
                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                    SummaryRow(stringResource(R.string.closing_expected_cash), MoneyEngine.formatMoney(x.expectedCashMinor), bold = true)
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = countedText,
                        onValueChange = { countedText = it.filter { c -> c.isDigit() } },
                        label = { Text(stringResource(R.string.closing_counted_cash)) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(6.dp))
                    SummaryRow(stringResource(R.string.closing_variance), MoneyEngine.formatMoney(variance), bold = variance != 0L)
                    OutlinedTextField(
                        value = varianceNote,
                        onValueChange = { varianceNote = it },
                        label = { Text(stringResource(R.string.pos_note)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(10.dp))
                    Button(
                        onClick = {
                            scope.launch {
                                when (val res = container.financeRepo.commitZReport(counted, varianceNote)) {
                                    is NexoraResult.Success -> {
                                        varianceNote = ""
                                        countedText = ""
                                        onMessage("$msgSuccess (${res.data.zReportNo})")
                                    }
                                    is NexoraResult.Failure -> onMessage(res.error.debugMessage)
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(stringResource(R.string.closing_z_report))
                    }
                }
            }
        }

        item { SectionHeader(stringResource(R.string.closing_history)) }
        if (closings.isEmpty()) {
            item { NexoraEmptyState(message = stringResource(R.string.closing_empty)) }
        } else {
            items(closings, key = { it.id }) { z ->
                GlassCard(padding = PaddingValues(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(z.zReportNo, style = MaterialTheme.typography.titleMedium.tabular())
                            Text(dateFmt.format(Date(z.closedAtEpochMs)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            Text(MoneyEngine.formatMoney(z.netSalesMinor), style = MaterialTheme.typography.titleSmall.tabular().copy(fontWeight = FontWeight.Bold), color = MaterialTheme.colorScheme.primary)
                            Text(
                                "${stringResource(R.string.closing_variance)}: ${MoneyEngine.formatMoney(z.varianceMinor)}",
                                style = MaterialTheme.typography.labelSmall.tabular(),
                                color = if (z.varianceMinor == 0L) LocalNexoraColors.current.success else LocalNexoraColors.current.warning
                            )
                        }
                    }
                }
            }
        }
    }
}
