package app.daftar.work

import android.content.Context
import androidx.work.*
import app.daftar.data.db.AppDatabase
import app.daftar.data.db.DatabaseState
import app.daftar.data.logging.SafeLog
import app.daftar.data.schedule.DueCheckEngine
import app.daftar.domain.time.AppClock
import app.daftar.root.AppDataController
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import java.time.Duration
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class DueCheckScheduler(private val manager: () -> WorkManager) {
    fun ensurePeriodic() = manager().enqueueUniquePeriodicWork(WORK_PERIODIC, ExistingPeriodicWorkPolicy.KEEP,
        PeriodicWorkRequestBuilder<DueCheckWorker>(24, TimeUnit.HOURS).build())
    fun scheduleNext(at: Instant?, now: Instant) {
        if (at == null) { manager().cancelUniqueWork(WORK_NEXT); return }
        manager().enqueueUniqueWork(WORK_NEXT, ExistingWorkPolicy.REPLACE, OneTimeWorkRequestBuilder<DueCheckWorker>()
            .setInitialDelay(Duration.between(now, at).toMillis().coerceAtLeast(0), TimeUnit.MILLISECONDS).build())
    }
    fun runNow() = manager().enqueueUniqueWork(WORK_NOW, ExistingWorkPolicy.KEEP, OneTimeWorkRequestBuilder<DueCheckWorker>().build())
    companion object {
        const val WORK_PERIODIC = "due-check-periodic"
        const val WORK_NEXT = "due-check-next"
        const val WORK_NOW = "due-check-now"
    }
}

class DueCheckCoordinator(private val data: AppDataController, private val databaseExists: () -> Boolean,
    private val clock: AppClock, private val notifier: AssumedPaymentNotifier, private val scheduler: DueCheckScheduler) {
    private val mutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    suspend fun reconcile(): Boolean {
        if (!databaseExists()) return false
        data.ensureOpen()
        val ready = withTimeoutOrNull(30_000) { data.state.filter { it != DatabaseState.Opening }.first() }
        if (ready !is DatabaseState.Ready) return false
        reconcile(ready.database)
        return true
    }
    private suspend fun reconcile(db: AppDatabase) = mutex.withLock {
        val next = DueCheckEngine(db, clock, notifier).run()
        scheduler.scheduleNext(next, clock.now())
    }
    @OptIn(FlowPreview::class)
    fun start() {
        runCatching { notifier.ensureChannels(); scheduler.ensurePeriodic() }
            .onFailure { SafeLog.e("DueCheckCoordinator", "DUE_SETUP_FAILED", it) }
        scope.launch {
            val db = data.state.filterIsInstance<DatabaseState.Ready>().first().database
            db.checkDao().observeAll().debounce(500).collect {
                runCatching { reconcile(db) }.onFailure { SafeLog.e("DueCheckCoordinator", "DUE_RECONCILE_FAILED", it) }
            }
        }
    }
}

@EntryPoint @InstallIn(SingletonComponent::class)
interface DueCheckEntryPoint {
    fun dueCheckCoordinator(): DueCheckCoordinator
    fun dueCheckScheduler(): DueCheckScheduler
}

class DueCheckWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = try {
        EntryPointAccessors.fromApplication(applicationContext, DueCheckEntryPoint::class.java).dueCheckCoordinator().reconcile()
        Result.success() // no database before enrollment, or unavailable key: the periodic safety net retries later
    } catch (e: CancellationException) { throw e }
      catch (e: Exception) { SafeLog.e("DueCheckWorker", "DUE_WORK_FAILED", e); Result.retry() }
}
