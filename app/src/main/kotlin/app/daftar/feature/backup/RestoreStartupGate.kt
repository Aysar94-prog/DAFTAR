package app.daftar.feature.backup

import android.app.NotificationManager
import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import app.daftar.data.backup.*
import app.daftar.domain.reminder.ReminderPlanner
import app.daftar.work.ReminderPrefs
import app.daftar.work.ReminderSettings
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.LocalTime
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.runBlocking

internal fun restoredReminderPrefs(settings: JsonValue): ReminderPrefs {
    val obj = settings as? JsonValue.Obj ?: throw RestoreValidationException()
    if (obj.fields.keys != setOf("reminders","reminder_time","hide_amounts")) throw RestoreValidationException()
    val offsets = obj.arr("reminders")?.items?.map {
        val value = (it as? JsonValue.Num)?.value ?: throw RestoreValidationException()
        if (value !in ReminderPlanner.ALLOWED_OFFSETS.map(Int::toLong)) throw RestoreValidationException()
        value.toInt()
    } ?: throw RestoreValidationException()
    if (offsets.toSet().size != offsets.size) throw RestoreValidationException()
    val time = try { LocalTime.parse(obj.str("reminder_time")) } catch (_: Exception) { throw RestoreValidationException() }
    if (time.second != 0 || time.nano != 0) throw RestoreValidationException()
    val hide = (obj["hide_amounts"] as? JsonValue.Bool)?.value ?: throw RestoreValidationException()
    return ReminderPrefs(offsets.toSet(), time, hide)
}

/** Runs under every live DatabaseOpener, including worker-triggered opens. A failed redo blocks
 * database/key access and remains retryable from SCR40. Called before workers start on app launch.
 */
@Singleton
class RestoreStartupGate @Inject constructor(
    @ApplicationContext private val context: Context,
    private val reminders: ReminderSettings,
) {
    private var cleaned = false
    @Synchronized fun recover() {
        val commit = RestoreFileCommit.forContext(context)
        commit.recover { settings ->
            val prefs = restoredReminderPrefs(settings)
            runBlocking {
                reminders.restore(prefs)
                // Keep pending export cleanup markers; only old-book history/baseline is reset.
                context.exportHistory.edit {
                    it.remove(longPreferencesKey("last_success_at"))
                    it.remove(longPreferencesKey("last_row_count"))
                    it.remove(stringPreferencesKey("last_fingerprint"))
                    it.remove(longPreferencesKey("dismiss_until"))
                    it.remove(longPreferencesKey("first_use_at"))
                }
            }
            context.getSystemService(NotificationManager::class.java).cancelAll()
        }
        if (!cleaned) {
            // Unmarked candidates cannot affect live data; cleanup failure must not hide a sound book.
            runCatching {commit.discardUnmarkedCandidates()}.onFailure {
                app.daftar.data.logging.SafeLog.w("Restore","UNMARKED_CLEANUP_PENDING")
            }
            cleaned = true
        }
    }
}
