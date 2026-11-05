package app.daftar.lock

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.daftar.R
import app.daftar.data.security.PinPolicy
import app.daftar.designsystem.PrimaryBottomButton

/** Everything shown while the app is not unlocked: intro + PIN setup, or the unlock screen. */
@Composable
fun LockGate(lockState: LockState, viewModel: LockViewModel, onCancel: () -> Unit) {
    var introDone by rememberSaveable { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(lockState) { if (lockState == LockState.Locked) viewModel.syncWithEnrollment() }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val recovering = state.mode == PinMode.FORGOT || state.mode == PinMode.RECOVER_ENTER || state.mode == PinMode.RECOVER_CONFIRM
    // Back on a lock screen leaves the app and drops pending destinations; inside SCR-39 it returns to the PIN.
    BackHandler(onBack = if (recovering) viewModel::onCancelRecovery else onCancel)
    if (lockState == LockState.NeedsEnrollment && !introDone) {
        IntroScreen(onStart = { introDone = true })
    } else if (state.mode == PinMode.FORGOT) {
        ForgotPinScreen(
            state,
            onCredentialResult = viewModel::onCredentialResult,
            onErase = viewModel::onEraseConfirmed,
            onBack = viewModel::onCancelRecovery,
        )
    } else {
        PinScreen(state, onDigit = viewModel::onDigit, onBackspace = viewModel::onBackspace, onForgot = viewModel::onForgot,
            onSkip = if (lockState == LockState.NeedsEnrollment) viewModel::onSkip else null)
    }
}

/** SCR-02: short intro with the disclosures required before any data is entrusted (06 §3, §9). */
@Composable
fun IntroScreen(onStart: () -> Unit) {
    Surface(Modifier.fillMaxSize().testTag("screen_intro")) {
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text(
                    stringResource(R.string.app_name),
                    style = MaterialTheme.typography.displaySmall,
                    modifier = Modifier.semantics { heading() },
                )
                Text(stringResource(R.string.intro_tagline), style = MaterialTheme.typography.titleMedium)
                IntroPoint(R.string.intro_point_record)
                IntroPoint(R.string.intro_point_upcoming)
                IntroPoint(R.string.intro_point_documents)
                Spacer(Modifier.height(8.dp))
                Text(stringResource(R.string.intro_disclosure_local), style = MaterialTheme.typography.bodyMedium)
                Text(stringResource(R.string.intro_disclosure_pin), style = MaterialTheme.typography.bodyMedium)
            }
            PrimaryBottomButton(text = stringResource(R.string.intro_start), onClick = onStart)
        }
    }
}

@Composable
private fun IntroPoint(textRes: Int) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
        Box(Modifier.padding(top = 10.dp).size(8.dp).background(MaterialTheme.colorScheme.primary, CircleShape))
        Text(stringResource(textRes), style = MaterialTheme.typography.bodyLarge)
    }
}

/** SCR-01 and SCR-03: PIN dots, messages and keypad. */
@Composable
fun PinScreen(state: PinUiState, onDigit: (Char) -> Unit, onBackspace: () -> Unit, onForgot: (() -> Unit)? = null, onSkip: (() -> Unit)? = null) {
    if (state.mode == PinMode.UNLOCK) androidx.activity.compose.ReportDrawnWhen { !state.busy }
    val lockedOut = state.lockoutRemainingMs > 0
    Surface(Modifier.fillMaxSize().testTag("screen_pin_${state.mode.name}")) {
        Column(
            Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Spacer(Modifier.height(24.dp))
                Text(
                    stringResource(
                        when (state.mode) {
                            PinMode.SETUP_ENTER -> R.string.pin_setup_title
                            PinMode.SETUP_CONFIRM -> R.string.pin_confirm_title
                            PinMode.UNLOCK -> R.string.pin_unlock_title
                            PinMode.RECOVER_ENTER, PinMode.FORGOT -> R.string.pin_recover_new_title
                            PinMode.RECOVER_CONFIRM, PinMode.CHANGE_CONFIRM -> R.string.pin_confirm_title
                            PinMode.CHANGE_CURRENT -> R.string.security_change_current_title
                            PinMode.CHANGE_ENTER -> R.string.security_change_new_title
                        },
                    ),
                    style = MaterialTheme.typography.headlineMedium,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.semantics { heading() },
                )
                if (state.mode == PinMode.SETUP_ENTER || state.mode == PinMode.RECOVER_ENTER || state.mode == PinMode.CHANGE_ENTER) {
                    Text(stringResource(R.string.pin_setup_hint), style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
                }
                PinDots(entered = state.entered)
                PinMessage(state)
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Keypad(enabled = !state.busy && !lockedOut, onDigit = onDigit, onBackspace = onBackspace)
                if (state.mode == PinMode.SETUP_ENTER && onSkip != null) {
                    TextButton(onClick = onSkip, modifier = Modifier.testTag("pin_skip")) {
                        Text(stringResource(R.string.pin_skip))
                    }
                }
                if (state.mode == PinMode.UNLOCK && onForgot != null) {
                    TextButton(onClick = onForgot, modifier = Modifier.testTag("forgot_pin")) {
                        Text(stringResource(R.string.pin_forgot))
                    }
                }
            }
        }
    }
}

/**
 * SCR-39. With a secure device lock: confirm it, then choose a new PIN (data is kept — the PIN only
 * gates the UI). Without one: the only path is deleting all Daftar data, after typing the word.
 */
