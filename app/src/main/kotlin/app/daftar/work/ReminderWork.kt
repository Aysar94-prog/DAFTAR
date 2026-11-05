package app.daftar.work

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.daftar.data.db.AppDatabase
import app.daftar.data.db.DatabaseState
import app.daftar.data.logging.SafeLog
import app.daftar.data.schedule.ObligationReminderSource
import app.daftar.data.schedule.ReminderEngine
import app.daftar.domain.time.AppClock
import app.daftar.root.AppDataController
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import java.time.Duration
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/** WorkManager wiring for ADR-012: a unique one-time work for the next reminder + a daily safety net. */
class ReminderScheduler(private val workManager: () -> WorkManager) {

    /** Replaces any pending "next reminder" work; null cancels it. */
    fun scheduleNext(at: Instant?, now: Instant) {
        if (at == null) {
            workManager().cancelUniqueWork(WORK_NEXT)
            return
        }
        val delay = Duration.between(now, at).coerceAtLeast(Duration.ZERO)
        val request = OneTimeWorkRequestBuilder<ReminderWorker>().setInitialDelay(delay.toMillis(), TimeUnit.MILLISECONDS).build()
        workManager().enqueueUniqueWork(WORK_NEXT, ExistingWorkPolicy.REPLACE, request)
    }

    /** The daily periodic run covers lost one-time work and reboots (07 §5.4). KEEP: never resets its timer. */
    fun ensurePeriodic() {
        val request = PeriodicWorkRequestBuilder<ReminderWorker>(1, TimeUnit.DAYS).build()
        workManager().enqueueUniquePeriodicWork(WORK_DAILY, ExistingPeriodicWorkPolicy.KEEP, request)
    }

    /** Reconcile as soon as possible (time or zone change, TC-NTF-07/09). */
    fun runNow() {
        workManager().enqueueUniqueWork(WORK_NOW, ExistingWorkPolicy.REPLACE, OneTimeWorkRequestBuilder<ReminderWorker>().build())
    }

    companion object {
        const val WORK_NEXT = "reminder-next"
        const val WORK_DAILY = "reminder-daily"
        const val WORK_NOW = "reminder-now"
    }
}

/**
 * Runs reminder reconciliation and schedules the next run. Shared by the worker and the running
 * app; a mutex keeps one pass at a time in this process (the reminder_log key covers others).
 */
class ReminderCoordinator(
    private val data: AppDataController,
    private val databaseExists: () -> Boolean,
    private val clock: AppClock,
    private val settings: ReminderSettings,
    private val notifier: ReminderNotifier,
    private val scheduler: ReminderScheduler,
) {
    private val mutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob())

    /**
     * Opens the database if needed (its key does not depend on the PIN, 06 §2) and reconciles.
     * Before first setup there is no database and nothing to remind about: a background run must
     * never be what creates the database or its key.
     */
    suspend fun reconcile(): Boolean {
        if (!databaseExists()) return false
        data.ensureOpen()
        val ready = withTimeoutOrNull(OPEN_TIMEOUT_MS) { data.state.filterIsInstance<DatabaseState.Ready>().first() } ?: return false
        reconcile(ready.database)
        return true
    }

    private suspend fun reconcile(db: AppDatabase) = mutex.withLock {
        app.daftar.data.ops.FinancialOps(db, clock).reconcileDueChecks()
        val prefs = settings.current()
        val engine = ReminderEngine(db, clock, listOf(ObligationReminderSource(db, clock), app.daftar.data.schedule.CheckReminderSource(db, clock), app.daftar.data.schedule.DebtReminderSource(db, clock)), notifier)
        val next = engine.run(prefs.time)
        runCatching { scheduler.scheduleNext(next, clock.now()) }.onFailure { SafeLog.e(TAG, "REMINDER_SCHEDULE_FAILED", it) }
    }

    /**
     * While the process is alive: reconcile once the database is open, then again whenever
     * obligations or reminder settings change (create, postpone, pay, cancel, offsets — 07 §5.3).
     */
    @OptIn(FlowPreview::class)
    fun start() {
        // Reminders must never break app start; the next start or worker run tries again.
        runCatching {
            notifier.ensureChannels()
            scheduler.ensurePeriodic()
        }.onFailure { SafeLog.e(TAG, "REMINDER_SETUP_FAILED", it) }
        scope.launch {
            val db = data.state.filterIsInstance<DatabaseState.Ready>().first().database
            combine(listOf(db.obligationDao().observeAll().map { Unit }, db.checkDao().observeAll().map { Unit },
                db.checkDao().observeActiveSettlements().map { Unit }, db.debtDao().observeAll().map { Unit }, settings.prefs.map { Unit })) { Unit }
                .debounce(DEBOUNCE_MS)
                .onEach { runCatching { reconcile(db) }.onFailure { SafeLog.e(TAG, "RECONCILE_FAILED", it) } }
                .launchIn(this)
        }
    }

    private companion object {
        const val TAG = "ReminderCoordinator"
        const val OPEN_TIMEOUT_MS = 30_000L
        const val DEBOUNCE_MS = 500L
    }
}

@EntryPoint
@InstallIn(SingletonComponent::class)
interface ReminderEntryPoint {
    fun reminderCoordinator(): ReminderCoordinator
    fun reminderScheduler(): ReminderScheduler
    fun reminderSettings(): ReminderSettings
    fun ledgerGraph(): app.daftar.root.LedgerGraph
}

/** ReminderWorker of 03 §6: one reconciliation pass; WorkManager keeps it across reboots (TC-NTF-08). */
class ReminderWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val coordinator = EntryPointAccessors.fromApplication(applicationContext, ReminderEntryPoint::class.java).reminderCoordinator()
        return try {
            // If the database cannot be opened (key unavailable), the daily run tries again; no retry storm.
            coordinator.reconcile()
            Result.success()
        } catch (e: Exception) {
            SafeLog.e("ReminderWorker", "REMINDER_RUN_FAILED", e)
            Result.success()
        }
    }
}

/** TC-NTF-07/09: a zone or clock change moves fire times; stored local dates never change (DR-42). */
class TimeChangeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_TIMEZONE_CHANGED, Intent.ACTION_TIME_CHANGED, Intent.ACTION_DATE_CHANGED -> {
                app.daftar.data.repository.ScheduleRefresh.request()
                EntryPointAccessors.fromApplication(context.applicationContext, ReminderEntryPoint::class.java).reminderScheduler().runNow()
                EntryPointAccessors.fromApplication(context.applicationContext, DueCheckEntryPoint::class.java).dueCheckScheduler().runNow()
            }
        }
    }
}
