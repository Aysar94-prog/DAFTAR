package app.daftar.work

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import app.daftar.data.db.AppDatabase
import app.daftar.data.ops.FinancialOps
import app.daftar.data.ops.NewObligation
import app.daftar.data.schedule.ObligationReminderSource
import app.daftar.data.schedule.ReminderEngine
import app.daftar.data.schedule.ReminderPoster
import app.daftar.domain.Outcome
import app.daftar.domain.money.Currency
import app.daftar.domain.money.Money
import app.daftar.domain.obligation.ObligationType
import app.daftar.domain.reminder.DueReminder
import app.daftar.domain.reminder.ReminderPlanner
import app.daftar.domain.time.AppClock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** M03-P03-T01: reminder reconciliation on a real (in-memory) ledger with a movable clock and zone. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class ReminderEngineTest {

    private class MovableClock(var instant: Instant, var zoneId: ZoneId) : AppClock {
        override fun now(): Instant = instant
        override fun zone(): ZoneId = zoneId
    }

    private class FakePoster : ReminderPoster {
        val posted = mutableListOf<DueReminder>()
        val summaries = mutableListOf<List<DueReminder>>()
        val cancelled = mutableListOf<Int>()
        override fun post(reminder: DueReminder) { posted += reminder }
        override fun postSummary(reminders: List<DueReminder>) { summaries += reminders }
        override fun cancel(notificationId: Int) { cancelled += notificationId }
    }

    private val amman = ZoneId.of("Asia/Amman")
    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var db: AppDatabase
    private lateinit var ops: FinancialOps
    private val clock = MovableClock(at("2026-10-01", "10:00"), amman)
    private val poster = FakePoster()
    private val bills = "sys.expense.bills"

    private fun at(date: String, time: String, zone: ZoneId = amman) = LocalDate.parse(date).atTime(LocalTime.parse(time)).atZone(zone).toInstant()

    private fun engine() = ReminderEngine(db, clock, listOf(ObligationReminderSource(db, clock)), poster)

    @Before
    fun setUp() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).addCallback(AppDatabase.SchemaCallback).build()
        ops = FinancialOps(db, clock)
        ops.enableCurrency(Currency.JOD, makeDefault = true)
    }

    @After fun tearDown() = db.close()

    private suspend fun bill(due: String, offsets: Set<Int> = setOf(1, 3), title: String = "Electricity"): String {
        val r = ops.createObligation("UI:$title", NewObligation(ObligationType.BILL, title, Money(45_000, Currency.JOD), bills,
            LocalDate.parse(due), reminderOffsets = ReminderPlanner.maskOf(offsets)))
        return (r as Outcome.Ok).value.value
    }

    private fun log() = runBlocking { db.reminderLogDao().all() }

    // TC-NTF-01 + TC-NTF-04: one reminder per offset, at 09:00, never twice.
    @Test
    fun onePerOffsetOnlyOnce() = runBlocking {
        bill("2026-10-20")
        assertEquals(at("2026-10-17", "09:00"), engine().run())
        clock.instant = at("2026-10-17", "09:05")
        assertEquals(at("2026-10-19", "09:00"), engine().run())
        assertEquals(listOf(3), poster.posted.map { it.key.offsetDays })
        engine().run(); engine().run() // the worker restarted twice
        assertEquals(1, poster.posted.size)
        clock.instant = at("2026-10-19", "09:00")
        assertNull(engine().run())
        assertEquals(listOf(3, 1), poster.posted.map { it.key.offsetDays })
        assertEquals(2, log().size)
        assertTrue(poster.summaries.isEmpty())
    }

    // TC-NTF-04 / INV-27: two runs at the same moment (worker + app) post once.
    @Test
    fun concurrentRunsPostOnce() = runBlocking {
        bill("2026-10-04", offsets = setOf(1))
        clock.instant = at("2026-10-03", "09:30")
        (1..4).map { async { engine().run() } }.awaitAll()
        assertEquals(1, poster.posted.size)
        assertEquals(1, log().size)
    }

    // TC-NTF-02: paid or cancelled obligations get no reminder, and a shown one is withdrawn.
    @Test
    fun paidAndCancelledAreNotReminded() = runBlocking {
        val paid = bill("2026-10-10", title = "Paid")
        val cancelled = bill("2026-10-10", title = "Cancelled")
        clock.instant = at("2026-10-07", "09:30")
        engine().run()
        assertEquals(2, poster.posted.size)
        val o = db.obligationDao().find(paid)!!
        ops.payObligation(paid, o.dueRevision, o.version, Money(45_000, Currency.JOD), LocalDate.parse("2026-10-07"))
        ops.cancelObligation("UI:c", cancelled, 1)
        engine().run()
        assertEquals(2, poster.cancelled.size) // both shown notifications withdrawn
        clock.instant = at("2026-10-09", "09:30") // the 1-day reminders would be due now
        assertNull(engine().run())
        assertEquals(2, poster.posted.size)
    }

    // TC-NTF-03: a postponement cancels the old reminder and plans the new date.
    @Test
    fun postponeReplansAndCancelsOld() = runBlocking {
        val id = bill("2026-10-10")
        clock.instant = at("2026-10-07", "09:30")
        engine().run()
        val old = poster.posted.single()
        ops.postponeObligation("UI:p", id, 1, LocalDate.parse("2026-10-25"))
        val next = engine().run()
        assertEquals(listOf(ReminderPlanner.notificationId(old.key)), poster.cancelled)
        assertEquals(at("2026-10-22", "09:00"), next)
        clock.instant = at("2026-10-22", "09:00")
        engine().run()
        assertEquals(1, poster.posted.last().key.dueRevision)
    }

    // TC-NTF-05: the device was off for days; missed reminders arrive as one summary.
    @Test
    fun missedRemindersBecomeOneSummary() = runBlocking {
        bill("2026-10-20", offsets = setOf(7, 14), title = "A")
        bill("2026-10-21", offsets = setOf(7), title = "B")
        bill("2026-10-05", offsets = setOf(3), title = "Gone") // due date passed while off
        clock.instant = at("2026-10-16", "12:00")
        engine().run()
        assertTrue(poster.posted.isEmpty())
        assertEquals(1, poster.summaries.size)
        assertEquals(setOf("A", "B"), poster.summaries.single().map { it.target.title }.toSet())
        assertEquals(4, log().size) // includes the expired one, logged as cancelled
        engine().run()
        assertEquals(1, poster.summaries.size)
    }

    // TC-NTF-07 / DR-42: after a zone change, stored dates stay; fire instants follow the new zone.
    @Test
    fun zoneChangeRecomputesFireTimes() = runBlocking {
        bill("2026-10-20", offsets = setOf(1))
        assertEquals(at("2026-10-19", "09:00", amman), engine().run())
        clock.zoneId = ZoneId.of("Europe/London")
        assertEquals(at("2026-10-19", "09:00", ZoneId.of("Europe/London")), engine().run())
        assertEquals("2026-10-20", db.obligationDao().all().single().dueDate)
        assertEquals(at("2026-10-19", "07:30", ZoneId.of("Europe/London")), engine().run(LocalTime.of(7, 30))) // reminder-time setting
    }

    // No reminder for an offset already past when the obligation was created (07 §5.4), none without offsets.
    @Test
    fun noRetroactiveOrUnrequestedReminders() = runBlocking {
        clock.instant = at("2026-10-18", "12:00")
        bill("2026-10-20", offsets = setOf(1, 3, 7), title = "Late")
        bill("2026-10-25", offsets = emptySet(), title = "Silent")
        assertEquals(at("2026-10-19", "09:00"), engine().run())
        assertTrue(poster.posted.isEmpty() && poster.summaries.isEmpty())
    }

    // ADR-012 wiring: one unique "next" work (replaced, cancellable) and one daily periodic work.
    @Test
    fun schedulerEnqueuesUniqueWork() {
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        val wm = WorkManager.getInstance(context)
        val scheduler = ReminderScheduler { wm }
        val now = Instant.parse("2026-10-01T07:00:00Z")
        scheduler.scheduleNext(now.plusSeconds(3_600), now)
        scheduler.scheduleNext(now.plusSeconds(7_200), now) // REPLACE
        assertEquals(1, wm.getWorkInfosForUniqueWork(ReminderScheduler.WORK_NEXT).get().count { it.state == WorkInfo.State.ENQUEUED })
        scheduler.ensurePeriodic(); scheduler.ensurePeriodic()
        val daily = wm.getWorkInfosForUniqueWork(ReminderScheduler.WORK_DAILY).get()
        assertEquals(1, daily.size)
        assertTrue(daily.single().periodicityInfo != null)
        scheduler.scheduleNext(null, now)
        assertTrue(wm.getWorkInfosForUniqueWork(ReminderScheduler.WORK_NEXT).get().all { it.state == WorkInfo.State.CANCELLED })
        scheduler.runNow()
        assertEquals(1, wm.getWorkInfosForUniqueWork(ReminderScheduler.WORK_NOW).get().size)
    }
}
