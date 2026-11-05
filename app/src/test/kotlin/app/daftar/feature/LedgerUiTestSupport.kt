package app.daftar.feature

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.daftar.data.db.AppDatabase
import app.daftar.domain.time.AppClock
import app.daftar.root.LedgerGraph
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Fixed "today" for UI ViewModel tests. */
class TestAppClock(var today: LocalDate = LocalDate.of(2026, 10, 13)) : AppClock {
    var millis: Long = today.atTime(10, 0).atZone(ZoneId.of("Asia/Amman")).toInstant().toEpochMilli()
    override fun now(): Instant = Instant.ofEpochMilli(millis)
    override fun zone(): ZoneId = ZoneId.of("Asia/Amman")
}

/**
 * In-memory Room (Robolectric's SQLite) with the production schema callback, so triggers and
 * default categories behave as on device. SQLCipher itself is covered by instrumented tests.
 */
fun inMemoryLedger(clock: TestAppClock = TestAppClock()): Pair<LedgerGraph, AppDatabase> {
    val context: Context = ApplicationProvider.getApplicationContext()
    val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
        .addCallback(AppDatabase.SchemaCallback)
        .allowMainThreadQueries()
        .build()
    return LedgerGraph(database = { db }, clock = clock) to db
}

/** Polls until [condition] holds (Room completes on its own executors). */
fun eventually(timeoutMs: Long = 5_000, condition: () -> Boolean) {
    val end = System.currentTimeMillis() + timeoutMs
    while (System.currentTimeMillis() < end) {
        if (condition()) return
        Thread.sleep(20)
    }
    throw AssertionError("condition not met within $timeoutMs ms")
}
