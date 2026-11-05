package app.daftar.work

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import app.daftar.domain.reminder.ReminderPlanner
import java.time.LocalTime
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/** Reminder preferences (05 SCR-37, 07 §5.1). Non-sensitive, so DataStore rather than the encrypted database (04 §3.9). */
data class ReminderPrefs(
    val defaultOffsets: Set<Int> = DEFAULT_OFFSETS,
    val time: LocalTime = ReminderPlanner.DEFAULT_TIME,
    /** When true, even the private notification shows no amount (the lock-screen version never does). */
    val hideAmounts: Boolean = false,
    /** SCR-42 was shown once; the system dialog is not requested again automatically. */
    val rationaleShown: Boolean = false,
) {
    companion object {
        val DEFAULT_OFFSETS = setOf(1, 3)
    }
}

private val Context.reminderStore: DataStore<Preferences> by preferencesDataStore(name = "reminder_settings")

class ReminderSettings(private val store: DataStore<Preferences>) {

    constructor(context: Context) : this(context.applicationContext.reminderStore)

    val prefs: Flow<ReminderPrefs> = store.data.map { p ->
        ReminderPrefs(
            defaultOffsets = p[OFFSETS]?.let { ReminderPlanner.offsetsOf(it).toSet() } ?: ReminderPrefs.DEFAULT_OFFSETS,
            time = p[MINUTE_OF_DAY]?.let { LocalTime.of(it / 60, it % 60) } ?: ReminderPlanner.DEFAULT_TIME,
            hideAmounts = p[HIDE_AMOUNTS] ?: false,
            rationaleShown = p[RATIONALE_SHOWN] ?: false,
        )
    }

    suspend fun current(): ReminderPrefs = prefs.first()

    suspend fun setDefaultOffsets(days: Set<Int>) = store.edit { it[OFFSETS] = ReminderPlanner.maskOf(days) }

    suspend fun setTime(time: LocalTime) = store.edit { it[MINUTE_OF_DAY] = time.hour * 60 + time.minute }

    suspend fun setHideAmounts(hide: Boolean) = store.edit { it[HIDE_AMOUNTS] = hide }

    suspend fun markRationaleShown() = store.edit { it[RATIONALE_SHOWN] = true }

    suspend fun restore(prefs: ReminderPrefs) = store.edit {
        it[OFFSETS] = ReminderPlanner.maskOf(prefs.defaultOffsets)
        it[MINUTE_OF_DAY] = prefs.time.hour * 60 + prefs.time.minute
        it[HIDE_AMOUNTS] = prefs.hideAmounts
    }

    private companion object {
        val OFFSETS = intPreferencesKey("default_offsets_mask")
        val MINUTE_OF_DAY = intPreferencesKey("reminder_minute_of_day")
        val HIDE_AMOUNTS = booleanPreferencesKey("hide_amounts")
        val RATIONALE_SHOWN = booleanPreferencesKey("notification_rationale_shown")
    }
}
