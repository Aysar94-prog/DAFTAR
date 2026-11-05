package app.daftar.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.daftar.R
import app.daftar.data.db.ObligationSeriesEntity
import app.daftar.designsystem.DaftarCard
import app.daftar.domain.money.Currency
import app.daftar.domain.money.Money
import app.daftar.root.LedgerGraph
import app.daftar.ui.formatMoney
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

@HiltViewModel
class ScheduledBillsViewModel @Inject constructor(private val graph: LedgerGraph) : ViewModel() {
    private val _series = MutableStateFlow<List<ObligationSeriesEntity>>(emptyList())
    val series: StateFlow<List<ObligationSeriesEntity>> = _series

    fun refresh() = viewModelScope.launch { _series.value = graph.db.obligationDao().seriesByType("BILL") }
    suspend fun firstOpenObligation(seriesId: String): String? = graph.db.obligationDao().bySeries(seriesId)
        .firstOrNull { it.status == "PENDING" || it.status == "POSTPONED" }?.id
}

@Composable
fun SchedulesSettingsScreen(viewModel: ScheduledBillsViewModel, onBack: () -> Unit, onAddBill: () -> Unit, onOpenObligation: (String) -> Unit) {
    var selected by rememberSaveable { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val bills by viewModel.series.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { viewModel.refresh() }
    Surface(Modifier.fillMaxSize().testTag("screen_schedules_settings")) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            TextButton(onClick = if (selected.isEmpty()) onBack else { { selected = "" } }) {
                Text(stringResource(if (selected.isEmpty()) R.string.action_back else R.string.action_back))
            }
            Text(stringResource(R.string.schedules_settings_title), style = MaterialTheme.typography.titleLarge)
            when (selected) {
                "INCOME" -> ScheduledIncomeCard(androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel())
                "EXPENSE" -> {
                    TextButton(onClick = onAddBill, modifier = Modifier.testTag("schedules_add_bill")) {
                        Text(stringResource(R.string.schedules_add_bill))
                    }
                    if (bills.isEmpty()) Text(stringResource(R.string.schedules_bill_empty))
                    bills.forEach { series ->
                        val currency = Currency.fromCode(series.currency)
                        DaftarCard(title = series.title, modifier = Modifier.testTag("scheduled_bill_${series.id}")) {
                            if (currency != null) Text(stringResource(R.string.schedules_bill_card, formatMoney(Money(series.amountMinor, currency)), series.count,
                                stringResource(if (series.frequency == "WEEKLY") R.string.frequency_weekly else R.string.frequency_monthly)))
                            TextButton(onClick = {
                                scope.launch { viewModel.firstOpenObligation(series.id)?.let(onOpenObligation) }
                            }) { Text(stringResource(R.string.schedules_bill_view, series.firstDueDate)) }
                        }
                    }
                }
                else -> {
                    Text(stringResource(R.string.schedules_choose_type), style = MaterialTheme.typography.titleMedium)
                    Button(onClick = { selected = "INCOME" }, modifier = Modifier.fillMaxWidth().testTag("schedules_choose_income")) {
                        Text(stringResource(R.string.schedules_income))
                    }
                    OutlinedButton(onClick = { selected = "EXPENSE" }, modifier = Modifier.fillMaxWidth().testTag("schedules_choose_expense")) {
                        Text(stringResource(R.string.schedules_expense))
                    }
                }
            }
        }
    }
}
