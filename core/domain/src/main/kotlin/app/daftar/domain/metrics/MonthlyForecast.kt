package app.daftar.domain.metrics

import app.daftar.domain.money.Currency
import app.daftar.domain.money.Money

/** Future dated items kept separate from posted movements and ledger balances. */
data class MonthlyForecast(
    val income: Money,
    val expense: Money,
    val principalOut: Money,
    val unclassifiedOut: Money,
) {
    init {
        require(income.currency == expense.currency && income.currency == principalOut.currency && income.currency == unclassifiedOut.currency)
    }

    val currency: Currency get() = income.currency
    val totalIn: Money get() = income
    val totalOut: Money get() = expense + principalOut + unclassifiedOut
    val netChange: Money get() = totalIn - totalOut

    fun addTo(actual: FlowTotals): FlowTotals {
        require(actual.currency == currency)
        return actual.copy(
            income = actual.income + income,
            totalIn = actual.totalIn + totalIn,
            expense = actual.expense + expense,
            principalOut = actual.principalOut + principalOut,
            unclassifiedOut = actual.unclassifiedOut + unclassifiedOut,
            totalOut = actual.totalOut + totalOut,
        )
    }

    companion object {
        fun empty(currency: Currency) = MonthlyForecast(Money.zero(currency), Money.zero(currency), Money.zero(currency), Money.zero(currency))
    }
}
