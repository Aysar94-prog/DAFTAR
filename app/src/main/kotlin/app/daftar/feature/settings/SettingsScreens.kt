package app.daftar.feature.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.daftar.R
import app.daftar.data.db.OpeningBalanceEntity
import app.daftar.data.db.UserCurrencyEntity
import app.daftar.designsystem.DaftarCard
import app.daftar.domain.Outcome
import app.daftar.domain.money.AmountParser
import app.daftar.domain.money.Currency
import app.daftar.domain.money.Money
import app.daftar.root.LedgerGraph
import app.daftar.ui.currencyName
import app.daftar.ui.formatMoney
import dagger.hilt.android.lifecycle.HiltViewModel
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** SCR-37 (subset for M02-P03): currencies, opening balances, categories, and the data disclosure. */
@Composable
fun SettingsScreen(onBack: () -> Unit, onCurrencies: () -> Unit, onCategories: () -> Unit, onReminders: () -> Unit, onSecurity: () -> Unit = {}, onSchedules: () -> Unit = {}, onExport: () -> Unit = {}, onRestore: () -> Unit = {}) {
    Surface(Modifier.fillMaxSize().testTag("screen_settings")) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            TextButton(onClick = onBack) { Text(stringResource(R.string.action_back)) }
            Text(stringResource(R.string.settings_title), style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
            SettingRow(stringResource(R.string.settings_currencies), Modifier.testTag("settings_currencies"), onCurrencies)
            SettingRow(stringResource(R.string.categories_title), Modifier.testTag("settings_categories"), onCategories)
            SettingRow(stringResource(R.string.settings_reminders), Modifier.testTag("settings_reminders"), onReminders)
            SettingRow(stringResource(R.string.settings_security), Modifier.testTag("settings_security"), onSecurity)
            SettingRow(stringResource(R.string.schedules_settings_entry), Modifier.testTag("settings_schedules"), onSchedules)
            OcrSpaceFallbackCard(androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel())
            val backup: app.daftar.feature.backup.ExportViewModel = androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel()
            val lastExport by backup.lastSuccess.collectAsStateWithLifecycle()
            Text(lastExport?.let { stringResource(R.string.backup_last_export,
                java.time.Instant.ofEpochMilli(it).atZone(java.time.ZoneId.systemDefault()).toLocalDate().toString()) }
                ?: stringResource(R.string.backup_never_exported), modifier = Modifier.testTag("settings_last_export"))
            app.daftar.feature.backup.BackupReminder(onExport)
            SettingRow(stringResource(R.string.backup_title), Modifier.testTag("settings_export"), onExport)
            SettingRow(stringResource(R.string.restore_title), Modifier.testTag("settings_restore"), onRestore)
            app.daftar.feature.backup.AutomaticBackupSettings()
            val storage: app.daftar.feature.documents.DocumentsViewModel = androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel()
            val used by storage.used.collectAsStateWithLifecycle()
            Text(stringResource(R.string.doc_storage,used),modifier=Modifier.testTag("document_storage_used"))
            DaftarCard { Text(stringResource(R.string.settings_local_only)) }
        }
    }
}

data class OcrFallbackUiState(val enabled: Boolean = false, val configured: Boolean = false, val message: Int? = null)

@HiltViewModel
class OcrFallbackSettingsViewModel @Inject constructor(
    private val settings: app.daftar.data.ocr.OcrSpaceSettingsStore,
) : ViewModel() {
    private val _state = kotlinx.coroutines.flow.MutableStateFlow(OcrFallbackUiState())
    val state: StateFlow<OcrFallbackUiState> = _state

    init { refresh() }

    fun saveKey(value: String) = viewModelScope.launch {
        val saved = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { settings.saveApiKey(value) }
        refreshState(if (saved) R.string.ocr_api_key_saved else R.string.ocr_api_key_error)
    }

    fun setEnabled(enabled: Boolean) = viewModelScope.launch {
        val saved = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { settings.setEnabled(enabled) }
        refreshState(if (saved) null else R.string.ocr_api_key_required)
    }

    fun clearKey() = viewModelScope.launch {
        val saved = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { settings.clearApiKey() }
        refreshState(if (saved) R.string.ocr_api_key_removed else R.string.ocr_api_key_error)
    }

    private fun refresh() = viewModelScope.launch { refreshState(null) }
    private suspend fun refreshState(message: Int?) {
        val config = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { settings.read() }
        _state.value = OcrFallbackUiState(config.enabled, config.configured, message)
    }
}

