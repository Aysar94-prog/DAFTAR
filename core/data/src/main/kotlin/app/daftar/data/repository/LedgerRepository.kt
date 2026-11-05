package app.daftar.data.repository

import androidx.room.withTransaction
import app.daftar.data.ops.toDomain
import app.daftar.data.db.AggregateRow
import app.daftar.data.db.AppDatabase
import app.daftar.data.db.BalanceRow
import app.daftar.data.db.OpeningBalanceEntity
import app.daftar.domain.metrics.FlowTotals
import app.daftar.domain.metrics.Period
import app.daftar.domain.money.Currency
import app.daftar.domain.money.Money
import java.time.LocalDate
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * Read side of the ledger (M02-P02-T03). Totals come from SQL aggregates over the encrypted
 * database and must equal `FlowMetrics` on the same data (verified by property tests). Every total
 * is per currency; nothing is converted or combined across currencies (DR-11).
 */
class LedgerRepository(private val db: AppDatabase) {

    private val movements = db.movementDao()

    suspend fun totals(period: Period): Map<Currency, FlowTotals> =
        toTotals(movements.aggregates(period.start.toString(), period.endInclusive.toString()))

    fun observeTotals(period: Period): Flow<Map<Currency, FlowTotals>> =
        movements.observeAggregates(period.start.toString(), period.endInclusive.toString()).map(::toTotals)

    /** One read transaction, using the very same SQL totals as the dashboard/read-side ledger. */
    suspend fun periodSummary(period:Period,currency:Currency):app.daftar.domain.metrics.PeriodSummary = db.withTransaction {
        val totals=totals(period)[currency] ?: app.daftar.domain.metrics.FlowMetrics.totals(emptyList(),currency,period)
        app.daftar.domain.metrics.ComputePeriodSummary.fromTotals(totals,movements.all().map {it.toDomain()},period)
    }

    /** Recorded balance per enabled currency as of [asOf] (opening balance + IN − OUT, 02 §6). */
    suspend fun recordedBalances(asOf: LocalDate): Map<Currency, Money> =
        toBalances(movements.netByCurrency(asOf.toString()), db.openingBalanceDao().all(), enabledCurrencies())

    fun observeRecordedBalances(asOf: LocalDate): Flow<Map<Currency, Money>> =
        movements.observeNetByCurrency(asOf.toString()).map {
            toBalances(it, db.openingBalanceDao().all(), enabledCurrencies())
        }

    private suspend fun enabledCurrencies(): List<Currency> =
        db.currencyDao().all().mapNotNull { Currency.fromCode(it.code) }

    companion object {
        /** Builds domain totals from aggregate rows. Total in/out are summed by direction directly. */
        fun toTotals(rows: List<AggregateRow>): Map<Currency, FlowTotals> =
            rows.groupBy { it.currency }.mapNotNull { (code, list) ->
                val c = Currency.fromCode(code) ?: return@mapNotNull null
                fun sum(predicate: (AggregateRow) -> Boolean) =
                    Money(list.filter(predicate).fold(0L) { acc, r -> Math.addExact(acc, r.totalMinor) }, c)
                c to FlowTotals(
                    currency = c,
                    income = sum { it.classification == "INCOME" },
                    principalIn = sum { it.classification == "PRINCIPAL_IN" },
                    totalIn = sum { it.direction == "IN" },
                    expense = sum { it.classification == "EXPENSE" },
                    principalOut = sum { it.classification == "PRINCIPAL_OUT" },
                    unclassifiedOut = sum { it.classification == "OTHER_OUTFLOW" },
                    totalOut = sum { it.direction == "OUT" },
                )
            }.toMap()

        fun toBalances(net: List<BalanceRow>, openings: List<OpeningBalanceEntity>, enabled: List<Currency>): Map<Currency, Money> {
            val byCode = net.associateBy({ it.currency }, { it.netMinor })
            val openingByCode = openings.associateBy({ it.currency }, { it.amountMinor })
            val codes = (enabled.map { it.code } + byCode.keys).distinct()
            return codes.mapNotNull { code ->
                val c = Currency.fromCode(code) ?: return@mapNotNull null
                c to Money(Math.addExact(openingByCode[code] ?: 0L, byCode[code] ?: 0L), c)
            }.toMap()
        }
    }
}
