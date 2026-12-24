package com.nexora.pos.feature.reports

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountBalance
import androidx.compose.material.icons.outlined.Analytics
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nexora.pos.core.data.reports.DashboardSnapshot
import com.nexora.pos.core.data.reports.PeriodReport
import com.nexora.pos.core.data.reports.ReportPeriodFilter
import com.nexora.pos.core.datastore.CurrencyDisplayStyle
import com.nexora.pos.core.datastore.NexoraSettings
import com.nexora.pos.core.localization.LocalNexoraStrings
import com.nexora.pos.core.localization.ProvideNexoraLocale
import com.nexora.pos.core.theme.NexoraTheme
import com.nexora.pos.core.theme.NexoraThemePalettes

/**
 * White & Gold (Light) / Black & Gold (Dark) tokens retained for Phase 6 caller compatibility.
 */
object NexoraGoldTokens {
    val GoldPrimary = Color(0xFFD4AF37)
    val GoldDark = Color(0xFFB8941F)
    val GoldSoft = Color(0xFFF6E9B2)
    val ObsidianBg = NexoraThemePalettes.ObsidianBg
    val ObsidianSurface = NexoraThemePalettes.ObsidianSurface
    val IvoryBg = NexoraThemePalettes.IvoryBg
    val IvorySurface = NexoraThemePalettes.IvorySurface
}

@Composable
fun NexoraReportsTheme(
    darkTheme: Boolean = false,
    content: @Composable () -> Unit
) {
    NexoraTheme(darkTheme = darkTheme, content = content)
}

