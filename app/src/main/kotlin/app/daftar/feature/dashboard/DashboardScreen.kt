package app.daftar.feature.dashboard

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Assessment
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.RateReview
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.daftar.R
import app.daftar.data.db.CategoryEntity
import app.daftar.data.repository.DashboardSnapshot
import app.daftar.domain.metrics.DashboardHorizon
import app.daftar.domain.metrics.ExpectedItem
import app.daftar.domain.metrics.ExpectedKind
import app.daftar.domain.metrics.PeriodSummary
import app.daftar.domain.metrics.ReviewCard
import app.daftar.domain.money.Currency
import app.daftar.domain.money.Money
import app.daftar.domain.movement.Movement
import app.daftar.ui.categoryName
import app.daftar.ui.classificationLabel
import app.daftar.ui.formatMoney
import java.time.format.DateTimeFormatter
import java.util.Locale

private val monthFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.forLanguageTag("ar"))

/**
 * SCR-05 dashboard: the three questions at a glance. Every aggregate is per selected currency and
 * nothing is converted (DR-11/DR-22). The top bar keeps the reports, review and settings entry
 * points that earlier milestones exposed (tests and muscle memory rely on them).
 */
@Composable
fun DashboardScreen(
    vm: DashboardViewModel,
    onSettings: () -> Unit,
    onReports: () -> Unit,
    onReview: () -> Unit,
    onUpcoming: () -> Unit,
    onDebts: () -> Unit,
    onTransactions: () -> Unit,
    onChecks: () -> Unit,
    onExpected: (ExpectedItem) -> Unit,
    onMovement: (String) -> Unit,
    onNewExpense: () -> Unit,
    onNewCheck: () -> Unit,
    onNewBill: () -> Unit,
    onExport: () -> Unit = {},
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val horizon by vm.horizon.collectAsStateWithLifecycle()
    val includeFuture by vm.includeFutureInMonth.collectAsStateWithLifecycle()
    val snapshot = state.snapshot
    androidx.compose.runtime.LaunchedEffect(snapshot != null) {
        if (snapshot != null) {
            androidx.compose.runtime.withFrameNanos { }
            app.daftar.performance.PerformanceTrace.finishUnlock()
        }
    }
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp).testTag("screen_HOME"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        DashboardTopBar(todayMonth = monthFormat.format(vm.today), review = snapshot?.metrics?.review,
            onReview = onReview, onReports = onReports, onSettings = onSettings)
        app.daftar.feature.backup.BackupReminder(onExport)
        when {
            state.error -> ErrorCard(onRetry = vm::retry)
            snapshot == null -> CircularProgressIndicator(Modifier.testTag("dashboard_loading"))
            !snapshot.hasAnyData -> EmptyCard(onNewExpense, onNewCheck, onNewBill)
            else -> DashboardBody(snapshot, state.currency, horizon, includeFuture, vm, onReview, onUpcoming, onDebts, onTransactions,
                onChecks, onExpected, onMovement)
        }
    }
}

@Composable
private fun DashboardTopBar(todayMonth: String, review: ReviewCard?, onReview: () -> Unit, onReports: () -> Unit, onSettings: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(todayMonth, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f).semantics { heading() }.testTag("dashboard_month"))
        val count = review?.let { it.reviewCount + it.assumedCount + it.repairs + it.unapplied + it.drafts } ?: 0
        TextButton(onReview, modifier = Modifier.testTag("open_check_review")) {
            Icon(Icons.Filled.RateReview, contentDescription = null)
            Spacer(Modifier.width(4.dp))
            Text(if (count > 0) "${stringResource(R.string.review_title)} ($count)" else stringResource(R.string.review_title))
        }
        IconButton(onReports, modifier = Modifier.testTag("open_reports")) {
            Icon(Icons.Filled.Assessment, contentDescription = stringResource(R.string.rpt_title))
        }
        IconButton(onSettings, modifier = Modifier.testTag("open_settings")) {
            Icon(Icons.Filled.Settings, contentDescription = stringResource(R.string.settings_title))
        }
    }
}

