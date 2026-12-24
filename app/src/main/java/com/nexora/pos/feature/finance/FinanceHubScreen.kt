package com.nexora.pos.feature.finance

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nexora.pos.app.di.CoreAppContainer
import com.nexora.pos.core.common.NexoraResult
import com.nexora.pos.core.data.receipt.ReceiptTimeFormatter
import com.nexora.pos.core.data.reports.PeriodReport
import com.nexora.pos.core.data.reports.ReportPeriodFilter
import com.nexora.pos.core.database.entity.ExpenseEntity
import com.nexora.pos.core.database.entity.FinancialAccountEntity
import com.nexora.pos.core.datastore.NexoraSettings
import com.nexora.pos.core.domain.model.AccountTxnType
import com.nexora.pos.core.domain.model.AccountType
import com.nexora.pos.core.domain.model.Direction
import com.nexora.pos.core.domain.model.MoneyMinor
import com.nexora.pos.core.export.NexoraCsvExporter
import com.nexora.pos.core.export.NexoraPdfExporter
import com.nexora.pos.core.export.NexoraShareHelper
import com.nexora.pos.core.localization.LocalNexoraStrings
import com.nexora.pos.core.localization.NexoraHubStrings
import com.nexora.pos.core.localization.NexoraPhase10Strings
import kotlinx.coroutines.launch
import java.io.File

