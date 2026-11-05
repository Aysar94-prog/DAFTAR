package app.daftar.domain.metrics

import app.daftar.domain.debt.DebtDirection
import app.daftar.domain.money.Currency
import app.daftar.domain.money.Money
import app.daftar.domain.movement.Classification
import app.daftar.domain.movement.Movement
import app.daftar.domain.movement.Provenance
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit

/**
 * The horizon of the dashboard "upcoming" section and the projected position (02 §6.1): the default
 * is until the end of the current month, with 30- and 90-day options. A horizon never ends before
 * today, so an empty month still shows today's obligations.
 */
enum class DashboardHorizon {
    MONTH_END,
    DAYS_30,
    DAYS_90,
    ;

    fun end(today: LocalDate): LocalDate = when (this) {
        MONTH_END -> YearMonth.from(today).atEndOfMonth()
        DAYS_30 -> today.plusDays(30)
        DAYS_90 -> today.plusDays(90)
    }
}

/** FR-DASH-06: the projected position of one currency (02 §6.1, DR-23, DR-36). */
data class ProjectedPosition(
    val currency: Currency,
    /**
     * Recorded balance + scheduled income in the horizon − upcoming obligations/checks − payable debts due in the
     * horizon + confirmed unpaid coverage (never below nothing: the coverage clip of INV-20 applies).
     */
    val projected: Money,
    /** Money I expect to collect inside the horizon; never added to [projected] by default. */
    val expectedReceivable: Money,
    /** DR-23: an open payable debt and an active check in the horizon with no confirmed "covers" link. */
    val possibleOverlap: Boolean,
    val scheduledIncome: Money = Money.zero(currency),
)

/** FR-DASH-04: open obligations and checks (never debts) whose effective due date is inside the horizon. */
data class UpcomingObligations(val currency: Currency, val total: Money, val items: List<ExpectedItem>)

/** FR-DASH-05: open debts per direction and currency; the remaining amount comes from settlements only (DR-35). */
data class DebtSummary(val currency: Currency, val receivable: Money, val payable: Money)

/**
 * FR-DASH-09 / DR-37: what the review card announces before it is opened. Counts match SCR-20/21:
 * "دفعات للمراجعة" is unclassified outflows (paid checks and manual ones), [assumedCount] is the
 * auto-assumed subset, [repairs] are checks needing repair/classification, [unapplied] are linked
 * check payments not yet applied to their debt and [drafts] are unfinished checks.
 */
data class ReviewCard(
    val reviewCount: Int,
    val reviewAmounts: List<Money>,
    val assumedCount: Int,
    val assumedAmounts: List<Money>,
    val repairs: Int,
    val unapplied: Int,
    val drafts: Int,
    val oldestDraftDays: Int?,
) {
    val isEmpty: Boolean
        get() = reviewCount == 0 && assumedCount == 0 && repairs == 0 && unapplied == 0 && drafts == 0
}

/** A paid check with a live settlement, as the review card counts it (05 SCR-20/21). */
data class ReviewPaymentInput(val checkId: String, val movement: Movement, val unappliedDebtIds: List<String>)

/** Everything the dashboard shows for one horizon. Pre-sorted; the UI only renders (05 SCR-05). */
data class DashboardMetrics(
    val today: LocalDate,
    val horizonEnd: LocalDate,
    val projections: List<ProjectedPosition>,
    val upcoming: List<UpcomingObligations>,
    val debts: List<DebtSummary>,
    val nearest: List<ExpectedItem>,
    val review: ReviewCard,
) {
    fun projection(currency: Currency): ProjectedPosition? = projections.find { it.currency == currency }

    fun upcomingFor(currency: Currency): UpcomingObligations? = upcoming.find { it.currency == currency }

    fun debtsFor(currency: Currency): DebtSummary? = debts.find { it.currency == currency }

    /** The warning is shown once, above the projected card, when any currency can double count. */
    val possibleOverlap: Boolean get() = projections.any { it.possibleOverlap }
}

/**
 * Pure dashboard metrics (02 §6.1, 03 UC-25 `ComputeDashboard`, FR-DASH-04/05/06/09). The repository
 * supplies the rows from one read transaction; nothing here reads storage or mixes currencies.
 */
object DashboardBuilder {

    /** SCR-05: "أقرب 5 استحقاقات". */
    const val NEAREST_LIMIT = 5

    private val itemOrder = compareBy<ExpectedItem>({ it.dueDate }, { it.title }, { it.id })