@Composable
private fun DashboardBody(
    snapshot: DashboardSnapshot,
    currency: Currency,
    horizon: DashboardHorizon,
    includeFuture: Boolean,
    vm: DashboardViewModel,
    onReview: () -> Unit,
    onUpcoming: () -> Unit,
    onDebts: () -> Unit,
    onTransactions: () -> Unit,
    onChecks: () -> Unit,
    onExpected: (ExpectedItem) -> Unit,
    onMovement: (String) -> Unit,
) {
    val metrics = snapshot.metrics
    BalanceCard(snapshot, currency, includeFuture, vm)
    MonthCard(snapshot, currency, includeFuture, vm, onReview)
    CategoryChartCard(snapshot, currency)
    metrics.review.takeUnless { it.isEmpty }?.let { ReviewCardSection(it, snapshot.issues.size, onReview, onChecks) }
    UpcomingCard(snapshot, currency, horizon, vm, onUpcoming, onExpected)
    ProjectedCard(metrics.projection(currency), onExpected)
    DebtsCard(snapshot, currency, onDebts)
    RecentCard(snapshot, onMovement, onTransactions)
}

@Composable
private fun BalanceCard(snapshot: DashboardSnapshot, currency: Currency, includeFuture: Boolean, vm: DashboardViewModel) {
    val forecast = snapshot.monthlyForecast(currency)
    val totals = if (includeFuture) forecast.addTo(snapshot.summary(currency).totals) else snapshot.summary(currency).totals
    val opening = snapshot.balance(currency) - snapshot.monthNet(currency)
    val result = opening + totals.netChange
    var showCurrencies by rememberSaveable { mutableStateOf(false) }
    val others = snapshot.otherCurrencies(currency)
    val financial = app.daftar.designsystem.DaftarThemeTokens.financial
    Card(Modifier.fillMaxWidth().testTag("dashboard_balance_card"),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.dash_balance_title), style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(!includeFuture, { vm.setIncludeFutureInMonth(false) }, label = { Text(stringResource(R.string.month_view_actual)) }, modifier = Modifier.testTag("dashboard_month_actual"))
                FilterChip(includeFuture, { vm.setIncludeFutureInMonth(true) }, label = { Text(stringResource(R.string.month_view_forecast)) }, modifier = Modifier.testTag("dashboard_month_forecast"))
            }
            Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(stringResource(R.string.month_result_balance), style = MaterialTheme.typography.bodyMedium)
                Text(formatMoney(result),
                    color = if (result.minor >= 0) financial.moneyIn else financial.moneyOut,
                    style = MaterialTheme.typography.headlineLarge,
                    modifier = Modifier.testTag("dashboard_balance_${currency.code}"))
                Text(stringResource(when { totals.netChange.minor > 0 -> R.string.month_surplus; totals.netChange.minor < 0 -> R.string.month_deficit; else -> R.string.month_balanced }))
            }
            AmountRow(R.string.month_opening_balance, opening, "dashboard_month_opening")
            AmountRow(R.string.rpt_net, totals.netChange, "dashboard_month_net_${currency.code}")
            Text(stringResource(R.string.dash_not_bank), style = MaterialTheme.typography.bodySmall)
            if (others.isNotEmpty()) {
                TextButton({ showCurrencies = !showCurrencies }, modifier = Modifier.testTag("dashboard_other_currencies")) { Text(stringResource(R.string.dash_other_currencies)) }
                if (showCurrencies) others.forEach { row ->
                    TextButton({ vm.chooseCurrency(row.currency.code) }, modifier = Modifier.testTag("dashboard_other_currency_${row.currency.code}")) { Text(row.currency.code) }
                }
            }
        }
    }
}

