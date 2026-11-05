package app.daftar.work

import android.content.Context
import androidx.work.*
import app.daftar.data.db.*
import app.daftar.data.logging.SafeLog
import app.daftar.data.ops.FinancialOps
import app.daftar.data.ops.NewMovement
import app.daftar.domain.Outcome
import app.daftar.domain.money.Currency
import app.daftar.domain.money.Money
import app.daftar.domain.movement.Classification
import app.daftar.domain.movement.Direction
import app.daftar.domain.schedule.IncomeFrequency
import app.daftar.domain.schedule.ScheduledIncomeDates
import app.daftar.domain.time.AppClock
import app.daftar.root.AppDataController
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

data class ScheduledIncomeConfig(
    val amountMinor: Long,
    val currency: String,
    val frequency: IncomeFrequency,
    val anchorDate: LocalDate,
    val nextIndex: Long = 0,
    val overrideDate: LocalDate? = null,
    val overrideAmountMinor: Long? = null,
    val active: Boolean = true,
) {
    fun nextDate(): LocalDate = overrideDate ?: ScheduledIncomeDates.dateAt(anchorDate, frequency, nextIndex)
    fun nextAmount(): Long = overrideAmountMinor ?: amountMinor

    fun json(): String = JSONObject().put("amount_minor", amountMinor).put("currency", currency)
        .put("frequency", frequency.name).put("anchor_date", anchorDate.toString()).put("next_index", nextIndex)
        .put("override_date", overrideDate?.toString()).put("override_amount_minor", overrideAmountMinor).put("active", active).toString()

    companion object {
        fun parse(json: String?): ScheduledIncomeConfig? = runCatching {
            val value = JSONObject(requireNotNull(json))
            ScheduledIncomeConfig(value.getLong("amount_minor"), value.getString("currency"),
                IncomeFrequency.valueOf(value.getString("frequency")), LocalDate.parse(value.getString("anchor_date")),
                value.getLong("next_index"), value.optString("override_date").takeIf { it.isNotBlank() && it != "null" }?.let(LocalDate::parse),
                if (value.isNull("override_amount_minor")) null else value.getLong("override_amount_minor"), value.optBoolean("active", true))
        }.getOrNull()?.takeIf { it.amountMinor > 0 && it.nextAmount() > 0 && it.nextIndex >= 0 && Currency.fromCode(it.currency) != null }
    }
}

class ScheduledIncomeScheduler(private val manager: () -> WorkManager, private val clock: AppClock) {
    fun ensurePeriodic() = manager().enqueueUniquePeriodicWork(WORK_DAILY, ExistingPeriodicWorkPolicy.KEEP,
        PeriodicWorkRequestBuilder<ScheduledIncomeWorker>(24, TimeUnit.HOURS).build())

    fun scheduleNext(date: LocalDate?) {
        if (date == null) { manager().cancelUniqueWork(WORK_NEXT); return }
        val at = date.atTime(9, 0).atZone(clock.zone()).toInstant()
        val delay = Duration.between(clock.now(), at).toMillis().coerceAtLeast(0)
        manager().enqueueUniqueWork(WORK_NEXT, ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<ScheduledIncomeWorker>().setInitialDelay(delay, TimeUnit.MILLISECONDS).build())
    }

    fun runNow() = manager().enqueueUniqueWork(WORK_NOW, ExistingWorkPolicy.REPLACE,
        OneTimeWorkRequestBuilder<ScheduledIncomeWorker>().build())

    companion object { const val WORK_DAILY = "scheduled-income-daily"; const val WORK_NEXT = "scheduled-income-next"; const val WORK_NOW = "scheduled-income-now" }
}

