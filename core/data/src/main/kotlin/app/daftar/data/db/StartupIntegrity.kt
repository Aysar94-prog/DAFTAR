package app.daftar.data.db

import app.daftar.data.ops.FinancialOps
import app.daftar.domain.time.SystemAppClock
import app.daftar.domain.Outcome
import android.os.CancellationSignal
import android.os.SystemClock
import androidx.sqlite.db.SimpleSQLiteQuery
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Runs on the opener's IO thread before any database consumer can observe Ready. */
internal object StartupIntegrity {
    fun verify(database: AppDatabase, migrated: Boolean = false) {
        val deadline = SystemClock.elapsedRealtime() + 30_000
        val cancellation = CancellationSignal()
        val timer = Executors.newSingleThreadScheduledExecutor { task -> Thread(task, "db-integrity-timeout").apply { isDaemon = true } }
        timer.schedule({ cancellation.cancel() }, 30, TimeUnit.SECONDS)
        try {
            val sql = database.openHelper.writableDatabase
            sql.query(SimpleSQLiteQuery(if (migrated) "PRAGMA integrity_check" else "PRAGMA quick_check"), cancellation).use {
                check(it.moveToFirst() && it.getString(0) == "ok" && !it.moveToNext()) { "Database integrity failed" }
            }
            sql.query(SimpleSQLiteQuery("PRAGMA foreign_key_check"), cancellation).use {
                check(!it.moveToFirst()) { "Database references invalid" }
            }
            runBlocking {
                withTimeout((deadline - SystemClock.elapsedRealtime()).coerceAtLeast(1)) {
                    if (database.debtDao().cacheMismatches().isNotEmpty()) {
                        check(FinancialOps(database, SystemAppClock).repairDebtCaches("startup-cache-${UUID.randomUUID()}") is Outcome.Ok)
                    }
                    check(database.debtDao().cacheMismatches().isEmpty()) { "Debt cache repair failed" }
                }
            }
        } finally { timer.shutdownNow() }
    }
}