/** FR-DASH-02/03 / DR-21: total in and out are prominent; income and expense are the narrower parts. */
@Composable
private fun MonthCard(snapshot: DashboardSnapshot, currency: Currency, includeFuture: Boolean,
    vm: DashboardViewModel, onReview: () -> Unit) {
    val summary = snapshot.summary(currency)
    val forecast = snapshot.monthlyForecast(currency)
    val totals = if (includeFuture) forecast.addTo(summary.totals) else summary.totals
    var showDetails by rememberSaveable { mutableStateOf(false) }
    val financial = app.daftar.designsystem.DaftarThemeTokens.financial
    Card(Modifier.fillMaxWidth().testTag("dashboard_month_card")) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.dash_month_title), style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
            if (includeFuture) Text(stringResource(R.string.month_view_forecast_note), style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.testTag("dashboard_month_forecast_note"))
            if (forecast.income.minor > 0) AmountRow(R.string.rpt_scheduled_income, forecast.income, "dashboard_month_scheduled_income")
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                MonthFigure(R.string.dash_month_in, totals.totalIn, financial.moneyIn, "dashboard_month_in", Modifier.weight(1f))
                MonthFigure(R.string.dash_month_out, totals.totalOut, financial.moneyOut, "dashboard_month_out", Modifier.weight(1f))
                MonthFigure(R.string.rpt_net, totals.netChange,
                    if (totals.netChange.minor >= 0) financial.moneyIn else financial.moneyOut, "dashboard_month_net", Modifier.weight(1f))
            }
            TextButton({ showDetails = !showDetails }, modifier = Modifier.fillMaxWidth().testTag("dashboard_month_details_toggle")) {
                Text(stringResource(if (showDetails) R.string.dash_month_hide_details else R.string.dash_month_details))
                Spacer(Modifier.width(4.dp))
                Icon(if (showDetails) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown, contentDescription = null)
            }
            if (showDetails) {
                AmountRow(R.string.dash_month_income, totals.income, "dashboard_month_income")
                AmountRow(R.string.dash_month_expense, totals.expense, "dashboard_month_expense")
                AmountRow(R.string.dash_month_principal, totals.principalOut, "dashboard_month_principal")
                Text(stringResource(when { totals.netChange.minor > 0 -> R.string.month_surplus; totals.netChange.minor < 0 -> R.string.month_deficit; else -> R.string.month_balanced }), modifier = Modifier.testTag("dashboard_month_net_sign"))
                TextButton(onReview, enabled = summary.reviewCount > 0, modifier = Modifier.testTag("dashboard_month_review")) {
                    Text(stringResource(R.string.dash_month_review, summary.reviewCount))
                }
                if (summary.assumedCount > 0) {
                    TextButton(onReview, modifier = Modifier.testTag("dashboard_month_assumed")) {
                        Text(stringResource(R.string.dash_month_assumed, formatMoney(summary.assumedOut)))
                    }
                    Text(stringResource(R.string.dash_month_assumed_count, summary.assumedCount), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

/** One big month figure (in, out or net) in the three-number summary row. */
@Composable
private fun MonthFigure(label: Int, amount: Money, color: Color, tag: String, modifier: Modifier = Modifier) {
    Column(modifier.semantics(mergeDescendants = true) {}.testTag(tag), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(stringResource(label), style = MaterialTheme.typography.labelMedium)
        Text(if (label == R.string.rpt_net) app.daftar.ui.formatSignedMoney(amount) else formatMoney(amount),
            color = color, style = MaterialTheme.typography.titleLarge)
    }
}

/** Simple chart: the month's expenses by category; the longest bar is the largest category. */
@Composable
private fun CategoryChartCard(snapshot: DashboardSnapshot, currency: Currency) {
    val rows = snapshot.summary(currency).expenseCategories.filter { it.amount.minor > 0 }.take(5)
    if (rows.isEmpty()) return
    val max = rows.maxOf { it.amount.minor }
    val financial = app.daftar.designsystem.DaftarThemeTokens.financial
    Card(Modifier.fillMaxWidth().testTag("dashboard_category_card")) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(R.string.dash_categories_title), style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
            rows.forEach { row ->
                val name = row.categoryId?.let { id -> snapshot.categories.find { it.id == id } }?.let { categoryName(it, decorated = false) }
                    ?: stringResource(R.string.rpt_uncategorized)
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(name, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        Text(formatMoney(row.amount), style = MaterialTheme.typography.bodyMedium)
                    }
                    Box(Modifier.fillMaxWidth().height(8.dp).background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(4.dp))) {
                        Box(Modifier.fillMaxWidth((row.amount.minor.toFloat() / max.toFloat()).coerceIn(0.03f, 1f))
                            .height(8.dp).background(financial.moneyOut, RoundedCornerShape(4.dp)))
                    }
                }
            }
        }
    }
}

