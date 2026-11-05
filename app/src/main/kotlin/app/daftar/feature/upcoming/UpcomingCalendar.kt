package app.daftar.feature.upcoming

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.daftar.R
import app.daftar.designsystem.DaftarThemeTokens
import app.daftar.domain.metrics.ExpectedCoverage
import app.daftar.domain.metrics.ExpectedIssue
import app.daftar.domain.metrics.ExpectedTotals
import app.daftar.domain.metrics.ExpectedItem
import app.daftar.domain.metrics.ExpectedKind
import app.daftar.domain.metrics.TimelineBuilder
import app.daftar.domain.money.Money
import app.daftar.feature.timeline.label
import app.daftar.root.LedgerGraph
import app.daftar.ui.formatMoney
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

data class CalendarState(val today: LocalDate = LocalDate.now(), val byDay: Map<LocalDate, List<ExpectedItem>> = emptyMap(), val coverage: List<ExpectedCoverage> = emptyList(), val issues: List<ExpectedIssue> = emptyList())

/** SCR-12: calendar and agenda share the timeline's expected-item source (07 §6). */
@HiltViewModel
class UpcomingCalendarViewModel @Inject constructor(graph: LedgerGraph) : ViewModel() {
    val state: StateFlow<CalendarState> = graph.timeline.observeSchedule()
        .map { CalendarState(graph.clock.today(), TimelineBuilder.byDay(it.expected), it.coverage, it.issues) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CalendarState())

    companion object {
        /** Weeks start on Saturday (05 SCR-12); leading days of the previous month are blank (null). */
        fun monthCells(month: YearMonth, firstDay: DayOfWeek = DayOfWeek.SATURDAY): List<LocalDate?> {
            val first = month.atDay(1)
            val lead = (first.dayOfWeek.value - firstDay.value + 7) % 7
            val cells = List<LocalDate?>(lead) { null } + (1..month.lengthOfMonth()).map { month.atDay(it) }
            return cells + List((7 - cells.size % 7) % 7) { null }
        }

        /** Per-currency totals of a day's items, never mixed (DR-11). */
        fun totals(items: List<ExpectedItem>): List<Money> = items.filter { it.kind != ExpectedKind.INCOME }.groupBy { it.amount.currency }
            .map { (c, list) -> Money(list.fold(0L) { acc, i -> Math.addExact(acc, i.amount.minor) }, c) }
    }
}

private val dayFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMMM", Locale.forLanguageTag("ar"))
private val shortDayFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("d/M", Locale.forLanguageTag("ar"))
private val monthFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.forLanguageTag("ar"))

/** "14 أكتوبر، فاتورتان وقسط" — what TalkBack reads for a day (SCR-12). */
@Composable
private fun dayAnnouncement(date: LocalDate, items: List<ExpectedItem>): String {
    val res = LocalContext.current.resources
    val parts = items.groupBy { it.kind }.toSortedMap().map { (kind, list) ->
        val plural = when (kind) {
            ExpectedKind.BILL -> R.plurals.count_bills
            ExpectedKind.INSTALLMENT -> R.plurals.count_installments
            ExpectedKind.CHECK -> R.plurals.count_checks
            ExpectedKind.DEBT -> R.plurals.count_debts
            ExpectedKind.INCOME -> R.plurals.count_scheduled_income
        }
        res.getQuantityString(plural, list.size, list.size)
    }
    val joiner = " ${stringResource(R.string.and_join)}"
    return listOf(date.format(dayFormat), parts.joinToString(joiner)).filter { it.isNotEmpty() }.joinToString("، ")
}

@Composable
private fun kindColor(kind: ExpectedKind): Color = when (kind) {
    ExpectedKind.BILL -> MaterialTheme.colorScheme.primary
    ExpectedKind.INSTALLMENT -> MaterialTheme.colorScheme.tertiary
    ExpectedKind.CHECK -> DaftarThemeTokens.financial.review
    ExpectedKind.DEBT -> MaterialTheme.colorScheme.error
    ExpectedKind.INCOME -> DaftarThemeTokens.financial.moneyIn
}

