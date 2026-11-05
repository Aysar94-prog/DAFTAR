package app.daftar.feature.settings

import android.Manifest
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.daftar.R
import app.daftar.designsystem.DaftarCard
import app.daftar.domain.reminder.ReminderPlanner
import app.daftar.lock.AppLockController
import app.daftar.work.ReminderNotifier
import app.daftar.work.ReminderPrefs
import app.daftar.work.ReminderSettings
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.LocalTime
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Notification permission state and the SCR-42 rationale, shared by settings, the form flow and Upcoming. */
@HiltViewModel
class NotificationPermissionViewModel @Inject constructor(
    private val settings: ReminderSettings,
    private val notifier: ReminderNotifier,
    private val lock: AppLockController,
) : ViewModel() {
    val prefs: StateFlow<ReminderPrefs> = settings.prefs.stateIn(viewModelScope, SharingStarted.Eagerly, ReminderPrefs())

    fun canPost(): Boolean = notifier.canPost()

    fun markRationaleShown() {
        viewModelScope.launch { settings.markRationaleShown() }
    }

    /** The system permission dialog / settings screen must not relock the app on return. */
    fun beforeSystemUi() = lock.allowOneExternalActivity()
}

@HiltViewModel
class ReminderSettingsViewModel @Inject constructor(private val settings: ReminderSettings) : ViewModel() {
    val prefs: StateFlow<ReminderPrefs> = settings.prefs.stateIn(viewModelScope, SharingStarted.Eagerly, ReminderPrefs())

    fun toggleOffset(days: Int) {
        val current = prefs.value.defaultOffsets
        viewModelScope.launch { settings.setDefaultOffsets(if (days in current) current - days else current + days) }
    }

    fun setTime(time: LocalTime) {
        viewModelScope.launch { settings.setTime(time) }
    }

    fun setHideAmounts(hide: Boolean) {
        viewModelScope.launch { settings.setHideAmounts(hide) }
    }
}

/**
 * Asks for POST_NOTIFICATIONS on API 33+, or opens the app's notification settings when the
 * permission cannot be requested (older APIs, or the user turned notifications off).
 */
@Composable
fun rememberNotificationEnabler(permission: NotificationPermissionViewModel, onResult: () -> Unit): () -> Unit {
    val context = LocalContext.current
    // After one system dialog in this screen, a further tap goes to settings: Android stops showing
    // the dialog once the user has denied it, and a granted permission can still be switched off there.
    var requested by rememberSaveable { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { onResult() }
    return {
        permission.beforeSystemUi()
        val granted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == android.content.pm.PackageManager.PERMISSION_GRANTED
        if (!granted && !requested) {
            requested = true
            launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            context.startActivity(
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
        permission.markRationaleShown()
    }
}

/** TC-NTF-06: a persistent card when reminders cannot be delivered, with a way to fix it. */
@Composable
fun RemindersOffCard(permission: NotificationPermissionViewModel, modifier: Modifier = Modifier) {
    var allowed by remember { mutableStateOf(permission.canPost()) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { allowed = permission.canPost() }
    val enable = rememberNotificationEnabler(permission) { allowed = permission.canPost() }
    if (allowed) return
    DaftarCard(modifier = modifier.testTag("reminders_off_badge")) {
        Text(stringResource(R.string.reminders_off_badge), color = MaterialTheme.colorScheme.error)
        OutlinedButton(onClick = enable) { Text(stringResource(R.string.reminders_open_settings)) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReminderSettingsScreen(viewModel: ReminderSettingsViewModel, permission: NotificationPermissionViewModel, onBack: () -> Unit) {
    val prefs by viewModel.prefs.collectAsStateWithLifecycle()
    var pickTime by rememberSaveable { mutableStateOf(false) }
    var allowed by remember { mutableStateOf(permission.canPost()) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { allowed = permission.canPost() }
    Surface(Modifier.fillMaxSize().testTag("screen_reminder_settings")) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            TextButton(onClick = onBack) { Text(stringResource(R.string.action_back)) }
            Text(stringResource(R.string.settings_reminders), style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
            if (allowed) Text(stringResource(R.string.reminder_settings_enabled)) else RemindersOffCard(permission)
            Text(stringResource(R.string.reminder_settings_defaults), style = MaterialTheme.typography.titleMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ReminderPlanner.ALLOWED_OFFSETS.forEach { d ->
                    FilterChip(selected = d in prefs.defaultOffsets, onClick = { viewModel.toggleOffset(d) },
                        label = { Text(stringResource(R.string.reminder_days_before, d)) }, modifier = Modifier.testTag("default_offset_$d"))
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.reminder_settings_time, prefs.time.toString()), modifier = Modifier.weight(1f).testTag("reminder_time"))
                TextButton(onClick = { pickTime = true }) { Text(stringResource(R.string.reminder_settings_change_time)) }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.reminder_settings_hide_amounts), modifier = Modifier.weight(1f))
                Switch(checked = prefs.hideAmounts, onCheckedChange = viewModel::setHideAmounts, modifier = Modifier.testTag("hide_amounts"))
            }
            DaftarCard { Text(stringResource(R.string.reminder_settings_battery), style = MaterialTheme.typography.bodyMedium) }
        }
    }
    if (pickTime) {
        val state = rememberTimePickerState(initialHour = prefs.time.hour, initialMinute = prefs.time.minute, is24Hour = true)
        AlertDialog(
            onDismissRequest = { pickTime = false },
            confirmButton = {
                TextButton(onClick = { viewModel.setTime(LocalTime.of(state.hour, state.minute)); pickTime = false }) {
                    Text(stringResource(R.string.action_ok))
                }
            },
            dismissButton = { TextButton(onClick = { pickTime = false }) { Text(stringResource(R.string.action_cancel)) } },
            text = { TimePicker(state = state) },
        )
    }
}
