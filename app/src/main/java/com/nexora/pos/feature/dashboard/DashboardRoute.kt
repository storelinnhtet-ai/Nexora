package com.nexora.pos.feature.dashboard

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.nexora.pos.core.common.Clock
import com.nexora.pos.core.data.reports.DailySalesReportRepository
import com.nexora.pos.core.data.reports.DashboardRepository
import com.nexora.pos.core.data.reports.DashboardSnapshot
import com.nexora.pos.core.data.reports.PeriodReport
import com.nexora.pos.core.data.reports.ReportPeriodFilter
import com.nexora.pos.core.datastore.NexoraSettings
import com.nexora.pos.core.localization.NexoraHubStrings
import com.nexora.pos.feature.reports.NexoraDashboardReportScreen
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch

sealed interface DashboardUiState {
    data object Loading : DashboardUiState
    data class Ready(
        val snapshot: DashboardSnapshot,
        val periodReport: PeriodReport,
        val selectedFilter: ReportPeriodFilter
    ) : DashboardUiState
    data class Error(val message: String) : DashboardUiState
}

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class DashboardViewModel(
    private val dashboardRepository: DashboardRepository,
    private val reportRepository: DailySalesReportRepository,
    private val clock: Clock
) : ViewModel() {

    private val selectedFilter = MutableStateFlow(ReportPeriodFilter.DAILY)
    private val reloadTrigger = MutableStateFlow(0)
    private val _uiState = MutableStateFlow<DashboardUiState>(DashboardUiState.Loading)
    val uiState: StateFlow<DashboardUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            combine(selectedFilter, reloadTrigger) { filter, _ -> filter }
                .flatMapLatest { filter ->
                    val anchor = clock.nowEpochMs()
                    dashboardRepository.observeDashboard(anchorEpochMs = anchor)
                        .combine(flow { emit(Unit) }) { snap, _ ->
                            val period = when (filter) {
                                ReportPeriodFilter.DAILY -> snap.todayReport
                                ReportPeriodFilter.WEEKLY -> reportRepository.buildWeeklyReport(anchor)
                                ReportPeriodFilter.MONTHLY -> reportRepository.buildMonthlyReport(anchor)
                                ReportPeriodFilter.YEARLY -> reportRepository.buildYearlyReport(anchor)
                                ReportPeriodFilter.CUSTOM -> snap.todayReport
                            }
                            DashboardUiState.Ready(
                                snapshot = snap,
                                periodReport = period,
                                selectedFilter = filter
                            ) as DashboardUiState
                        }
                        .catch { err ->
                            emit(DashboardUiState.Error(err.message ?: "Load failed"))
                        }
                }
                .collect { state -> _uiState.value = state }
        }
    }

    fun selectFilter(filter: ReportPeriodFilter) {
        selectedFilter.value = filter
    }

    fun retry() {
        _uiState.value = DashboardUiState.Loading
        reloadTrigger.value += 1
    }
}

@Composable
fun DashboardRoute(
    viewModel: DashboardViewModel,
    settings: NexoraSettings,
    hubStrings: NexoraHubStrings,
    modifier: Modifier = Modifier
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    when (val current = state) {
        is DashboardUiState.Loading -> {
            Box(
                modifier = modifier.fillMaxSize().testTag("dashboard_loading"),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    CircularProgressIndicator()
                    Text(hubStrings.loading, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        is DashboardUiState.Error -> {
            Box(
                modifier = modifier.fillMaxSize().padding(24.dp).testTag("dashboard_error"),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        "${hubStrings.errorPrefix}: ${current.message}",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Button(
                        onClick = viewModel::retry,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(hubStrings.retry)
                    }
                }
            }
        }
        is DashboardUiState.Ready -> {
            NexoraDashboardReportScreen(
                snapshot = current.snapshot,
                periodReport = current.periodReport,
                selectedFilter = current.selectedFilter,
                isBurmese = settings.languageTag != "en",
                businessName = settings.businessName,
                currencyStyle = settings.currencyDisplayStyle,
                onSelectFilter = viewModel::selectFilter,
                modifier = modifier
            )
        }
    }
}