/** FR-DASH-09: appears only when there is something to review; announces its item count. */
@Composable
private fun ReviewCardSection(review: ReviewCard, issues: Int, onReview: () -> Unit, onChecks: () -> Unit) {
    val title = stringResource(R.string.dash_review_title)
    val payments = if (review.reviewCount > 0) stringResource(R.string.dash_review_payments, review.reviewCount) else null
    val assumed = if (review.assumedCount > 0) stringResource(R.string.dash_review_assumed, review.assumedCount) else null
    val repairs = if (review.repairs > 0) stringResource(R.string.dash_review_repairs, review.repairs) else null
    val unapplied = if (review.unapplied > 0) stringResource(R.string.dash_review_unapplied, review.unapplied) else null
    val drafts = if (review.drafts > 0) stringResource(R.string.dash_review_drafts, review.drafts, review.oldestDraftDays ?: 0) else null
    val announced = listOfNotNull(payments, assumed, repairs, unapplied, drafts).joinToString("، ")
    Card(Modifier.fillMaxWidth().testTag("dashboard_review").semantics { contentDescription = "$title: $announced" }) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.dash_review_title), style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
            if (review.reviewCount > 0) {
                Text(stringResource(R.string.dash_review_payments, review.reviewCount), modifier = Modifier.testTag("dashboard_review_payments"))
                review.reviewAmounts.forEach { Text(formatMoney(it), modifier = Modifier.testTag("dashboard_review_amount_${it.currency.code}")) }
            }
            if (review.assumedCount > 0) {
                TextButton(onReview, modifier = Modifier.testTag("dashboard_review_assumed")) { Text(stringResource(R.string.dash_review_assumed, review.assumedCount)) }
            }
            if (review.repairs > 0) {
                TextButton(onChecks, modifier = Modifier.testTag("dashboard_review_repairs")) { Text(stringResource(R.string.dash_review_repairs, review.repairs)) }
            }
            if (review.unapplied > 0) {
                TextButton(onReview, modifier = Modifier.testTag("dashboard_review_unapplied")) { Text(stringResource(R.string.dash_review_unapplied, review.unapplied)) }
            }
            if (review.drafts > 0) {
                TextButton(onChecks, modifier = Modifier.testTag("dashboard_review_drafts")) { Text(stringResource(R.string.dash_review_drafts, review.drafts, review.oldestDraftDays ?: 0)) }
            }
            if (issues > 0) {
                TextButton(onChecks, modifier = Modifier.testTag("open_checks")) { Text(stringResource(R.string.dash_review_incomplete, issues)) }
            }
            OutlinedButton(onReview, modifier = Modifier.fillMaxWidth().testTag("dashboard_open_review")) { Text(stringResource(R.string.dash_review_open)) }
        }
    }
}