    /**
     * @param balances recorded balance per enabled currency (opening balance + IN − OUT, 02 §6).
     * @param expected open expected items from every source (`TimelineRepository`), debts included.
     * @param coverage confirmed "covers" links; the INV-20 clip is applied at display time.
     * @param debts open debts (`remaining > 0`); a debt without a due date never enters the horizon.
     */
    fun build(
        today: LocalDate,
        horizon: DashboardHorizon,
        balances: Map<Currency, Money>,
        expected: List<ExpectedItem>,
        coverage: List<ExpectedCoverage>,
        debts: List<DebtReportItem>,
        review: ReviewCard,
    ): DashboardMetrics {
        val end = horizon.end(today)
        val open = expected.filterNot { it.settled }.distinctBy { it.kind to it.id }
        // Overdue open items are still obligations (§8.8/§16), so the horizon is "due on or before".
        val inHorizon = open.filter { !it.dueDate.isAfter(end) }
        val currencies = (balances.keys + inHorizon.map { it.amount.currency } + debts.map { it.remaining.currency })
            .toSortedSet()
        val upcoming = inHorizon.filter { it.kind != ExpectedKind.DEBT && it.kind != ExpectedKind.INCOME }
            .groupBy { it.amount.currency }
            .map { (currency, items) -> UpcomingObligations(currency, sumOf(items.map { it.amount }, currency), items.sortedWith(itemOrder)) }
            .sortedBy { it.currency.code }
        val projections = currencies.map { currency ->
            val items = inHorizon.filter { it.amount.currency == currency }
            val forecast = ExpectedTotals.forecastAmounts(items, coverage).values.fold(0L) { sum, m -> Math.addExact(sum, m.minor) }
            val balance = balances[currency]?.minor ?: 0L
            val income = items.filter { it.kind == ExpectedKind.INCOME }.fold(0L) { sum, item -> Math.addExact(sum, item.amount.minor) }
            val receivable = debts.filter {
                it.remaining.currency == currency && it.direction == DebtDirection.RECEIVABLE && dueInside(it.due, end)
            }.fold(0L) { sum, d -> Math.addExact(sum, d.remaining.minor) }
            ProjectedPosition(
                currency = currency,
                projected = Money(Math.subtractExact(Math.addExact(balance, income), forecast), currency),
                expectedReceivable = Money(receivable, currency),
                possibleOverlap = overlap(items, coverage),
                scheduledIncome = Money(income, currency),
            )
        }
        val summaries = currencies.map { currency ->
            val rows = debts.filter { it.remaining.currency == currency }
            fun byDirection(direction: DebtDirection) =
                sumOf(rows.filter { it.direction == direction }.map { it.remaining }, currency)
            DebtSummary(currency, byDirection(DebtDirection.RECEIVABLE), byDirection(DebtDirection.PAYABLE))
        }
        return DashboardMetrics(
            today = today,
            horizonEnd = end,
            projections = projections,
            upcoming = upcoming,
            debts = summaries,
            nearest = inHorizon.sortedWith(itemOrder).take(NEAREST_LIMIT),
            review = review,
        )
    }

    /**
     * FR-DASH-09 counts, exactly as the review list groups them (05 SCR-20/21). [otherUnclassified]
     * are manual `OTHER_OUTFLOW` movements that are not a check payment.
     */
    fun reviewCard(
        payments: List<ReviewPaymentInput>,
        otherUnclassified: List<Movement>,
        repairs: Int,
        draftDates: List<LocalDate>,
        today: LocalDate,
    ): ReviewCard {
        val rows = payments.distinctBy { it.checkId }.filter { !it.movement.reversed }
        val review = rows.filter { it.movement.classification == Classification.OTHER_OUTFLOW }
        val assumed = rows.filter { it.movement.provenance == Provenance.AUTO_ASSUMED }
        val extra = otherUnclassified.filter { !it.reversed }.distinctBy { it.id }
        return ReviewCard(
            reviewCount = review.size + extra.size,
            reviewAmounts = amounts(review.map { it.movement } + extra),
            assumedCount = assumed.size,
            assumedAmounts = amounts(assumed.map { it.movement }),
            repairs = repairs,
            unapplied = rows.sumOf { it.unappliedDebtIds.distinct().size },
            drafts = draftDates.size,
            oldestDraftDays = draftDates.minOrNull()?.let { ChronoUnit.DAYS.between(it, today).coerceAtLeast(0).toInt() },
        )
    }

    private fun amounts(rows: List<Movement>): List<Money> =
        rows.groupBy { it.amount.currency }.map { (currency, list) -> sumOf(list.map { it.amount }, currency) }
            .sortedBy { it.currency.code }

    private fun sumOf(rows: List<Money>, currency: Currency): Money =
        Money(rows.fold(0L) { sum, m -> Math.addExact(sum, m.minor) }, currency)

    private fun dueInside(due: LocalDate?, end: LocalDate): Boolean = due != null && !due.isAfter(end)

    /**
     * DR-23: warn when an open payable debt and an active check are due in the horizon and the pair
     * has no confirmed "covers" link, so the aggregate may count the same obligation twice.
     */
    private fun overlap(items: List<ExpectedItem>, coverage: List<ExpectedCoverage>): Boolean {
        val checks = items.filter { it.kind == ExpectedKind.CHECK }
        val payable = items.filter { it.kind == ExpectedKind.DEBT }
        if (checks.isEmpty() || payable.isEmpty()) return false
        return checks.any { check ->
            payable.any { debt -> coverage.none { it.checkId == check.id && it.debtId == debt.id } }
        }
    }
}
