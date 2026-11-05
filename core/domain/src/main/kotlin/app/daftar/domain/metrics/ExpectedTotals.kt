package app.daftar.domain.metrics

import app.daftar.domain.money.Money
import java.time.LocalDate

/** Undated or incomplete legacy checks stay visible without invented financial values. */
data class ExpectedIssue(val id: String, val title: String, val amount: Money?, val dueDate: LocalDate?)
data class ExpectedCoverage(val checkId: String, val debtId: String, val amount: Money)

/** DR-36: both records retain their amounts. Only the combined view deducts explicit live coverage.
 * Each minor unit of a check or a debt may be deducted at most once, including multiple links. */
object ExpectedTotals {
    fun sum(items: List<ExpectedItem>, coverage: List<ExpectedCoverage> = emptyList()): List<Money> =
        forecastAmounts(items,coverage).values.groupBy {it.currency}.map {(currency,rows)->Money(rows.fold(0L){sum,row->Math.addExact(sum,row.minor)},currency)}

    /** Deduct coverage from the debt contribution; retain the original items for display. */
    fun forecastAmounts(items:List<ExpectedItem>,coverage:List<ExpectedCoverage> = emptyList()):Map<Pair<ExpectedKind,String>,Money> {
        val open = items.filterNot { it.settled }.distinctBy { it.kind to it.id }
        val budgets = open.associate { (it.kind to it.id) to it.amount.minor }.toMutableMap()
        val amounts=open.associate {(it.kind to it.id) to if(it.kind == ExpectedKind.INCOME) Money.zero(it.amount.currency) else it.amount}.toMutableMap()
        for (link in coverage.distinct().sortedWith(compareBy({ it.checkId }, { it.debtId }))) {
            val check = open.find { it.kind == ExpectedKind.CHECK && it.id == link.checkId } ?: continue
            val debt = open.find { it.kind == ExpectedKind.DEBT && it.id == link.debtId } ?: continue
            if (check.amount.currency != debt.amount.currency || link.amount.currency != check.amount.currency) continue
            val ck = check.kind to check.id; val dk = debt.kind to debt.id
            val deduct = minOf(link.amount.minor.coerceAtLeast(0), budgets.getValue(ck), budgets.getValue(dk))
            budgets[ck] = budgets.getValue(ck) - deduct; budgets[dk] = budgets.getValue(dk) - deduct
            amounts[dk]=Money(amounts.getValue(dk).minor-deduct,debt.amount.currency)
        }
        return amounts
    }
}