/** FR-DASH-04/08: horizon chips, the horizon total and the nearest five dues of any kind. */
@Composable
private fun UpcomingCard(snapshot: DashboardSnapshot, currency: Currency, horizon: DashboardHorizon, vm: DashboardViewModel,
    onUpcoming: () -> Unit, onExpected: (ExpectedItem) -> Unit) {
    val metrics = snapshot.metrics
    Card(Modifier.fillMaxWidth().testTag("dashboard_upcoming_card")) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.dash_upcoming_title), style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                DashboardHorizon.entries.forEach { option ->
                    FilterChip(option == horizon, { vm.setHorizon(option) },
                        label = { Text(stringResource(horizonLabel(option))) },
                        modifier = Modifier.heightIn(min = 48.dp).testTag("dashboard_horizon_${option.name}"))
                }
            }
            Text(stringResource(R.string.dash_upcoming_total, formatMoney(metrics.upcomingFor(currency)?.total ?: Money.zero(currency))),
                style = MaterialTheme.typography.titleLarge, modifier = Modifier.testTag("dashboard_upcoming_total"))
            AmountRow(R.string.rpt_scheduled_income, metrics.projection(currency)?.scheduledIncome ?: Money.zero(currency), "dashboard_upcoming_income")
            Text(stringResource(R.string.dash_upcoming_note), style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("dashboard_upcoming_note"))
            Text(stringResource(R.string.dash_nearest_title), style = MaterialTheme.typography.titleSmall, modifier = Modifier.testTag("dashboard_nearest_title"))
            if (metrics.nearest.isEmpty()) Text(stringResource(R.string.rpt_empty), modifier = Modifier.testTag("dashboard_nearest_empty"))
            metrics.nearest.forEach { item ->
                TextButton({ onExpected(item) }, modifier = Modifier.testTag("dashboard_nearest_${item.kind.name}_${item.id}")) {
                    Text(stringResource(kindLabel(item.kind)))
                    Spacer(Modifier.width(4.dp))
                    Text(item.title.ifBlank { stringResource(R.string.scheduled_income_title) })
                    Spacer(Modifier.width(4.dp))
                    Text(formatMoney(item.amount))
                    Spacer(Modifier.width(4.dp))
                    Text(item.dueDate.toString())
                }
            }
            TextButton(onUpcoming, modifier = Modifier.testTag("dashboard_open_upcoming")) { Text(stringResource(R.string.dash_upcoming_open)) }
        }
    }
}

/** FR-DASH-06 / DR-23: the documented projected position, with the possible-overlap tag. */
@Composable
private fun ProjectedCard(projection: app.daftar.domain.metrics.ProjectedPosition?, onExpected: (ExpectedItem) -> Unit) {
    Card(Modifier.fillMaxWidth().testTag("dashboard_projected_card")) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.dash_projected_title), style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
            if (projection == null) {
                Text(stringResource(R.string.rpt_empty), modifier = Modifier.testTag("dashboard_projected_empty"))
            } else {
                Text(stringResource(R.string.dash_projected_amount, formatMoney(projection.projected)), style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.testTag("dashboard_projected"))
                Text(stringResource(R.string.dash_projected_formula), style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("dashboard_projected_formula"))
                AmountRow(R.string.rpt_scheduled_income, projection.scheduledIncome, "dashboard_projected_income")
                if (projection.possibleOverlap) {
                    Text(stringResource(R.string.dash_overlap_warning), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("dashboard_overlap_warning"))
                }
                Text(stringResource(R.string.dash_receivable, formatMoney(projection.expectedReceivable)), modifier = Modifier.testTag("dashboard_receivable"))
            }
        }
    }
}

/** FR-DASH-05: open receivables and payables of the selected currency; never a historical claim. */
@Composable
private fun DebtsCard(snapshot: DashboardSnapshot, currency: Currency, onDebts: () -> Unit) {
    val debts = snapshot.metrics.debtsFor(currency)
    Card(Modifier.fillMaxWidth().testTag("dashboard_debts_card")) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.dash_debts_title), style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
            AmountRow(R.string.dash_debts_receivable, debts?.receivable ?: Money.zero(currency), "dashboard_debts_receivable")
            AmountRow(R.string.dash_debts_payable, debts?.payable ?: Money.zero(currency), "dashboard_debts_payable")
            TextButton(onDebts, modifier = Modifier.testTag("dashboard_open_debts")) { Text(stringResource(R.string.dash_debts_open)) }
        }
    }
}