@Composable
fun FinanceHubScreen(
    container: CoreAppContainer,
    settings: NexoraSettings,
    hub: NexoraHubStrings,
    onFeedback: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val strings = LocalNexoraStrings.current
    val money: (Long) -> String = { strings.formatMoney(it, settings.currencyDisplayStyle) }

    val accounts by container.financeAccountRepository.allAccounts.collectAsStateWithLifecycle(emptyList())
    val expenseCategories by container.expenseRepository.categories.collectAsStateWithLifecycle(emptyList())
    val expenses by container.expenseRepository.allExpenses.collectAsStateWithLifecycle(emptyList())
    val allTxns by container.database.accountTxnDao().observeAll().collectAsStateWithLifecycle(emptyList())
    val p10 = remember(settings.languageTag) { NexoraPhase10Strings.forLanguage(settings.languageTag) }
    val cancelledExpenseIds = remember(allTxns) {
        allTxns.filter { it.referenceType == "EXPENSE_REVERSAL" }.map { it.referenceId }.toSet()
    }
    val reversedIncomeIds = remember(allTxns) {
        allTxns.filter { it.referenceType == "OTHER_INCOME_REVERSAL" }.map { it.referenceId }.toSet()
    }
    val otherIncomeTxns = remember(allTxns) {
        allTxns.filter { it.txnType == AccountTxnType.OTHER_INCOME.name && it.direction == Direction.IN.name }
    }

    var tabIndex by rememberSaveable { mutableIntStateOf(0) }
    var showAddAccount by remember { mutableStateOf(false) }
    var showTransfer by remember { mutableStateOf(false) }
    var reconcileTarget by remember { mutableStateOf<FinancialAccountEntity?>(null) }
    var showAddExpense by remember { mutableStateOf(false) }
    var editExpenseTarget by remember { mutableStateOf<ExpenseEntity?>(null) }
    var cancelExpenseTarget by remember { mutableStateOf<ExpenseEntity?>(null) }
    var showAddIncome by remember { mutableStateOf(false) }
    var reportFilter by rememberSaveable { mutableStateOf(ReportPeriodFilter.DAILY) }
    var report by remember { mutableStateOf<PeriodReport?>(null) }

    LaunchedEffect(reportFilter, expenses.size) {
        val now = container.clock.nowEpochMs()
        report = when (reportFilter) {
            ReportPeriodFilter.DAILY -> container.dailySalesReportRepository.buildDailyReport(now)
            ReportPeriodFilter.WEEKLY -> container.dailySalesReportRepository.buildWeeklyReport(now)
            ReportPeriodFilter.MONTHLY -> container.dailySalesReportRepository.buildMonthlyReport(now)
            ReportPeriodFilter.YEARLY -> container.dailySalesReportRepository.buildYearlyReport(now)
            ReportPeriodFilter.CUSTOM -> container.dailySalesReportRepository.buildDailyReport(now)
        }
    }

    Surface(modifier = modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 840.dp)
                .padding(horizontal = 16.dp, vertical = 8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                listOf(hub.tabAccounts, hub.tabExpensesIncome, hub.tabPeriodReports, p10.tabClosing).forEachIndexed { idx, label ->
                    FilterChip(
                        selected = tabIndex == idx,
                        onClick = { tabIndex = idx },
                        label = { Text(label) },
                        modifier = Modifier.heightIn(min = 48.dp).testTag("finance_tab_$idx")
                    )
                }
            }

            when (tabIndex) {
                0 -> {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button({ showAddAccount = true }, Modifier.weight(1f).heightIn(min = 48.dp).testTag("finance_add_account")) { Text(hub.addAccount) }
                            OutlinedButton({ showTransfer = true }, Modifier.weight(1f).heightIn(min = 48.dp).testTag("finance_transfer")) { Text(hub.transferFunds) }
                        }
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (accounts.isEmpty()) {
                                item { Text(hub.noAccountsYet, modifier = Modifier.padding(vertical = 20.dp)) }
                            } else {
                                items(accounts, key = { it.id }) { a ->
                                    Card(
                                        modifier = Modifier.fillMaxWidth(),
                                        shape = RoundedCornerShape(12.dp),
                                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                                    ) {
                                        Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                                            Column(Modifier.weight(1f)) {
                                                Text(a.name, fontWeight = FontWeight.SemiBold)
                                                Text("${a.type} ${a.accountNumber}".trim(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            }
                                            Column {
                                                Text(money(a.currentBalanceMinor), fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                                                TextButton({ reconcileTarget = a }, Modifier.heightIn(min = 48.dp)) { Text(hub.reconcileAccount) }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                1 -> {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button({ showAddExpense = true }, Modifier.weight(1f).heightIn(min = 48.dp).testTag("finance_add_expense")) { Text(hub.addExpense) }
                            OutlinedButton({ showAddIncome = true }, Modifier.weight(1f).heightIn(min = 48.dp).testTag("finance_add_income")) { Text(hub.addIncome) }
                        }
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (expenses.isEmpty()) {
                                item { Text(hub.noExpensesYet, modifier = Modifier.padding(vertical = 20.dp)) }
                            } else {
                                items(expenses, key = { it.id }) { e ->
                                    val isCancelled = e.id in cancelledExpenseIds
                                    Card(
                                        modifier = Modifier.fillMaxWidth(),
                                        shape = RoundedCornerShape(12.dp),
                                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                                    ) {
                                        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                                Column(Modifier.weight(1f)) {
                                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                        Text(e.title, fontWeight = FontWeight.SemiBold)
                                                        if (isCancelled) {
                                                            Text(
                                                                p10.expenseCancelledBadge,
                                                                style = MaterialTheme.typography.labelSmall,
                                                                fontWeight = FontWeight.Bold,
                                                                color = MaterialTheme.colorScheme.error
                                                            )
                                                        }
                                                    }
                                                    Text(
                                                        ReceiptTimeFormatter.formatYangon(e.expenseAtEpochMs, settings.dateDisplayFormat, settings.timeDisplayFormat),
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                                    )
                                                }
                                                Text("-${money(e.amountMinor)}", fontWeight = FontWeight.Bold)
                                            }
                                            if (!isCancelled) {
                                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                    TextButton(
                                                        onClick = { editExpenseTarget = e },
                                                        modifier = Modifier.heightIn(min = 48.dp).testTag("expense_edit_${e.id}")
                                                    ) { Text(p10.editExpense) }
                                                    TextButton(
                                                        onClick = { cancelExpenseTarget = e },
                                                        modifier = Modifier.heightIn(min = 48.dp).testTag("expense_cancel_${e.id}")
                                                    ) { Text(p10.cancelExpense, color = MaterialTheme.colorScheme.error) }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            if (otherIncomeTxns.isNotEmpty()) {
                                item {
                                    Text(
                                        p10.otherIncomeHistoryTitle,
                                        fontWeight = FontWeight.Bold,
                                        style = MaterialTheme.typography.titleSmall,
                                        modifier = Modifier.padding(top = 8.dp)
                                    )
                                }
                                items(otherIncomeTxns, key = { "inc_${it.id}" }) { txn ->
                                    val isReversed = txn.id in reversedIncomeIds
                                    Card(
                                        modifier = Modifier.fillMaxWidth(),
                                        shape = RoundedCornerShape(12.dp),
                                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                                    ) {
                                        Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                                            Column(Modifier.weight(1f)) {
                                                Text(txn.description, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodySmall)
                                                Text(
                                                    ReceiptTimeFormatter.formatYangon(txn.occurredAtEpochMs, settings.dateDisplayFormat, settings.timeDisplayFormat),
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                                if (isReversed) {
                                                    Text(p10.expenseCancelledBadge, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.Bold)
                                                }
                                            }
                                            Column {
                                                Text("+${money(txn.amountMinor)}", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                                                if (!isReversed) {
                                                    TextButton(
                                                        onClick = {
                                                            scope.launch {
                                                                val res = container.incomeRepository.reverseOtherIncome(
                                                                    clientRequestId = container.idGenerator.nextId(),
                                                                    originalTxnId = txn.id,
                                                                    reason = "User reversal"
                                                                )
                                                                if (res is NexoraResult.Success) onFeedback(hub.successSaved)
                                                                else if (res is NexoraResult.Failure) onFeedback("${hub.errorPrefix}: ${res.error.safeDetail}")
                                                            }
                                                        },
                                                        modifier = Modifier.heightIn(min = 48.dp)
                                                    ) { Text(p10.reverseIncome, color = MaterialTheme.colorScheme.error) }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                3 -> {
                    DailyClosingSection(
                        container = container,
                        settings = settings,
                        hub = hub,
                        p10 = p10,
                        onFeedback = onFeedback,
                        modifier = Modifier.weight(1f)
                    )
                }
                else -> {
                    LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        item {
                            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf(
                                    ReportPeriodFilter.DAILY to strings.reportsFilterDaily,
                                    ReportPeriodFilter.WEEKLY to strings.reportsFilterWeekly,
                                    ReportPeriodFilter.MONTHLY to strings.reportsFilterMonthly,
                                    ReportPeriodFilter.YEARLY to strings.reportsFilterYearly
                                ).forEach { (f, label) ->
                                    FilterChip(reportFilter == f, { reportFilter = f }, { Text(label) }, Modifier.heightIn(min = 48.dp))
                                }
                            }
                        }
                        report?.let { r ->
                            item {
                                Card(
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(16.dp),
                                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                                ) {
                                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Text("${strings.reportsGrossSales}: ${money(r.grossSalesMinor)}")
                                        Text("${strings.reportsRefunds}: -${money(r.refundsMinor)}")
                                        Text("${strings.reportsNetSales}: ${money(r.netSalesMinor)}", fontWeight = FontWeight.SemiBold)
                                        Text("${strings.reportsGrossProfit}: ${money(r.grossProfitMinor)}", fontWeight = FontWeight.SemiBold)
                                        Text("${strings.reportsOperatingExpenses}: -${money(r.operatingExpensesMinor)}")
                                        Text("${strings.reportsOtherIncome}: ${money(r.otherIncomeMinor)}")
                                        Text("${strings.reportsNetProfit}: ${money(r.netProfitMinor)}", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                                    }
                                }
                            }
                            item {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(
                                        onClick = {
                                            val res = NexoraPdfExporter.exportPeriodReportPdf(context, settings.businessName, reportFilter.name, r)
                                            if (res is NexoraResult.Success) {
                                                context.startActivity(NexoraShareHelper.buildSharePdfIntent(context, res.value, hub.exportPeriodPdf))
                                            } else if (res is NexoraResult.Failure) {
                                                onFeedback("${hub.errorPrefix}: ${res.error.safeDetail}")
                                            }
                                        },
                                        modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                                    ) { Text(hub.exportPeriodPdf) }
                                    OutlinedButton(
                                        onClick = {
                                            val csv = NexoraCsvExporter.exportPeriodReports(listOf(r))
                                            val out = File(context.cacheDir, "exports/nexora_report_${r.filter.name}.csv").apply {
                                                parentFile?.mkdirs()
                                                writeText(csv)
                                            }
                                            context.startActivity(NexoraShareHelper.buildShareCsvIntent(context, out, hub.exportPeriodCsv))
                                        },
                                        modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                                    ) { Text(hub.exportPeriodCsv) }
                                }
                            }
                        }
                        item {
                            OutlinedButton(
                                onClick = {
                                    val catMap = expenseCategories.associate { it.id to it.name }
                                    val acctMap = accounts.associate { it.id to it.name }
                                    val res = NexoraPdfExporter.exportExpenseReportPdf(context, settings.businessName, reportFilter.name, expenses, catMap, acctMap)
                                    if (res is NexoraResult.Success) {
                                        context.startActivity(NexoraShareHelper.buildSharePdfIntent(context, res.value, hub.exportExpensesPdf))
                                    } else if (res is NexoraResult.Failure) {
                                        onFeedback("${hub.errorPrefix}: ${res.error.safeDetail}")
                                    }
                                },
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            ) { Text(hub.exportExpensesPdf) }
                        }
                    }
                }
            }
        }
    }

    if (showAddAccount) {
        var name by remember { mutableStateOf("") }
        var acctNo by remember { mutableStateOf("") }
        var opening by remember { mutableStateOf("0") }
        var type by remember { mutableStateOf(AccountType.BANK) }
        AlertDialog(
            onDismissRequest = { showAddAccount = false },
            title = { Text(hub.addAccount) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(name, { name = it }, label = { Text(hub.name) }, singleLine = true)
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        AccountType.entries.forEach { t ->
                            FilterChip(type == t, { type = t }, { Text(t.name) }, Modifier.heightIn(min = 48.dp))
                        }
                    }
                    OutlinedTextField(acctNo, { acctNo = it }, label = { Text(hub.accountNumber) }, singleLine = true)
                    OutlinedTextField(opening, { opening = it }, label = { Text(hub.openingBalance) }, singleLine = true)
                }
            },
            confirmButton = {
                Button(onClick = {
                    scope.launch {
                        val res = container.financeAccountRepository.saveAccount(null, name, type, acctNo, MoneyMinor.parse(opening) ?: MoneyMinor.ZERO)
                        if (res is NexoraResult.Success) { showAddAccount = false; onFeedback(hub.successSaved) }
                        else if (res is NexoraResult.Failure) onFeedback("${hub.errorPrefix}: ${res.error.safeDetail}")
                    }
                }, Modifier.heightIn(min = 48.dp)) { Text(hub.save) }
            },
            dismissButton = { TextButton({ showAddAccount = false }, Modifier.heightIn(min = 48.dp)) { Text(hub.cancel) } }
        )
    }

    if (showTransfer) {
        var fromId by remember { mutableStateOf(accounts.firstOrNull()?.id) }
        var toId by remember { mutableStateOf(accounts.getOrNull(1)?.id) }
        var amtText by remember { mutableStateOf("0") }
        var note by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showTransfer = false },
            title = { Text(hub.transferFunds) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(hub.fromAccount)
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        accounts.forEach { a -> FilterChip(fromId == a.id, { fromId = a.id }, { Text(a.name) }, Modifier.heightIn(min = 48.dp)) }
                    }
                    Text(hub.toAccount)
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        accounts.forEach { a -> FilterChip(toId == a.id, { toId = a.id }, { Text(a.name) }, Modifier.heightIn(min = 48.dp)) }
                    }
                    OutlinedTextField(amtText, { amtText = it }, label = { Text(hub.amountMmk) }, singleLine = true)
                    OutlinedTextField(note, { note = it }, label = { Text(hub.note) }, singleLine = true)
                }
            },
            confirmButton = {
                Button(onClick = {
                    scope.launch {
                        val f = fromId ?: return@launch
                        val t = toId ?: return@launch
                        val amt = MoneyMinor.parse(amtText) ?: return@launch
                        val res = container.financeAccountRepository.transferBetweenAccounts(container.idGenerator.nextId(), f, t, amt, note)
                        if (res is NexoraResult.Success) { showTransfer = false; onFeedback(hub.successSaved) }
                        else if (res is NexoraResult.Failure) onFeedback("${hub.errorPrefix}: ${res.error.safeDetail}")
                    }
                }, Modifier.heightIn(min = 48.dp)) { Text(hub.save) }
            },
            dismissButton = { TextButton({ showTransfer = false }, Modifier.heightIn(min = 48.dp)) { Text(hub.cancel) } }
        )
    }

    reconcileTarget?.let { acct ->
        var actualText by remember { mutableStateOf(acct.currentBalanceMinor.toString()) }
        var note by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { reconcileTarget = null },
            title = { Text("${hub.reconcileAccount} — ${acct.name}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(actualText, { actualText = it }, label = { Text(hub.actualBalance) }, singleLine = true)
                    OutlinedTextField(note, { note = it }, label = { Text(hub.note) }, singleLine = true)
                }
            },
            confirmButton = {
                Button(onClick = {
                    scope.launch {
                        val actual = MoneyMinor.parse(actualText) ?: return@launch
                        val res = container.financeAccountRepository.reconcileAccount(container.idGenerator.nextId(), acct.id, actual, note)
                        if (res is NexoraResult.Success) { reconcileTarget = null; onFeedback(hub.successSaved) }
                        else if (res is NexoraResult.Failure) onFeedback("${hub.errorPrefix}: ${res.error.safeDetail}")
                    }
                }, Modifier.heightIn(min = 48.dp)) { Text(hub.save) }
            },
            dismissButton = { TextButton({ reconcileTarget = null }, Modifier.heightIn(min = 48.dp)) { Text(hub.cancel) } }
        )
    }

    if (showAddExpense) {
        var title by remember { mutableStateOf("") }
        var amtText by remember { mutableStateOf("0") }
        var catId by remember { mutableStateOf(expenseCategories.firstOrNull()?.id) }
        var acctId by remember { mutableStateOf(accounts.firstOrNull()?.id) }
        AlertDialog(
            onDismissRequest = { showAddExpense = false },
            title = { Text(hub.addExpense) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(title, { title = it }, label = { Text(hub.expenseTitle) }, singleLine = true)
                    OutlinedTextField(amtText, { amtText = it }, label = { Text(hub.amountMmk) }, singleLine = true)
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        expenseCategories.forEach { c -> FilterChip(catId == c.id, { catId = c.id }, { Text(c.name) }, Modifier.heightIn(min = 48.dp)) }
                    }
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        accounts.forEach { a -> FilterChip(acctId == a.id, { acctId = a.id }, { Text(a.name) }, Modifier.heightIn(min = 48.dp)) }
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    scope.launch {
                        val c = catId ?: return@launch
                        val a = acctId ?: return@launch
                        val amt = MoneyMinor.parse(amtText) ?: return@launch
                        val res = container.expenseRepository.recordExpense(container.idGenerator.nextId(), c, a, title, amt)
                        if (res is NexoraResult.Success) { showAddExpense = false; onFeedback(hub.successSaved) }
                        else if (res is NexoraResult.Failure) onFeedback("${hub.errorPrefix}: ${res.error.safeDetail}")
                    }
                }, Modifier.heightIn(min = 48.dp)) { Text(hub.save) }
            },
            dismissButton = { TextButton({ showAddExpense = false }, Modifier.heightIn(min = 48.dp)) { Text(hub.cancel) } }
        )
    }

    if (showAddIncome) {
        var desc by remember { mutableStateOf("") }
        var amtText by remember { mutableStateOf("0") }
        var acctId by remember { mutableStateOf(accounts.firstOrNull()?.id) }
        AlertDialog(
            onDismissRequest = { showAddIncome = false },
            title = { Text(hub.addIncome) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(desc, { desc = it }, label = { Text(hub.incomeDesc) }, singleLine = true)
                    OutlinedTextField(amtText, { amtText = it }, label = { Text(hub.amountMmk) }, singleLine = true)
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        accounts.forEach { a -> FilterChip(acctId == a.id, { acctId = a.id }, { Text(a.name) }, Modifier.heightIn(min = 48.dp)) }
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    scope.launch {
                        val a = acctId ?: return@launch
                        val amt = MoneyMinor.parse(amtText) ?: return@launch
                        val res = container.incomeRepository.recordOtherIncome(container.idGenerator.nextId(), a, amt, desc)
                        if (res is NexoraResult.Success) { showAddIncome = false; onFeedback(hub.successSaved) }
                        else if (res is NexoraResult.Failure) onFeedback("${hub.errorPrefix}: ${res.error.safeDetail}")
                    }
                }, Modifier.heightIn(min = 48.dp)) { Text(hub.save) }
            },
            dismissButton = { TextButton({ showAddIncome = false }, Modifier.heightIn(min = 48.dp)) { Text(hub.cancel) } }
        )
    }

    editExpenseTarget?.let { exp ->
        var title by remember(exp.id) { mutableStateOf(exp.title) }
        var amtText by remember(exp.id) { mutableStateOf(exp.amountMinor.toString()) }
        var note by remember(exp.id) { mutableStateOf(exp.note) }
        var catId by remember(exp.id) { mutableStateOf(exp.categoryId) }
        AlertDialog(
            onDismissRequest = { editExpenseTarget = null },
            title = { Text(p10.editExpense) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(title, { title = it }, label = { Text(hub.expenseTitle) }, singleLine = true)
                    OutlinedTextField(amtText, { amtText = it }, label = { Text(hub.amountMmk) }, singleLine = true)
                    OutlinedTextField(note, { note = it }, label = { Text(hub.note) }, singleLine = true)
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        expenseCategories.forEach { c ->
                            FilterChip(catId == c.id, { catId = c.id }, { Text(c.name) }, Modifier.heightIn(min = 48.dp))
                        }
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    scope.launch {
                        val amt = MoneyMinor.parse(amtText)
                        if (amt == null || amt.value <= 0L) {
                            onFeedback(p10.invalidInput)
                            return@launch
                        }
                        val res = container.expenseRepository.editExpense(
                            clientRequestId = container.idGenerator.nextId(),
                            expenseId = exp.id,
                            categoryId = catId,
                            title = title,
                            amount = amt,
                            note = note
                        )
                        if (res is NexoraResult.Success) { editExpenseTarget = null; onFeedback(hub.successSaved) }
                        else if (res is NexoraResult.Failure) onFeedback("${hub.errorPrefix}: ${res.error.safeDetail}")
                    }
                }, Modifier.heightIn(min = 48.dp).testTag("expense_edit_save")) { Text(hub.save) }
            },
            dismissButton = { TextButton({ editExpenseTarget = null }, Modifier.heightIn(min = 48.dp)) { Text(hub.cancel) } }
        )
    }

    cancelExpenseTarget?.let { exp ->
        var reason by remember(exp.id) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { cancelExpenseTarget = null },
            title = { Text(p10.cancelExpense) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(p10.cancelExpenseConfirm, style = MaterialTheme.typography.bodySmall)
                    Text("${exp.title} — ${money(exp.amountMinor)}", fontWeight = FontWeight.SemiBold)
                    OutlinedTextField(reason, { reason = it }, label = { Text(p10.expenseCancelReason) }, singleLine = true)
                }
            },
            confirmButton = {
                Button(onClick = {
                    scope.launch {
                        val res = container.expenseRepository.cancelExpense(
                            clientRequestId = container.idGenerator.nextId(),
                            expenseId = exp.id,
                            reason = reason
                        )
                        if (res is NexoraResult.Success) { cancelExpenseTarget = null; onFeedback(hub.successSaved) }
                        else if (res is NexoraResult.Failure) onFeedback("${hub.errorPrefix}: ${res.error.safeDetail}")
                    }
                }, Modifier.heightIn(min = 48.dp).testTag("expense_cancel_confirm")) { Text(p10.confirm) }
            },
            dismissButton = { TextButton({ cancelExpenseTarget = null }, Modifier.heightIn(min = 48.dp)) { Text(hub.cancel) } }
        )
    }
}