@Composable
private fun OcrSpaceFallbackCard(viewModel: OcrFallbackSettingsViewModel) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var key by rememberSaveable { mutableStateOf("") }
    DaftarCard(title = stringResource(R.string.ocr_api_title)) {
        Text(stringResource(R.string.ocr_api_disclosure), style = MaterialTheme.typography.bodyMedium)
        Row(verticalAlignment = Alignment.CenterVertically) {
            androidx.compose.material3.Switch(
                checked = state.enabled,
                enabled = state.configured,
                onCheckedChange = viewModel::setEnabled,
                modifier = Modifier.testTag("ocr_api_enabled"),
            )
            Text(stringResource(if (state.enabled) R.string.ocr_api_enabled else R.string.ocr_api_disabled))
        }
        OutlinedTextField(
            value = key,
            onValueChange = { key = it },
            singleLine = true,
            label = { Text(stringResource(R.string.ocr_api_key_label)) },
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier.fillMaxWidth().testTag("ocr_api_key"),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { viewModel.saveKey(key); key = "" }, enabled = key.isNotBlank(), modifier = Modifier.testTag("ocr_api_save_key")) {
                Text(stringResource(R.string.action_save))
            }
            if (state.configured) TextButton(onClick = viewModel::clearKey, modifier = Modifier.testTag("ocr_api_clear_key")) {
                Text(stringResource(R.string.ocr_api_remove_key))
            }
        }
        if (state.configured) Text(stringResource(R.string.ocr_api_key_configured), style = MaterialTheme.typography.labelMedium)
        state.message?.let { Text(stringResource(it), style = MaterialTheme.typography.labelMedium) }
    }
}

@Composable
private fun SettingRow(text: String, modifier: Modifier, onClick: () -> Unit) {
    Text(text, style = MaterialTheme.typography.bodyLarge, modifier = modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 12.dp))
}

data class CurrencySettingsState(
    val enabled: List<UserCurrencyEntity> = emptyList(),
    val openings: Map<String, OpeningBalanceEntity> = emptyMap(),
)

/** Currencies and opening balances (DR-15/16). Changes to the opening balance are kept in history. */
@HiltViewModel
class CurrencySettingsViewModel @Inject constructor(private val graph: LedgerGraph) : ViewModel() {
    val state: StateFlow<CurrencySettingsState> = combine(
        graph.db.currencyDao().observeAll(), graph.db.openingBalanceDao().observeAll(),
    ) { cur, open -> CurrencySettingsState(cur, open.associateBy { it.currency }) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CurrencySettingsState())

    fun enable(c: Currency) = viewModelScope.launch { graph.ops.enableCurrency(c, makeDefault = false) }
    fun makeDefault(c: Currency) = viewModelScope.launch { graph.ops.enableCurrency(c, makeDefault = true) }

    /** Returns null on success or the parse error. Negative balances use the in-debt flag. */
    fun setOpening(c: Currency, text: String, inDebt: Boolean, onResult: (AmountParser.Reason?) -> Unit) {
        when (val r = AmountParser.parse(text, c)) {
            is Outcome.Err -> onResult((r.error as? app.daftar.domain.DomainError.InvalidAmount)?.reason)
            is Outcome.Ok -> viewModelScope.launch {
                val amount: Money = if (inDebt) -r.value else r.value
                graph.ops.setOpeningBalance("UI:${UUID.randomUUID()}", amount, graph.clock.today())
                onResult(null)
            }
        }
    }
}

@Composable
fun CurrencySettingsScreen(viewModel: CurrencySettingsViewModel, onBack: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var adding by rememberSaveable { mutableStateOf(false) }
    Surface(Modifier.fillMaxSize().testTag("screen_currencies")) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            TextButton(onClick = onBack) { Text(stringResource(R.string.action_back)) }
            Text(stringResource(R.string.settings_currencies), style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
            state.enabled.forEach { entity ->
                val c = Currency.fromCode(entity.code) ?: return@forEach
                OpeningBalanceCard(c, entity.isDefault, state.openings[c.code], viewModel)
            }
            TextButton(onClick = { adding = !adding }) { Text(stringResource(R.string.settings_add_currency)) }
            if (adding) {
                val enabledCodes = state.enabled.map { it.code }.toSet()
                Currency.entries.filter { it.code !in enabledCodes }.forEach { c ->
                    Text("${currencyName(c)} (${c.code})", modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { viewModel.enable(c); adding = false }.padding(8.dp))
                }
            }
        }
    }
}

@Composable
private fun OpeningBalanceCard(c: Currency, isDefault: Boolean, opening: OpeningBalanceEntity?, vm: CurrencySettingsViewModel) {
    var text by rememberSaveable(c.code) { mutableStateOf("") }
    var inDebt by rememberSaveable(c.code) { mutableStateOf(false) }
    var error by rememberSaveable(c.code) { mutableStateOf<AmountParser.Reason?>(null) }
    DaftarCard(title = "${currencyName(c)} (${c.code})") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            RadioButton(selected = isDefault, onClick = { vm.makeDefault(c) })
            Text(stringResource(R.string.settings_default_currency))
        }
        Text(stringResource(R.string.settings_opening_current,
            opening?.let { formatMoney(Money(it.amountMinor, c)) } ?: stringResource(R.string.settings_none)))
        OutlinedTextField(value = text, onValueChange = { text = it; error = null }, singleLine = true,
            label = { Text(stringResource(R.string.setup_opening_label, c.code)) }, isError = error != null,
            supportingText = { error?.let { Text(app.daftar.ui.amountErrorText(it)) } },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.fillMaxWidth())
        Row(verticalAlignment = Alignment.CenterVertically) {
            androidx.compose.material3.Switch(checked = inDebt, onCheckedChange = { inDebt = it })
            Text(stringResource(R.string.setup_in_debt))
        }
        TextButton(onClick = { vm.setOpening(c, text, inDebt) { error = it; if (it == null) text = "" } }) {
            Text(stringResource(R.string.action_save))
        }
        Text(stringResource(R.string.settings_opening_history_note), style = MaterialTheme.typography.labelMedium)
    }
}
