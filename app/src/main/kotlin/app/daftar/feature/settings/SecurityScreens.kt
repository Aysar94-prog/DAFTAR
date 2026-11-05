package app.daftar.feature.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.daftar.R
import app.daftar.data.security.PinVerifier
import app.daftar.lock.PinScreen
import app.daftar.lock.ChangePinViewModel
import app.daftar.lock.SecurityPrefs
import app.daftar.lock.SecuritySettings
import app.daftar.work.ReminderPrefs
import app.daftar.work.ReminderSettings
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class SecurityUiState(val security: SecurityPrefs = SecurityPrefs(), val hideAmounts: Boolean = false)

/** SCR-38 state: lock timeout, screenshot privacy (OQ-11) and notification amount hiding (FR-NTF-07). */
@HiltViewModel
class SecuritySettingsViewModel @Inject constructor(
    private val security: SecuritySettings,
    private val reminders: ReminderSettings,
    private val verifier: PinVerifier,
) : ViewModel() {
    /** False when the user skipped PIN setup; read each time the screen is composed. */
    fun pinEnabled(): Boolean = verifier.isEnrolled()

    val state: StateFlow<SecurityUiState> = combine(security.prefs, reminders.prefs) { s, r: ReminderPrefs ->
        SecurityUiState(s, r.hideAmounts)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SecurityUiState())

    fun setTimeout(ms: Long) {
        viewModelScope.launch { security.setRelockTimeout(ms) }
    }

    fun setScreenPrivacy(enabled: Boolean) {
        viewModelScope.launch { security.setScreenPrivacy(enabled) }
    }

    fun setHideAmounts(hide: Boolean) {
        viewModelScope.launch { reminders.setHideAmounts(hide) }
    }
}

/** SCR-38 الأمان والخصوصية. */
@Composable
fun SecuritySettingsScreen(viewModel: SecuritySettingsViewModel, onBack: () -> Unit, onChangePin: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val pinEnabled = remember { viewModel.pinEnabled() }
    Surface(Modifier.fillMaxSize().testTag("screen_security")) {
        Column(
            Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            TextButton(onClick = onBack) { Text(stringResource(R.string.action_back)) }
            Text(
                stringResource(R.string.settings_security),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                stringResource(if (pinEnabled) R.string.security_change_pin else R.string.security_enable_pin),
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.fillMaxWidth().clickable(onClick = onChangePin).padding(vertical = 12.dp).testTag("security_change_pin"),
            )
            if (pinEnabled) Text(stringResource(R.string.security_timeout_title), style = MaterialTheme.typography.titleMedium)
            if (pinEnabled) listOf(
                SecurityPrefs.RELOCK_IMMEDIATE to R.string.security_timeout_immediate,
                SecurityPrefs.RELOCK_ONE_MINUTE to R.string.security_timeout_one_minute,
                SecurityPrefs.RELOCK_FIVE_MINUTES to R.string.security_timeout_five_minutes,
            ).forEach { (ms, label) ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().clickable { viewModel.setTimeout(ms) }.testTag("timeout_$ms"),
                ) {
                    RadioButton(selected = state.security.relockTimeoutMs == ms, onClick = { viewModel.setTimeout(ms) })
                    Text(stringResource(label))
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.security_screen_privacy))
                    Text(stringResource(R.string.security_screen_privacy_hint), style = MaterialTheme.typography.labelMedium)
                }
                Switch(
                    checked = state.security.screenPrivacy,
                    onCheckedChange = viewModel::setScreenPrivacy,
                    modifier = Modifier.testTag("screen_privacy"),
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.security_hide_amounts), Modifier.weight(1f))
                Switch(
                    checked = state.hideAmounts,
                    onCheckedChange = viewModel::setHideAmounts,
                    modifier = Modifier.testTag("security_hide_amounts"),
                )
            }
        }
    }
}

/** SCR-38 → تغيير PIN: current PIN, new PIN, confirmation (TC-LOCK-09). */
@Composable
fun ChangePinScreen(viewModel: ChangePinViewModel, onDone: () -> Unit, onBack: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val done by viewModel.done.collectAsStateWithLifecycle()
    LaunchedEffect(done) { if (done) onDone() }
    DisposableEffect(viewModel) { onDispose { viewModel.reset() } }
    Column(Modifier.fillMaxSize().testTag("screen_change_pin")) {
        Column(Modifier.weight(1f)) {
            PinScreen(state, onDigit = viewModel::onDigit, onBackspace = viewModel::onBackspace)
        }
        TextButton(onClick = onBack, modifier = Modifier.safeDrawingPadding().testTag("change_pin_back")) {
            Text(stringResource(R.string.action_cancel))
        }
    }
}
