package app.daftar.feature.transactions

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.daftar.R
import app.daftar.data.repository.ReportSnapshot
import app.daftar.designsystem.DaftarThemeTokens
import app.daftar.domain.metrics.ExpectedItem
import app.daftar.domain.metrics.ExpectedKind
import app.daftar.domain.metrics.Period
import app.daftar.domain.money.Currency
import app.daftar.domain.money.Money
import app.daftar.domain.movement.Classification
import app.daftar.domain.movement.Movement
import app.daftar.feature.reports.ReportsViewModel
import app.daftar.ui.formatMoney
import app.daftar.ui.formatSignedMoney
import java.math.BigInteger
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters

internal enum class SummaryRange { DAY, WEEK, MONTH, YEAR, CUSTOM }
private data class ChartBucket(val period: Period, val label: String, val income: Long, val expense: Long) {
    val net: Long get() = Math.subtractExact(income, expense)
}

@Composable
internal fun SummaryAnalytics(
    vm: ReportsViewModel,
    snapshot: ReportSnapshot,
    period: Period,
    range: SummaryRange,
    currency: Currency,
    incomeTab: Boolean,
    includeFuture: Boolean,
    today: LocalDate,
) {
    val previousPeriod = previousPeriod(period, range)
    val previousSnapshot by produceState<ReportSnapshot?>(null, vm, previousPeriod, currency) {
        vm.graph.reports.observe(previousPeriod, currency).collect { value = it }
    }
    val previous = previousSnapshot?.takeIf { it.period == previousPeriod && it.summary.totals.currency == currency }
    val currentAmount = reportAmount(snapshot, incomeTab, includeFuture)
    val priorAmount = previous?.let { reportAmount(it, incomeTab, includeFuture) }
    val financial = DaftarThemeTokens.financial

    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.tx_summary_compare_title), style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.testTag("tx_summary_compare_heading"))
        if (priorAmount == null) {
            Text(stringResource(R.string.tx_summary_compare_loading), modifier = Modifier.testTag("tx_summary_compare_loading"))
        } else {
            val difference = currentAmount - priorAmount
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(stringResource(R.string.tx_summary_compare_previous, previousPeriod.start, previousPeriod.endInclusive),
                    modifier = Modifier.weight(1f))
                Text(formatMoney(priorAmount), modifier = Modifier.testTag("tx_summary_previous_total"))
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(stringResource(R.string.tx_summary_compare_difference), modifier = Modifier.weight(1f))
                Text(formatSignedMoney(difference),
                    color = if (difference.minor >= 0) financial.moneyIn else financial.moneyOut,
                    modifier = Modifier.testTag("tx_summary_compare_difference_value"))
            }
            if (priorAmount.minor == 0L) {
                Text(stringResource(R.string.tx_summary_compare_zero), modifier = Modifier.testTag("tx_summary_compare_zero"))
            } else {
                val basisPoints = BigInteger.valueOf(difference.minor)
                    .multiply(BigInteger.valueOf(10_000L)).divide(BigInteger.valueOf(priorAmount.minor))
                    .coerceIn(BigInteger.valueOf(Int.MIN_VALUE.toLong()), BigInteger.valueOf(Int.MAX_VALUE.toLong())).toInt()
                Text(stringResource(R.string.tx_summary_compare_percent, if (basisPoints > 0) "+" else "", basisPoints / 100,
                    kotlin.math.abs(basisPoints % 100)), modifier = Modifier.testTag("tx_summary_compare_percent"))
            }
        }

        val buckets = chartBuckets(snapshot.schedule.movements, snapshot.schedule.expected, period, range, currency,
            includeFuture, today)
        Text(stringResource(R.string.tx_summary_chart_title), style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.testTag("tx_summary_chart_heading"))
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            LegendDot(financial.moneyIn, stringResource(R.string.rpt_income))
            LegendDot(financial.moneyOut, stringResource(R.string.rpt_expense))
            LegendDot(MaterialTheme.colorScheme.primary, stringResource(R.string.tx_summary_net))
        }
        val maxFlow = buckets.maxOfOrNull { maxOf(it.income, it.expense) }?.coerceAtLeast(1L) ?: 1L
        val maxNet = buckets.maxOfOrNull { absLong(it.net) }?.coerceAtLeast(1L) ?: 1L
        val incomeLabel = stringResource(R.string.rpt_income)
        val expenseLabel = stringResource(R.string.rpt_expense)
        val netLabel = stringResource(R.string.tx_summary_net)
        val netColor = MaterialTheme.colorScheme.primary
        val baselineColor = MaterialTheme.colorScheme.outlineVariant
        val maxBarWidthPx = with(androidx.compose.ui.platform.LocalDensity.current) { 18.dp.toPx() }
        val netStrokePx = with(androidx.compose.ui.platform.LocalDensity.current) { 3.dp.toPx() }
        val baselineStrokePx = with(androidx.compose.ui.platform.LocalDensity.current) { 1.dp.toPx() }
        val pointRadiusPx = with(androidx.compose.ui.platform.LocalDensity.current) { 3.dp.toPx() }
        val spoken = buckets.joinToString(". ") {
            "${it.label}: $incomeLabel ${formatMoney(Money(it.income, currency))}, " +
                "$expenseLabel ${formatMoney(Money(it.expense, currency))}, " +
                "$netLabel ${formatSignedMoney(Money(it.net, currency))}"
        }
        Canvas(Modifier.fillMaxWidth().height(156.dp).semantics { contentDescription = spoken }.testTag("tx_summary_chart")) {
            if (buckets.isEmpty()) return@Canvas
            val baseline = size.height * .88f
            val flowHeight = size.height * .66f
            val group = size.width / buckets.size
            val barWidth = minOf(group * .22f, maxBarWidthPx)
            val netPath = Path()
            buckets.forEachIndexed { index, bucket ->
                val center = group * (index + .5f)
                val incomeHeight = flowHeight * bucket.income.toDouble().div(maxFlow).toFloat()
                val expenseHeight = flowHeight * bucket.expense.toDouble().div(maxFlow).toFloat()
                drawRect(financial.moneyIn, Offset(center - barWidth - 2.dp.toPx(), baseline - incomeHeight),
                    androidx.compose.ui.geometry.Size(barWidth, incomeHeight))
                drawRect(financial.moneyOut, Offset(center + 2.dp.toPx(), baseline - expenseHeight),
                    androidx.compose.ui.geometry.Size(barWidth, expenseHeight))
                val normalizedNet = bucket.net.toDouble().div(maxNet).toFloat()
                val y = size.height * .43f - normalizedNet * size.height * .34f
                val point = Offset(center, y)
                if (index == 0) netPath.moveTo(point.x, point.y) else netPath.lineTo(point.x, point.y)
            }
            drawLine(baselineColor, Offset(0f, baseline), Offset(size.width, baseline), baselineStrokePx)
            drawPath(netPath, netColor, style = Stroke(width = netStrokePx))
            buckets.forEachIndexed { index, bucket ->
                val center = group * (index + .5f)
                val y = size.height * .43f - bucket.net.toDouble().div(maxNet).toFloat() * size.height * .34f
                drawCircle(netColor, radius = pointRadiusPx, center = Offset(center, y))
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            buckets.forEach { Text(it.label, style = MaterialTheme.typography.labelSmall) }
        }
        if (buckets.isEmpty()) Text(stringResource(R.string.rpt_empty), modifier = Modifier.testTag("tx_summary_chart_empty"))
    }
}