@Composable
fun NexoraDashboardReportScreen(
    snapshot: DashboardSnapshot,
    periodReport: PeriodReport,
    selectedFilter: ReportPeriodFilter,
    isBurmese: Boolean = true,
    businessName: String = NexoraSettings.DEFAULT_BUSINESS_NAME,
    currencyStyle: CurrencyDisplayStyle = CurrencyDisplayStyle.SYMBOL_KS,
    onSelectFilter: (ReportPeriodFilter) -> Unit,
    modifier: Modifier = Modifier
) {
    ProvideNexoraLocale(languageTag = if (isBurmese) "my" else "en") {
        val strings = LocalNexoraStrings.current
        val money: (Long) -> String = { strings.formatMoney(it, currencyStyle) }

        Surface(
            modifier = modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background
        ) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 840.dp)
                    .padding(horizontal = 16.dp, vertical = 12.dp)
                    .testTag("reports_dashboard_list"),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item {
                    Text(
                        text = "$businessName — ${strings.reportsHeaderSuffix}",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                }

                item {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val filters = listOf(
                            ReportPeriodFilter.DAILY to strings.reportsFilterDaily,
                            ReportPeriodFilter.WEEKLY to strings.reportsFilterWeekly,
                            ReportPeriodFilter.MONTHLY to strings.reportsFilterMonthly,
                            ReportPeriodFilter.YEARLY to strings.reportsFilterYearly
                        )
                        filters.forEach { (filter, label) ->
                            FilterChip(
                                selected = selectedFilter == filter,
                                onClick = { onSelectFilter(filter) },
                                label = { Text(label) },
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("report_filter_${filter.name.lowercase()}"),
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                    selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
                                )
                            )
                        }
                    }
                }

                // Primary Profit Summary Card
                item {
                    GoldSectionCard(
                        title = strings.reportsProfitLossTitle,
                        icon = Icons.Outlined.Analytics
                    ) {
                        if (periodReport.transactionCount == 0 &&
                            periodReport.refundCount == 0 &&
                            periodReport.operatingExpensesMinor == 0L &&
                            periodReport.otherIncomeMinor == 0L
                        ) {
                            Text(
                                text = strings.reportsEmptyPeriod,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            MetricRow(strings.reportsGrossSales, money(periodReport.grossSalesMinor))
                            MetricRow(strings.reportsOrderDiscounts, "-${money(periodReport.orderDiscountsMinor)}")
                            MetricRow(strings.reportsRefunds, "-${money(periodReport.refundsMinor)}")
                            MetricRow(strings.reportsNetSales, money(periodReport.netSalesMinor), bold = true)
                            MetricRow(strings.reportsNetCogs, "-${money(periodReport.netCogsMinor)}")
                            MetricRow(strings.reportsGrossProfit, money(periodReport.grossProfitMinor), bold = true)
                            MetricRow(strings.reportsOperatingExpenses, "-${money(periodReport.operatingExpensesMinor)}")
                            MetricRow(strings.reportsOtherIncome, money(periodReport.otherIncomeMinor))
                            HorizontalDivider(
                                modifier = Modifier.padding(vertical = 6.dp),
                                color = MaterialTheme.colorScheme.outlineVariant
                            )
                            MetricRow(
                                strings.reportsNetProfit,
                                money(periodReport.netProfitMinor),
                                bold = true,
                                accent = true
                            )
                        }
                    }
                }

                // Payment Breakdown (distinct from P&L Profit)
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        CompactKpiCard(
                            title = strings.reportsCashReceived,
                            value = money(periodReport.cashReceivedMinor),
                            modifier = Modifier.weight(1f)
                        )
                        CompactKpiCard(
                            title = strings.reportsAccountPayments,
                            value = money(periodReport.accountPaymentsMinor),
                            modifier = Modifier.weight(1f)
                        )
                        CompactKpiCard(
                            title = strings.reportsCreditSales,
                            value = money(periodReport.creditSalesIssuedMinor),
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                // Inventory, Receivables & Payables
                item {
                    GoldSectionCard(
                        title = strings.reportsInventoryCreditTitle,
                        icon = Icons.Outlined.Inventory2
                    ) {
                        MetricRow(strings.reportsInventoryValuation, money(snapshot.totalInventoryValuationMinor), bold = true)
                        MetricRow(strings.reportsCustomerCreditDue, money(snapshot.totalCustomerReceivableMinor))
                        MetricRow(strings.reportsSupplierPayableDue, money(snapshot.totalSupplierPayableMinor))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                Icons.Outlined.WarningAmber,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = "${strings.reportsLowStockLabel}: ${snapshot.lowStockProductCount} | " +
                                    "${strings.reportsOutOfStockLabel}: ${snapshot.outOfStockProductCount}",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }

                // Finance Account Balances
                item {
                    GoldSectionCard(
                        title = strings.reportsAccountBalancesTitle,
                        icon = Icons.Outlined.AccountBalance
                    ) {
                        MetricRow(strings.reportsCashAccount, money(snapshot.balances.cashTotalMinor))
                        MetricRow(strings.reportsKbzPayAccount, money(snapshot.balances.kbzPayTotalMinor))
                        MetricRow(strings.reportsWavePayAccount, money(snapshot.balances.wavePayTotalMinor))
                        MetricRow(strings.reportsBankAccounts, money(snapshot.balances.bankTotalMinor))
                        if (snapshot.balances.otherMobileTotalMinor != 0L) {
                            MetricRow(strings.reportsOtherMobileAccounts, money(snapshot.balances.otherMobileTotalMinor))
                        }
                        HorizontalDivider(
                            modifier = Modifier.padding(vertical = 6.dp),
                            color = MaterialTheme.colorScheme.outlineVariant
                        )
                        MetricRow(
                            strings.reportsTotalLiquidity,
                            money(snapshot.balances.grandTotalMinor),
                            bold = true,
                            accent = true
                        )
                    }
                }

                item { Spacer(modifier = Modifier.height(16.dp)) }
            }
        }
    }
}

@Composable
private fun GoldSectionCard(
    title: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    content: @Composable () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            HorizontalDivider(
                modifier = Modifier.padding(vertical = 4.dp),
                color = MaterialTheme.colorScheme.outlineVariant
            )
            content()
        }
    }
}

@Composable
private fun CompactKpiCard(
    title: String,
    value: String,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = value,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun MetricRow(
    label: String,
    value: String,
    bold: Boolean = false,
    accent: Boolean = false
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = if (bold) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = if (bold) FontWeight.Bold else FontWeight.Medium,
            color = if (accent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
        )
    }
}