class ScheduledIncomeCoordinator(
    private val data: AppDataController,
    private val databaseExists: () -> Boolean,
    private val clock: AppClock,
    private val scheduler: ScheduledIncomeScheduler,
) {
    private val mutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun start() {
        runCatching { scheduler.ensurePeriodic(); scheduler.runNow() }
            .onFailure { SafeLog.e(TAG, "SETUP_FAILED", it) }
        scope.launch { data.state.filterIsInstance<DatabaseState.Ready>().first().database.auditEventDao().latest(TYPE, ID)?.let { scheduler.runNow() } }
    }

    suspend fun save(config: ScheduledIncomeConfig) {
        if (!databaseExists()) return
        data.ensureOpen()
        val db = withTimeoutOrNull(OPEN_TIMEOUT_MS) { data.state.filterIsInstance<DatabaseState.Ready>().first().database } ?: return
        mutex.withLock { append(db, "CONFIGURED", config) }
        // Post a payment due today immediately; WorkManager remains the retry and background path.
        runCatching { reconcile(db) }.onFailure { SafeLog.e(TAG, "SAVE_RECONCILE_FAILED", it) }
        scheduler.runNow()
    }

    suspend fun current(): ScheduledIncomeConfig? {
        if (!databaseExists()) return null
        data.ensureOpen()
        val db = withTimeoutOrNull(OPEN_TIMEOUT_MS) { data.state.filterIsInstance<DatabaseState.Ready>().first().database } ?: return null
        return read(db)
    }

    suspend fun reconcile(): Boolean {
        if (!databaseExists()) return false
        data.ensureOpen()
        val db = withTimeoutOrNull(OPEN_TIMEOUT_MS) { data.state.filterIsInstance<DatabaseState.Ready>().first().database } ?: return false
        reconcile(db)
        return true
    }

    private suspend fun reconcile(db: AppDatabase) = mutex.withLock {
        val initial = read(db)
        if (initial == null || !initial.active) { scheduler.scheduleNext(null); return@withLock }
        var config: ScheduledIncomeConfig = initial
        val ops = FinancialOps(db, clock)
        while (!config.nextDate().isAfter(clock.today())) {
            val currency = Currency.fromCode(config.currency) ?: error("Scheduled income currency is unsupported")
            val key = "SCHEDULED_INCOME:salary:${ScheduledIncomeDates.occurrenceKey(config.anchorDate, config.frequency, config.nextIndex)}"
            val result = ops.recordMovement(key, NewMovement(Direction.IN, Classification.INCOME, "sys.income.salary",
                Money(config.nextAmount(), currency), config.nextDate()))
            if (result !is Outcome.Ok) error("Scheduled income movement was refused")
            config = config.copy(nextIndex = Math.addExact(config.nextIndex, 1), overrideDate = null, overrideAmountMinor = null)
            append(db, "OCCURRENCE_POSTED", config)
        }
        scheduler.scheduleNext(config.nextDate())
    }

    private suspend fun read(db: AppDatabase): ScheduledIncomeConfig? = ScheduledIncomeConfig.parse(db.auditEventDao().latest(TYPE, ID)?.afterJson)

    private suspend fun append(db: AppDatabase, action: String, config: ScheduledIncomeConfig) {
        val previous = db.auditEventDao().latest(TYPE, ID)?.at ?: Long.MIN_VALUE
        val at = maxOf(clock.now().toEpochMilli(), if (previous == Long.MAX_VALUE) previous else previous + 1)
        db.auditEventDao().insert(AuditEventEntity(UUID.randomUUID().toString(), TYPE, ID, action, null, config.json(), at))
    }

    companion object { const val TYPE = "scheduled_income"; const val ID = "salary"; const val TAG = "ScheduledIncome"; const val OPEN_TIMEOUT_MS = 30_000L }
}

@EntryPoint @InstallIn(SingletonComponent::class)
interface ScheduledIncomeEntryPoint { fun coordinator(): ScheduledIncomeCoordinator }

class ScheduledIncomeWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = try {
        val coordinator = EntryPointAccessors.fromApplication(applicationContext, ScheduledIncomeEntryPoint::class.java).coordinator()
        coordinator.reconcile()
        Result.success()
    } catch (e: kotlinx.coroutines.CancellationException) { throw e }
      catch (e: Exception) { SafeLog.e("ScheduledIncomeWorker", "RUN_FAILED", e); Result.retry() }
}
