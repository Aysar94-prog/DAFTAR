package app.daftar.domain.metrics

import app.daftar.domain.money.Money
import app.daftar.domain.movement.Movement
import app.daftar.domain.movement.Provenance
import app.daftar.domain.movement.SourceType
import java.time.LocalDate
import java.time.YearMonth

/** Where an actual event came from; a joint settlement (check paying a debt, M04) carries two badges. */
enum class SourceBadge { OBLIGATION, CHECK, DEBT }

/** Kinds of future items (07 §6): obligations now; checks and debts are sources added in M04. */
enum class ExpectedKind { BILL, INSTALLMENT, CHECK, DEBT, INCOME }

/**
 * A future item that is still open. [settled] is true when its record has a live settlement; such
 * items are never shown as expected (INV-26) even if a stale status says otherwise.
 */
data class ExpectedItem(
    val kind: ExpectedKind,
    val id: String,
    val title: String,
    val amount: Money,
    val dueDate: LocalDate,
    val postponed: Boolean = false,
    val settled: Boolean = false,
    val processingState: String = "NONE",
)

sealed interface TimelineEvent {
    val date: LocalDate

    /** Money that actually moved: exactly one event per non-reversed movement. */
    data class Actual(val movement: Movement, val badges: Set<SourceBadge>) : TimelineEvent {
        override val date: LocalDate get() = movement.effectiveDate
        /** Shown as actual with an "assumed paid" tag (02 §8.8). */
        val assumed: Boolean get() = movement.provenance == Provenance.AUTO_ASSUMED
    }

    data class Expected(val item: ExpectedItem, val dueToday: Boolean, val overdue: Boolean) : TimelineEvent {
        override val date: LocalDate get() = item.dueDate
    }
}

data class TimelineMonth(val month: YearMonth, val events: List<TimelineEvent>)

/**
 * The merged timeline, newest first: expected items (future, top) then actual events (past).
 * [todayIndex] is where the "today" divider goes in [events]: everything before it is expected.
 */
data class Timeline(val events: List<TimelineEvent>, val todayIndex: Int, val issues: List<ExpectedIssue> = emptyList()) {
    val months: List<TimelineMonth>
        get() = events.groupBy { YearMonth.from(it.date) }.map { (m, e) -> TimelineMonth(m, e) }
}

/** BuildTimeline (07 §6, 02 §16, INV-26). Pure: the repository supplies the rows. */
object TimelineBuilder {

    /**
     * @param movements all movements, including reversed ones (they are excluded here).
     * @param links extra source badges per movement id (settlement tables); merged with the
     *   movement's own source type, so a joint settlement is one event with two badges.
     * @param expected open future items from every source.
     */
    fun build(
        movements: Collection<Movement>,
        links: Map<String, Set<SourceBadge>>,
        expected: Collection<ExpectedItem>,
        today: LocalDate,
    ): Timeline {
        val actual = movements.asSequence()
            .filter { !it.reversed }
            .distinctBy { it.id }
            .map { m -> TimelineEvent.Actual(m, setOfNotNull(badgeOf(m.sourceType)) + links[m.id].orEmpty()) }
            .sortedWith(compareByDescending<TimelineEvent.Actual> { it.date }.thenByDescending { it.movement.id })
            .toList()
        val future = expected.asSequence()
            .filter { !it.settled }
            .distinctBy { it.kind to it.id }
            .map { TimelineEvent.Expected(it, dueToday = it.dueDate == today, overdue = it.dueDate.isBefore(today)) }
            .sortedWith(compareByDescending<TimelineEvent.Expected> { it.date }.thenBy { it.item.title })
            .toList()
        return Timeline(future + actual, todayIndex = future.size)
    }

    private fun badgeOf(source: SourceType): SourceBadge? = when (source) {
        SourceType.OBLIGATION_PAYMENT -> SourceBadge.OBLIGATION
        SourceType.CHECK_PAYMENT -> SourceBadge.CHECK
        SourceType.DEBT_ORIGINATION, SourceType.DEBT_SETTLEMENT -> SourceBadge.DEBT
        SourceType.MANUAL -> null
    }

    /** Calendar / agenda (SCR-12) use the same expected items, grouped by due day (07 §6). */
    fun byDay(expected: Collection<ExpectedItem>): Map<LocalDate, List<ExpectedItem>> =
        expected.filter { !it.settled }.groupBy { it.dueDate }.toSortedMap()
}