@Composable
private fun LegendDot(color: androidx.compose.ui.graphics.Color, label: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Canvas(Modifier.padding(top = 5.dp).height(9.dp).fillMaxWidth(.035f)) {
            drawCircle(color)
        }
        Text(label, style = MaterialTheme.typography.labelMedium)
    }
}

private fun reportAmount(snapshot: ReportSnapshot, income: Boolean, includeFuture: Boolean): Money {
    val actual = if (income) snapshot.summary.totals.income else snapshot.summary.totals.expense
    val expected = snapshot.monthlyForecast?.let { if (income) it.income else it.expense } ?: Money.zero(actual.currency)
    return if (includeFuture) actual + expected else actual
}

private fun previousPeriod(period: Period, range: SummaryRange): Period = when (range) {
    SummaryRange.DAY -> Period(period.start.minusDays(1), period.start.minusDays(1))
    SummaryRange.WEEK -> Period(period.start.minusDays(7), period.start.minusDays(1))
    SummaryRange.MONTH -> Period.month(YearMonth.from(period.start).minusMonths(1))
    SummaryRange.YEAR -> Period(LocalDate.of(period.start.year - 1, 1, 1), LocalDate.of(period.start.year - 1, 12, 31))
    SummaryRange.CUSTOM -> {
        val days = ChronoUnit.DAYS.between(period.start, period.endInclusive) + 1
        Period(period.start.minusDays(days), period.start.minusDays(1))
    }
}

private fun chartBuckets(movements: List<Movement>, expected: List<ExpectedItem>, period: Period, range: SummaryRange,
    currency: Currency, includeFuture: Boolean, today: LocalDate): List<ChartBucket> {
    val parts = mutableListOf<Period>()
    var cursor = period.start
    val totalDays = ChronoUnit.DAYS.between(period.start, period.endInclusive) + 1
    while (!cursor.isAfter(period.endInclusive)) {
        val next = when {
            range == SummaryRange.YEAR || (range == SummaryRange.CUSTOM && totalDays > 90) ->
                YearMonth.from(cursor).atEndOfMonth().coerceAtMost(period.endInclusive)
            range == SummaryRange.MONTH || (range == SummaryRange.CUSTOM && totalDays > 14) ->
                cursor.plusDays(6).coerceAtMost(period.endInclusive)
            else -> cursor
        }
        parts += Period(cursor, next)
        cursor = next.plusDays(1)
    }
    return parts.map { bucket ->
        var income = 0L
        var expense = 0L
        movements.forEach { movement ->
            if (movement.reversed || movement.amount.currency != currency || movement.effectiveDate !in bucket || movement.effectiveDate.isAfter(today)) return@forEach
            when (movement.classification) {
                Classification.INCOME -> income = Math.addExact(income, movement.amount.minor)
                Classification.EXPENSE -> expense = Math.addExact(expense, movement.amount.minor)
                else -> Unit
            }
        }
        if (includeFuture) expected.forEach { item ->
            if (item.settled || item.amount.currency != currency || item.dueDate !in bucket || !item.dueDate.isAfter(today)) return@forEach
            when (item.kind) {
                ExpectedKind.INCOME -> income = Math.addExact(income, item.amount.minor)
                ExpectedKind.BILL, ExpectedKind.INSTALLMENT -> expense = Math.addExact(expense, item.amount.minor)
                ExpectedKind.CHECK, ExpectedKind.DEBT -> Unit
            }
        }
        val label = when {
            range == SummaryRange.YEAR || (range == SummaryRange.CUSTOM && totalDays > 90) -> bucket.start.monthValue.toString()
            range == SummaryRange.MONTH || (range == SummaryRange.CUSTOM && totalDays > 14) -> bucket.start.dayOfMonth.toString()
            else -> bucket.start.dayOfMonth.toString()
        }
        ChartBucket(bucket, label, income, expense)
    }
}

private fun absLong(value: Long): Long = if (value == Long.MIN_VALUE) Long.MAX_VALUE else kotlin.math.abs(value)
