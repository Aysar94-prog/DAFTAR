package app.daftar.domain.metrics

import app.daftar.domain.money.Currency
import app.daftar.domain.money.Money
import app.daftar.domain.movement.CategoryKind
import app.daftar.domain.movement.CategoryRef
import app.daftar.domain.movement.Classification
import app.daftar.domain.movement.Direction
import app.daftar.domain.movement.Movement
import app.daftar.domain.movement.Provenance
import app.daftar.domain.movement.SourceType
import java.time.LocalDate
import java.time.YearMonth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TimelineTest {

    private val today = LocalDate.of(2026, 10, 13)
    private fun jod(minor: Long) = Money(minor, Currency.JOD)

    private fun movement(id: String, date: LocalDate, source: SourceType = SourceType.MANUAL, reversed: Boolean = false,
                         provenance: Provenance = Provenance.USER) =
        Movement(id, Direction.OUT, Classification.EXPENSE, CategoryRef("c", CategoryKind.EXPENSE), jod(1_000), date, source, provenance, reversed)

    private fun bill(id: String, due: LocalDate, settled: Boolean = false) =
        ExpectedItem(ExpectedKind.BILL, id, "Bill $id", jod(5_000), due, settled = settled)

    // TC-TL-01 / INV-26: a paid obligation is one actual event and no longer an expected item.
    @Test
    fun paidObligationIsOneActualEvent() {
        val payment = movement("m1", today, SourceType.OBLIGATION_PAYMENT)
        val tl = TimelineBuilder.build(
            movements = listOf(payment, payment), // duplicated input row must not duplicate the event
            links = mapOf("m1" to setOf(SourceBadge.OBLIGATION)),
            expected = listOf(bill("o1", today.plusDays(2), settled = true), bill("o2", today.plusDays(5))),
            today = today,
        )
        assertEquals(2, tl.events.size)
        val actual = tl.events.filterIsInstance<TimelineEvent.Actual>().single()
        assertEquals(setOf(SourceBadge.OBLIGATION), actual.badges)
        assertEquals(listOf("o2"), tl.events.filterIsInstance<TimelineEvent.Expected>().map { it.item.id })
    }

    // TC-TL-02 shape: a joint settlement is one event carrying both badges.
    @Test
    fun jointSettlementIsOneEventWithTwoBadges() {
        val m = movement("m1", today.minusDays(1), SourceType.CHECK_PAYMENT)
        val tl = TimelineBuilder.build(listOf(m), mapOf("m1" to setOf(SourceBadge.DEBT)), emptyList(), today)
        assertEquals(setOf(SourceBadge.CHECK, SourceBadge.DEBT), (tl.events.single() as TimelineEvent.Actual).badges)
    }

    // Reversed movements never appear; assumed payments show as actual with a tag (02 §8.8).
    @Test
    fun reversedExcludedAssumedTagged() {
        val tl = TimelineBuilder.build(
            listOf(movement("gone", today, reversed = true), movement("auto", today, SourceType.CHECK_PAYMENT, provenance = Provenance.AUTO_ASSUMED)),
            emptyMap(), emptyList(), today,
        )
        val only = tl.events.single() as TimelineEvent.Actual
        assertEquals("auto", only.movement.id)
        assertTrue(only.assumed)
    }

    // Future items on top (latest first), then the "today" divider, then actual events (newest first).
    @Test
    fun orderingTodayDividerAndMonths() {
        val tl = TimelineBuilder.build(
            movements = listOf(movement("a", today.minusDays(20)), movement("b", today), movement("c", today.minusDays(2))),
            links = emptyMap(),
            expected = listOf(bill("soon", today), bill("late", today.minusDays(1)), bill("far", today.plusDays(30))),
            today = today,
        )
        assertEquals(3, tl.todayIndex)
        assertEquals(listOf("far", "soon", "late"), tl.events.take(3).map { (it as TimelineEvent.Expected).item.id })
        assertEquals(listOf("b", "c", "a"), tl.events.drop(3).map { (it as TimelineEvent.Actual).movement.id })
        val expected = tl.events.take(3).map { it as TimelineEvent.Expected }
        assertTrue(expected[1].dueToday && !expected[1].overdue)
        assertTrue(expected[2].overdue)
        assertEquals(listOf(YearMonth.of(2026, 11), YearMonth.of(2026, 10), YearMonth.of(2026, 9)), tl.months.map { it.month })
    }

    // Calendar/agenda use the same expected source, grouped by day; paid items are left out.
    @Test
    fun byDayGroupsOpenItems() {
        val days = TimelineBuilder.byDay(listOf(bill("x", today), bill("y", today), bill("z", today.plusDays(1), settled = true)))
        assertEquals(listOf(today), days.keys.toList())
        assertEquals(2, days.getValue(today).size)
    }
}
