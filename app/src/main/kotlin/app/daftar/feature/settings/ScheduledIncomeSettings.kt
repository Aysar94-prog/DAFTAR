package app.daftar.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.daftar.R
import app.daftar.domain.Outcome
import app.daftar.domain.money.AmountParser
import app.daftar.domain.money.Currency
import app.daftar.domain.schedule.IncomeFrequency
import app.daftar.domain.time.AppClock
import app.daftar.root.LedgerGraph
import app.daftar.designsystem.DaftarCard
import app.daftar.work.ScheduledIncomeConfig
import app.daftar.work.ScheduledIncomeCoordinator
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneOffset
import java.time.Instant
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

data class ScheduledIncomeUiState(val config: ScheduledIncomeConfig? = null, val defaultCurrency: Currency = Currency.JOD, val today: LocalDate = LocalDate.of(2026, 1, 1), val ready: Boolean = false, val error: Int? = null)

@HiltViewModel
class ScheduledIncomeSettingsViewModel @Inject constructor(
    private val graph: LedgerGraph,
    private val coordinator: ScheduledIncomeCoordinator,
    private val clock: AppClock,
) : ViewModel() {
    private val _state = MutableStateFlow(ScheduledIncomeUiState())
    val state: StateFlow<ScheduledIncomeUiState> = _state

    init { viewModelScope.launch { refresh() } }

    private suspend fun refresh(error: Int? = null) {
        val currencies = graph.db.currencyDao().observeAll().first()
        val default = Currency.fromCode(currencies.firstOrNull { it.isDefault }?.code ?: "JOD") ?: Currency.JOD
        _state.value = ScheduledIncomeUiState(coordinator.current(), default, clock.today(), true, error)
    }

    fun save(amountText: String, frequency: IncomeFrequency, nextDate: LocalDate, overrideAmount: String, overrideDate: LocalDate?) = viewModelScope.launch {
        val currency = _state.value.config?.currency?.let(Currency::fromCode) ?: _state.value.defaultCurrency
        val amount = AmountParser.parse(amountText, currency)
        if (amount !is Outcome.Ok) { _state.value = _state.value.copy(error = R.string.salary_amount_error); return@launch }
        if (nextDate.isBefore(clock.today())) { _state.value = _state.value.copy(error = R.string.salary_date_error); return@launch }
        val adjustment = if (overrideAmount.isBlank()) null else when (val parsed = AmountParser.parse(overrideAmount, currency)) {
            is Outcome.Ok -> parsed.value.minor
            is Outcome.Err -> { _state.value = _state.value.copy(error = R.string.salary_override_error); return@launch }
        }
        if (overrideDate != null && !sameOccurrencePeriod(nextDate, overrideDate, frequency)) {
            _state.value = _state.value.copy(error = R.string.salary_override_period_error); return@launch
        }
        if (adjustment != null && adjustment <= 0) { _state.value = _state.value.copy(error = R.string.salary_override_error); return@launch }
        coordinator.save(ScheduledIncomeConfig(amount.value.minor, currency.code, frequency, nextDate,
            overrideDate = overrideDate, overrideAmountMinor = adjustment))
        refresh(R.string.salary_saved)
    }

    fun setEnabled(enabled: Boolean) = viewModelScope.launch {
        val current = _state.value.config ?: return@launch
        coordinator.save(current.copy(active = enabled))
        refresh(if (enabled) R.string.salary_enabled else R.string.salary_disabled)
    }

    private fun sameOccurrencePeriod(base: LocalDate, changed: LocalDate, frequency: IncomeFrequency): Boolean = when (frequency) {
        IncomeFrequency.WEEKLY -> !changed.isBefore(base) && changed.isBefore(base.plusWeeks(1))
        IncomeFrequency.MONTHLY -> YearMonth.from(base) == YearMonth.from(changed)
        IncomeFrequency.YEARLY -> base.year == changed.year
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScheduledIncomeCard(viewModel: ScheduledIncomeSettingsViewModel) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val today = state.today
    val config = state.config
    val salaryCurrency = config?.currency?.let(Currency::fromCode) ?: state.defaultCurrency
    var amount by rememberSaveable(config) { mutableStateOf(config?.amountMinor?.let { app.daftar.domain.money.Money(it, salaryCurrency).toMajor().toPlainString() } ?: "") }
    var frequency by rememberSaveable(config) { mutableStateOf(config?.frequency ?: IncomeFrequency.MONTHLY) }
    var nextDateText by rememberSaveable(config) { mutableStateOf(config?.nextDate()?.toString() ?: today.toString()) }
    var overrideAmount by rememberSaveable(config) { mutableStateOf(config?.overrideAmountMinor?.let { app.daftar.domain.money.Money(it, salaryCurrency).toMajor().toPlainString() } ?: "") }
    var overrideDateText by rememberSaveable(config) { mutableStateOf(config?.overrideDate?.toString().orEmpty()) }
    var picker by remember { mutableStateOf<String?>(null) }
    var pickerValue by remember { mutableStateOf(today) }
    DaftarCard(title = stringResource(R.string.salary_schedule_title)) {
        Text(stringResource(R.string.salary_schedule_description), style = MaterialTheme.typography.bodyMedium)
        OutlinedTextField(amount, { amount = it }, label = { Text(stringResource(R.string.salary_amount)) }, singleLine = true,
            modifier = Modifier.fillMaxWidth().testTag("salary_amount"))
        Text(stringResource(R.string.salary_currency, salaryCurrency.code), modifier = Modifier.testTag("salary_currency"))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            IncomeFrequency.entries.forEach { value ->
                FilterChip(frequency == value, { frequency = value }, label = { Text(stringResource(when(value) {
                    IncomeFrequency.MONTHLY -> R.string.salary_monthly
                    IncomeFrequency.WEEKLY -> R.string.salary_weekly
                    IncomeFrequency.YEARLY -> R.string.salary_yearly
                })) }, modifier = Modifier.heightIn(min = 48.dp).testTag("salary_frequency_${value.name}"))
            }
        }
        TextButton(onClick = { picker = "base"; pickerValue = runCatching { LocalDate.parse(nextDateText) }.getOrDefault(today) }, modifier = Modifier.testTag("salary_next_date")) {
            Text(stringResource(R.string.salary_next_date_label, nextDateText))
        }
        Text(stringResource(R.string.salary_one_time_change), style = MaterialTheme.typography.titleSmall)
        OutlinedTextField(overrideAmount, { overrideAmount = it }, label = { Text(stringResource(R.string.salary_override_amount)) }, singleLine = true,
            modifier = Modifier.fillMaxWidth().testTag("salary_override_amount"))
        TextButton(onClick = { picker = "override"; pickerValue = runCatching { LocalDate.parse(overrideDateText.ifBlank { nextDateText }) }.getOrDefault(today) }, modifier = Modifier.testTag("salary_override_date")) {
            Text(stringResource(R.string.salary_override_date_label, overrideDateText.ifBlank { stringResource(R.string.salary_unchanged) }))
        }
        TextButton(onClick = { overrideAmount = ""; overrideDateText = "" }, modifier = Modifier.testTag("salary_clear_override")) {
            Text(stringResource(R.string.salary_clear_override))
        }
        if (config != null) Row(verticalAlignment = Alignment.CenterVertically) {
            Switch(checked = config.active, onCheckedChange = viewModel::setEnabled, modifier = Modifier.testTag("salary_enabled"))
            Text(stringResource(if (config.active) R.string.salary_enabled else R.string.salary_disabled))
        }
        state.error?.let { Text(stringResource(it), color = if (it == R.string.salary_saved || it == R.string.salary_enabled || it == R.string.salary_disabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error, modifier = Modifier.testTag("salary_message")) }
        TextButton(onClick = { viewModel.save(amount, frequency, runCatching { LocalDate.parse(nextDateText) }.getOrDefault(today.minusDays(1)), overrideAmount, runCatching { LocalDate.parse(overrideDateText) }.getOrNull()) }, enabled = state.ready,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("salary_save")) { Text(stringResource(R.string.action_save)) }
    }
    picker?.let { target ->
        val datePicker = rememberDatePickerState(initialSelectedDateMillis = pickerValue.atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli())
        DatePickerDialog(onDismissRequest = { picker = null }, confirmButton = {
            TextButton(onClick = {
                datePicker.selectedDateMillis?.let { millis ->
                    val value = Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate()
                    if (target == "base") nextDateText = value.toString() else overrideDateText = value.toString()
                }
                picker = null
            }) { Text(stringResource(R.string.action_ok)) }
        }, dismissButton = { TextButton(onClick = { picker = null }) { Text(stringResource(R.string.action_cancel)) } }) { DatePicker(state = datePicker) }
    }
}