@Composable
fun UpcomingCalendar(viewModel: UpcomingCalendarViewModel, onOpen: (String) -> Unit, onCheck: (String) -> Unit = {}, onDebt: (String) -> Unit = {}, filter: UpcomingFilter = UpcomingFilter.ALL, onIncome: (String) -> Unit = {}) {
    val rawState by viewModel.state.collectAsStateWithLifecycle()
    val state = rawState.copy(byDay = rawState.byDay.mapValues { (_, items) -> items.filter { UpcomingViewModel.matches(it, filter) } }.filterValues { it.isNotEmpty() })
    var monthText by rememberSaveable { mutableStateOf(YearMonth.from(state.today).toString()) }
    var selectedText by rememberSaveable { mutableStateOf<String?>(null) }
    val month = YearMonth.parse(monthText)
    val selected = selectedText?.let(LocalDate::parse)?.takeIf { YearMonth.from(it) == month }
    val monthItems = state.byDay.filterKeys { YearMonth.from(it) == month }.values.flatten()
    val weekdays = stringArrayResource(R.array.weekday_short_from_saturday)
    // Month header and weekday row stay pinned: scrolled-away header buttons would still report bounds over the filter chips above.
    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp).testTag("upcoming_calendar")) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { monthText = month.minusMonths(1).toString(); selectedText = null }, modifier = Modifier.testTag("calendar_prev")) {
                Text(stringResource(R.string.calendar_prev))
            }
            Text(month.format(monthFormat), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f)
                .semantics { heading() }.testTag("calendar_month"), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            TextButton(onClick = { monthText = month.plusMonths(1).toString(); selectedText = null }, modifier = Modifier.testTag("calendar_next")) {
                Text(stringResource(R.string.calendar_next))
            }
        }
        Row(Modifier.fillMaxWidth()) {
            weekdays.forEach { Text(it, style = MaterialTheme.typography.labelSmall, modifier = Modifier.weight(1f),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center) }
        }
        // Keep scroll targets above the scaffold's quick-add FAB, including the leftmost day in RTL.
        Column(Modifier.weight(1f).padding(bottom = 80.dp).verticalScroll(rememberScrollState())) {
        MonthCheckSummary(monthItems, "calendar_month_checks_$month")
        UpcomingCalendarViewModel.monthCells(month).chunked(7).forEach { week ->
            Row(Modifier.fillMaxWidth()) {
                week.forEach { date ->
                    Box(Modifier.weight(1f).aspectRatio(1f).padding(2.dp)) {
                        if (date != null) DayCell(date, state.byDay[date].orEmpty(), date == state.today, date == selected) {
                            selectedText = date.toString()
                        }
                    }
                }
            }
        }
        selected?.let { day ->
            Text(day.format(dayFormat), style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 12.dp).semantics { heading() })
            val items = state.byDay[day].orEmpty()
            if (items.isEmpty()) Text(stringResource(R.string.calendar_day_empty), modifier = Modifier.padding(vertical = 8.dp))
            ScheduledIncomeSummary(items, "calendar_income_$day")
            items.forEach { ExpectedLine(it) { row -> openExpected(row, onOpen, onCheck, onDebt, onIncome) } }
        }
        }
    }
}

@Composable
private fun MonthCheckSummary(items: List<ExpectedItem>, tag: String) {
    val checks = items.filter { it.kind == ExpectedKind.CHECK }.sortedWith(compareBy({ it.dueDate }, { it.title }))
    if (checks.isEmpty()) return
    val totals = checks.groupBy { it.amount.currency }.map { (currency, rows) ->
        Money(rows.fold(0L) { total, row -> Math.addExact(total, row.amount.minor) }, currency)
    }
    Column(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 6.dp).testTag(tag)) {
        Text(stringResource(R.string.month_checks_total, totals.joinToString(" · ") { formatMoney(it) }), style = MaterialTheme.typography.titleSmall)
        checks.forEach { check ->
            Text(stringResource(R.string.month_check_row, formatMoney(check.amount), check.dueDate.format(shortDayFormat), if (check.title.isBlank()) "" else " · ${check.title}"),
                style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(start = 8.dp, top = 3.dp))
        }
    }
}

