package app.daftar.feature.backup

import android.content.Context
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Card
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.daftar.R
import app.daftar.data.backup.BackupFingerprint
import app.daftar.data.backup.DatabaseBackupSource
import app.daftar.data.backup.ExportSchema
import app.daftar.data.backup.JsonValue
import app.daftar.root.LedgerGraph
import app.daftar.work.ReminderPrefs
import app.daftar.work.ReminderSettings
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun backupSettings(prefs: ReminderPrefs): JsonValue = JsonValue.obj(
    "reminders" to JsonValue.Arr(prefs.defaultOffsets.sorted().map { JsonValue.Num(it.toLong()) }),
    "reminder_time" to JsonValue.Str(prefs.time.toString()),
    "hide_amounts" to JsonValue.Bool(prefs.hideAmounts),
)

internal const val BACKUP_DAY_MS = 86_400_000L
internal fun shouldRemindBackup(now: Long, anchor: Long?, changed: Boolean, dismissedUntil: Long): Boolean =
    anchor != null && changed && now >= dismissedUntil && now - anchor >= 30 * BACKUP_DAY_MS

@HiltViewModel
class BackupReminderViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val graph: LedgerGraph,
    reminders: ReminderSettings,
) : ViewModel() {
    private val firstUse = longPreferencesKey("first_use_at")
    private val last = longPreferencesKey("last_success_at")
    private val marker = stringPreferencesKey("last_fingerprint")
    private val dismissUntil = longPreferencesKey("dismiss_until")

    init {
        viewModelScope.launch {
            val first = withContext(Dispatchers.IO) {
                graph.db.openHelper.readableDatabase.query("SELECT MIN(enabled_at) FROM user_currency").use {
                    if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else graph.clock.now().toEpochMilli()
                }
            }
            context.exportHistory.edit { if (it[firstUse] == null) it[firstUse] = first }
        }
    }

    // The content is scanned only on database/preferences changes, not on every clock tick.
    private val fingerprint = combine(
        graph.db.invalidationTracker.createFlow(*ExportSchema.TABLES.toTypedArray()), reminders.prefs,
    ) { _, prefs -> prefs }.map { prefs ->
        withContext(Dispatchers.IO) {
            graph.documentStore()?.let { store ->
                DatabaseBackupSource(graph.db, store, backupSettings(prefs)).use(BackupFingerprint::current)
            }
        }
    }.catch { emit(null) }

    private val time = flow {
        while (true) { emit(graph.clock.now().toEpochMilli()); delay(60_000) }
    }
    val visible = combine(fingerprint, context.exportHistory.data, time) { current, prefs, now ->
        shouldRemindBackup(now, prefs[last] ?: prefs[firstUse], current != null && current != prefs[marker],
            prefs[dismissUntil] ?: 0L)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    fun dismiss() {
        viewModelScope.launch {
            context.exportHistory.edit { it[dismissUntil] = graph.clock.now().toEpochMilli() + 7 * BACKUP_DAY_MS }
        }
    }
}

@Composable
fun BackupReminder(onExport: () -> Unit) {
    val vm: BackupReminderViewModel = androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel()
    val visible by vm.visible.collectAsStateWithLifecycle()
    if (visible) Card(Modifier.testTag("backup_reminder")) {
        Text(stringResource(R.string.backup_reminder))
        Row {
            TextButton(onExport, modifier = Modifier.testTag("backup_reminder_export")) { Text(stringResource(R.string.backup_title)) }
            TextButton(vm::dismiss, modifier = Modifier.testTag("backup_reminder_dismiss")) { Text(stringResource(R.string.backup_reminder_dismiss)) }
        }
    }
}