/** FR-DASH-07: the last five movements and a link to the full list. */
@Composable
private fun RecentCard(snapshot: DashboardSnapshot, onMovement: (String) -> Unit, onTransactions: () -> Unit) {
    Card(Modifier.fillMaxWidth().testTag("dashboard_recent_card")) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.dash_recent_title), style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
            if (snapshot.recent.isEmpty()) Text(stringResource(R.string.tx_empty), modifier = Modifier.testTag("dashboard_recent_empty"))
            snapshot.recent.forEach { movement ->
                TextButton({ onMovement(movement.id) }, modifier = Modifier.testTag("dashboard_recent_${movement.id}")) {
                    Text(movementTitle(movement, snapshot.categories))
                    Spacer(Modifier.width(8.dp))
                    Text(formatMoney(movement.amount))
                    Spacer(Modifier.width(8.dp))
                    Text(movement.effectiveDate.toString())
                }
            }
            TextButton(onTransactions, modifier = Modifier.testTag("dashboard_open_transactions")) { Text(stringResource(R.string.dash_recent_open)) }
        }
    }
}

@Composable
private fun EmptyCard(onNewExpense: () -> Unit, onNewCheck: () -> Unit, onNewBill: () -> Unit) {
    Card(Modifier.fillMaxWidth().testTag("dashboard_empty")) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.dash_empty), style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onNewExpense, modifier = Modifier.weight(1f).testTag("dashboard_new_expense")) { Text(stringResource(R.string.dash_empty_expense)) }
                OutlinedButton(onNewCheck, modifier = Modifier.weight(1f).testTag("dashboard_new_check")) { Text(stringResource(R.string.dash_empty_check)) }
            }
            OutlinedButton(onNewBill, modifier = Modifier.fillMaxWidth().testTag("dashboard_new_bill")) { Text(stringResource(R.string.dash_empty_bill)) }
        }
    }
}

@Composable
private fun ErrorCard(onRetry: () -> Unit) {
    Card(Modifier.fillMaxWidth().testTag("dashboard_error")) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.dash_error))
            OutlinedButton(onRetry, modifier = Modifier.testTag("dashboard_retry")) { Text(stringResource(R.string.dash_retry)) }
        }
    }
}

@Composable
internal fun AmountRow(label: Int, amount: Money, tag: String, large: Boolean = false) {
    val financial = app.daftar.designsystem.DaftarThemeTokens.financial
    val color = when (label) {
        R.string.rpt_net -> if (amount.minor >= 0) financial.moneyIn else financial.moneyOut
        R.string.dash_month_in, R.string.dash_month_income, R.string.rpt_scheduled_income, R.string.dash_debts_receivable -> financial.moneyIn
        R.string.dash_month_out, R.string.dash_month_expense, R.string.dash_month_principal, R.string.dash_debts_payable -> financial.moneyOut
        else -> MaterialTheme.colorScheme.onSurface
    }
    Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.testTag(tag), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(stringResource(label), modifier = Modifier.weight(1f))
        Text(if (label == R.string.rpt_net) app.daftar.ui.formatSignedMoney(amount) else formatMoney(amount), color = color, style = if (large) MaterialTheme.typography.titleLarge else MaterialTheme.typography.bodyLarge)
    }
}

private fun horizonLabel(horizon: DashboardHorizon): Int = when (horizon) {
    DashboardHorizon.MONTH_END -> R.string.dash_horizon_month
    DashboardHorizon.DAYS_30 -> R.string.dash_horizon_30
    DashboardHorizon.DAYS_90 -> R.string.dash_horizon_90
}

private fun kindLabel(kind: ExpectedKind): Int = when (kind) {
    ExpectedKind.BILL -> R.string.dash_kind_bill
    ExpectedKind.INSTALLMENT -> R.string.dash_kind_installment
    ExpectedKind.CHECK -> R.string.dash_kind_check
    ExpectedKind.DEBT -> R.string.dash_kind_debt
    ExpectedKind.INCOME -> R.string.rpt_scheduled_income
}

/** 05 §3: the category or note is the title; the classification label is the fallback. */
@Composable
private fun movementTitle(movement: Movement, categories: List<CategoryEntity>): String {
    val category = movement.category?.let { ref -> categories.find { it.id == ref.id } }
    return category?.let { categoryName(it) }
        ?: movement.note?.takeIf { it.isNotBlank() }
        ?: stringResource(classificationLabel(movement.classification))
}
