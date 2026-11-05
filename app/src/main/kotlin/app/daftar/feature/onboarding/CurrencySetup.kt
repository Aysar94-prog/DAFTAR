package app.daftar.feature.onboarding

import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.daftar.R
import app.daftar.designsystem.PrimaryBottomButton
import app.daftar.domain.Outcome
import app.daftar.domain.money.AmountParser
import app.daftar.domain.money.Currency
import app.daftar.domain.money.Money
import app.daftar.root.LedgerGraph
import app.daftar.ui.amountErrorText
import app.daftar.ui.currencyName
import dagger.hilt.android.lifecycle.HiltViewModel
import java.util.Locale
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class CurrencySetupState(
    val currency: Currency,
    val amountText: String = "",
    val inDebt: Boolean = false,
    val amountError: AmountParser.Reason? = null,
    val saving: Boolean = false,
    val done: Boolean = false,
)

/**
 * SCR-04 (M02-P03-T01): chooses the default currency and an optional opening balance (DR-15).
 * The opening balance is not a movement. Negative balances use a switch rather than a minus sign.
 */
@HiltViewModel
class CurrencySetupViewModel @Inject constructor(private val graph: LedgerGraph) : ViewModel() {

    private val _state = MutableStateFlow(CurrencySetupState(currency = suggestedCurrency(Locale.getDefault())))
    val state: StateFlow<CurrencySetupState> = _state.asStateFlow()
    private val operationKey = "UI:${UUID.randomUUID()}"

    fun select(currency: Currency) = _state.update { it.copy(currency = currency, amountError = null) }
    fun setAmount(text: String) = _state.update { it.copy(amountText = text, amountError = null) }
    fun setInDebt(value: Boolean) = _state.update { it.copy(inDebt = value) }

    fun finish() {
        val s = _state.value
        if (s.saving) return
        val opening: Money? = if (s.amountText.isBlank()) null else {
            when (val r = AmountParser.parse(s.amountText, s.currency)) {
                is Outcome.Err -> {
                    _state.update { it.copy(amountError = (r.error as? app.daftar.domain.DomainError.InvalidAmount)?.reason) }
                    return
                }
                is Outcome.Ok -> if (s.inDebt) -r.value else r.value
            }
        }
        _state.update { it.copy(saving = true) }
        viewModelScope.launch {
            graph.ops.enableCurrency(s.currency, makeDefault = true)
            if (opening != null) graph.ops.setOpeningBalance(operationKey, opening, graph.clock.today())
            _state.update { it.copy(saving = false, done = true) }
        }
    }

    companion object {
        /** OQ-06 default: currency of the device region when supported, otherwise USD. */
        fun suggestedCurrency(locale: Locale): Currency = when (locale.country) {
            "JO" -> Currency.JOD; "PS", "IL" -> Currency.ILS; "SA" -> Currency.SAR; "AE" -> Currency.AED
            "EG" -> Currency.EGP; "KW" -> Currency.KWD; "QA" -> Currency.QAR; "BH" -> Currency.BHD
            "OM" -> Currency.OMR; "IQ" -> Currency.IQD; "LB" -> Currency.LBP; "SY" -> Currency.SYP
            "MA" -> Currency.MAD; "DZ" -> Currency.DZD; "TN" -> Currency.TND; "LY" -> Currency.LYD
            "SD" -> Currency.SDG; "YE" -> Currency.YER; "MR" -> Currency.MRU; "SO" -> Currency.SOS
            "DJ" -> Currency.DJF; "KM" -> Currency.KMF; "TR" -> Currency.TRY; "GB" -> Currency.GBP
            "DE", "FR", "IT", "ES", "NL", "BE", "AT", "IE", "PT", "FI", "GR" -> Currency.EUR
            else -> Currency.USD
        }
    }
}

@Composable
fun CurrencySetupScreen(viewModel: CurrencySetupViewModel) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    Surface(Modifier.fillMaxSize().testTag("screen_currency_setup")) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        stringResource(R.string.setup_currency_title),
                        style = MaterialTheme.typography.headlineMedium,
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(stringResource(R.string.setup_currency_hint), style = MaterialTheme.typography.bodyMedium)
                }
                LazyColumn(Modifier.height(240.dp).padding(horizontal = 16.dp).selectableGroup()) {
                    items(Currency.entries, key = { it.code }) { c ->
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                .selectable(selected = state.currency == c, role = Role.RadioButton, onClick = { viewModel.select(c) })
                                .padding(vertical = 4.dp).testTag("currency_${c.code}"),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = state.currency == c, onClick = null)
                            Text("${currencyName(c)} (${c.code})", style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
                Column(Modifier.padding(horizontal = 24.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = state.amountText,
                        onValueChange = viewModel::setAmount,
                        label = { Text(stringResource(R.string.setup_opening_label, state.currency.code)) },
                        supportingText = {
                            Text(state.amountError?.let { amountErrorText(it) } ?: stringResource(R.string.setup_opening_hint))
                        },
                        isError = state.amountError != null,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { keyboard?.hide(); focus.clearFocus() }),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("opening_amount"),
                    )
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Switch(checked = state.inDebt, onCheckedChange = viewModel::setInDebt)
                        Text(stringResource(R.string.setup_in_debt), style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
            PrimaryBottomButton(
                text = stringResource(R.string.setup_finish),
                onClick = viewModel::finish,
                enabled = !state.saving,
                modifier = Modifier.testTag("setup_finish"),
            )
        }
    }
}