@Composable
private fun DayCell(date: LocalDate, items: List<ExpectedItem>, isToday: Boolean, isSelected: Boolean, onSelect: () -> Unit) {
    val announcement = dayAnnouncement(date, items)
    val outline = if (isToday) MaterialTheme.colorScheme.primary else Color.Transparent
    val bg = if (isSelected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent
    Column(
        Modifier.fillMaxSize().background(bg, RoundedCornerShape(8.dp)).border(1.dp, outline, RoundedCornerShape(8.dp))
            .clickable(onClick = onSelect)
            .clearAndSetSemantics {
                contentDescription = announcement; testTag = "calendar_day_$date"; selected = isSelected
                onClick { onSelect(); true }
            },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(date.dayOfMonth.toString(), style = MaterialTheme.typography.bodyMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            items.map { it.kind }.distinct().sorted().forEach { kind ->
                Box(Modifier.size(6.dp).background(kindColor(kind), CircleShape))
            }
        }
    }
}

@Composable
private fun ExpectedLine(item: ExpectedItem, onOpen: (ExpectedItem) -> Unit) {
    val kind = stringResource(item.kind.label()) + if (item.processingState != "NONE") " · " + stringResource(R.string.review_repairs) else ""
    val amount = formatMoney(item.amount)
    Row(
        Modifier.fillMaxWidth().clickable { onOpen(item) }.padding(vertical = 10.dp)
            .clearAndSetSemantics {
                contentDescription = listOf(kind, item.title, amount, item.dueDate.toString()).joinToString("، ")
                testTag = "calendar_item_${item.id}"; onClick { onOpen(item); true }
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(8.dp).background(kindColor(item.kind), CircleShape))
        Spacer(Modifier.size(8.dp))
        Column(Modifier.weight(1f)) {
            Text(item.title.ifBlank { stringResource(R.string.scheduled_income_title) })
            Text(kind, style = MaterialTheme.typography.labelMedium)
        }
        Text(amount)
    }
}

/** Agenda: only the days that have dues, with their totals per currency (SCR-12). */
@Composable
fun UpcomingAgenda(viewModel: UpcomingCalendarViewModel, onOpen: (String) -> Unit, onCheck: (String) -> Unit = {}, onDebt: (String) -> Unit = {}, filter: UpcomingFilter = UpcomingFilter.ALL, onIncome: (String) -> Unit = {}) {
    val rawState by viewModel.state.collectAsStateWithLifecycle()
    val state = rawState.copy(byDay = rawState.byDay.mapValues { (_, items) -> items.filter { UpcomingViewModel.matches(it, filter) } }.filterValues { it.isNotEmpty() })
    if (state.byDay.isEmpty()) {
        Text(stringResource(R.string.agenda_empty), modifier = Modifier.padding(16.dp).testTag("agenda_empty"))
        return
    }
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp).testTag("upcoming_agenda")) {
        var previousMonth: YearMonth? = null
        state.byDay.forEach { (day, items) ->
            val month = YearMonth.from(day)
            if (month != previousMonth) {
                previousMonth = month
                val monthItems = state.byDay.filterKeys { YearMonth.from(it) == month }.values.flatten()
                item(key = "month_$month") {
                    Column(Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 4.dp).semantics { heading() }.testTag("agenda_month_$month")) {
                        Text(month.format(monthFormat), style = MaterialTheme.typography.titleMedium)
                        MonthCheckSummary(monthItems, "agenda_month_checks_$month")
                    }
                }
            }
            item(key = "day_$day") {
                val announcement = dayAnnouncement(day, items)
                Column(Modifier.padding(top = 12.dp).semantics { heading(); contentDescription = announcement }.testTag("agenda_day_$day")) {
                    Text(day.format(dayFormat), style = MaterialTheme.typography.titleSmall)
                    Text(stringResource(R.string.schedule_combined, ExpectedTotals.sum(items, state.coverage).joinToString(" · ") { formatMoney(it) }), style = MaterialTheme.typography.labelMedium)
                    ScheduledIncomeSummary(items, "agenda_income_$day")
                }
            }
            items(items, key = { "${day}_${it.id}" }) { ExpectedLine(it) { row -> openExpected(row, onOpen, onCheck, onDebt, onIncome) } }
        }
    }
}