@Composable
fun ForgotPinScreen(
    state: PinUiState,
    onCredentialResult: (Boolean) -> Unit,
    onErase: (String) -> Unit,
    onBack: () -> Unit,
) {
    var typed by rememberSaveable { mutableStateOf("") }
    val confirm = rememberDeviceCredentialPrompt(
        title = stringResource(R.string.pin_recover_prompt_title),
        description = stringResource(R.string.pin_recover_prompt_description),
        onResult = onCredentialResult,
    )
    Surface(Modifier.fillMaxSize().testTag("screen_pin_FORGOT")) {
        Column(
            Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                stringResource(R.string.pin_forgot_title),
                style = MaterialTheme.typography.headlineMedium,
                modifier = Modifier.semantics { heading() },
            )
            if (state.deviceSecure) {
                Text(stringResource(R.string.pin_recover_secure_body), style = MaterialTheme.typography.bodyLarge)
                if (state.credentialFailed) {
                    Text(
                        stringResource(R.string.pin_recover_failed),
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }.testTag("recover_failed"),
                    )
                }
                PrimaryBottomButton(text = stringResource(R.string.pin_recover_confirm_device), onClick = confirm, modifier = Modifier.testTag("recover_device"))
            } else {
                Text(stringResource(R.string.pin_recover_erase_body), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.testTag("recover_erase_body"))
                OutlinedTextField(
                    value = typed,
                    onValueChange = { typed = it },
                    singleLine = true,
                    label = { Text(stringResource(R.string.pin_recover_erase_label, LockViewModel.ERASE_CONFIRMATION)) },
                    modifier = Modifier.fillMaxWidth().testTag("erase_confirmation"),
                )
                if (state.error == PinError.STORAGE) {
                    Text(stringResource(R.string.pin_storage_error), color = MaterialTheme.colorScheme.error)
                }
                Button(
                    onClick = { onErase(typed) },
                    enabled = !state.busy && typed.trim() == LockViewModel.ERASE_CONFIRMATION,
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError),
                    modifier = Modifier.fillMaxWidth().testTag("erase_confirm"),
                ) { Text(stringResource(R.string.pin_recover_erase_action)) }
            }
            TextButton(onClick = onBack, enabled = !state.busy, modifier = Modifier.testTag("recover_back")) {
                Text(stringResource(R.string.action_back))
            }
        }
    }
}

@Composable
private fun PinDots(entered: Int) {
    val description = stringResource(R.string.pin_dots_description, entered, PinPolicy.LENGTH)
    Row(
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier.semantics { contentDescription = description }.testTag("pin_dots"),
    ) {
        repeat(PinPolicy.LENGTH) { index ->
            val filled = index < entered
            Box(
                Modifier
                    .size(16.dp)
                    .border(2.dp, MaterialTheme.colorScheme.onSurface, CircleShape)
                    .background(if (filled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.surface, CircleShape),
            )
        }
    }
}

@Composable
private fun PinMessage(state: PinUiState) {
    val text = when {
        state.lockoutRemainingMs > 0 -> {
            val seconds = (state.lockoutRemainingMs + 999) / 1000
            stringResource(R.string.pin_locked_out, seconds / 60, seconds % 60)
        }
        state.error == PinError.WRONG && (state.attemptsBeforeLockout ?: 0) > 0 ->
            stringResource(R.string.pin_wrong_attempts, state.attemptsBeforeLockout ?: 0)
        state.error == PinError.WRONG -> stringResource(R.string.pin_wrong)
        state.error == PinError.WEAK_SEQUENCE -> stringResource(R.string.pin_weak_sequence)
        state.error == PinError.WEAK_REPEATED -> stringResource(R.string.pin_weak_repeated)
        state.error == PinError.WEAK_COMMON -> stringResource(R.string.pin_weak_common)
        state.error == PinError.MISMATCH -> stringResource(R.string.pin_mismatch)
        state.error == PinError.STORAGE -> stringResource(R.string.pin_storage_error)
        else -> ""
    }
    Text(
        text,
        color = MaterialTheme.colorScheme.error,
        style = MaterialTheme.typography.bodyMedium,
        textAlign = TextAlign.Center,
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp)
            .semantics {
                if (text.isBlank()) hideFromAccessibility() else liveRegion = LiveRegionMode.Polite
            }
            .testTag("pin_message"),
    )
}

/** Digits keep the standard phone order (left-to-right) even in RTL, like Arabic dialers. */
@Composable
private fun Keypad(enabled: Boolean, onDigit: (Char) -> Unit, onBackspace: () -> Unit) {
    val backspace = stringResource(R.string.pin_backspace)
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("123", "456", "789").forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    row.forEach { d -> KeyButton(d.toString(), enabled, Modifier.testTag("key_$d")) { onDigit(d) } }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Spacer(Modifier.size(72.dp))
                KeyButton("0", enabled, Modifier.testTag("key_0")) { onDigit('0') }
                KeyButton("⌫", enabled, Modifier.testTag("key_backspace").semantics { contentDescription = backspace }) { onBackspace() }
            }
        }
    }
}

@Composable
private fun KeyButton(label: String, enabled: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    TextButton(onClick = onClick, enabled = enabled, modifier = modifier.size(72.dp), shape = CircleShape) {
        Text(label, style = MaterialTheme.typography.headlineMedium)
    }
}
