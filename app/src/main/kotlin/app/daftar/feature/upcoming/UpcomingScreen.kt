package app.daftar.feature.upcoming

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import app.daftar.ui.ViewSwitch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.daftar.R
import app.daftar.data.db.ObligationEntity
import app.daftar.designsystem.DaftarThemeTokens
import app.daftar.designsystem.EmptyState
import app.daftar.domain.metrics.*
import app.daftar.domain.money.Currency
import app.daftar.feature.timeline.label
import app.daftar.domain.money.Money
import app.daftar.domain.obligation.ObligationStatus
import app.daftar.feature.settings.NotificationPermissionViewModel
import app.daftar.feature.settings.RemindersOffCard
import app.daftar.root.LedgerGraph
import app.daftar.ui.formatMoney
import app.daftar.ui.obligationStatusLabel
import app.daftar.ui.obligationTypeLabel
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.LocalDate
import javax.inject.Inject
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/** SCR-11 "List | Calendar | Agenda" switch (SCR-12). */
enum class UpcomingView { LIST, CALENDAR, AGENDA }

private fun UpcomingView.label(): Int = when (this) {
    UpcomingView.LIST -> R.string.view_list
    UpcomingView.CALENDAR -> R.string.view_calendar
    UpcomingView.AGENDA -> R.string.view_agenda
}

/** SCR-11 time sections, in display order. */
enum class UpcomingSection { DUE, THIS_WEEK, THIS_MONTH, LATER }

/** SCR-11 type chips. Checks and debts-I-owe join the list in M04; their chips are shown disabled until then. */
enum class UpcomingFilter(val enabled: Boolean) { ALL(true), BILL(true), INSTALLMENT(true), CHECK(true), DEBT(true), INCOME(true) }

data class UpcomingGroup(val section: UpcomingSection, val items: List<ExpectedItem>, val totals: List<Money>)

data class UpcomingState(
    val loading: Boolean = true,
    val filter: UpcomingFilter = UpcomingFilter.ALL,
    val today: LocalDate = LocalDate.now(),
    val groups: List<UpcomingGroup> = emptyList(),
    val archivedCount: Int = 0,
    val draftCount: Int = 0, val issues: List<ExpectedIssue> = emptyList(), val combined: List<Money> = emptyList(),
)

/** SCR-11 (M03-P02-T01): open obligations by time section, with totals per section per currency. */
@HiltViewModel
class UpcomingViewModel @Inject constructor(private val graph: LedgerGraph) : ViewModel() {

    private val filter = MutableStateFlow(UpcomingFilter.ALL)

    val state: StateFlow<UpcomingState> = combine(graph.timeline.observeSchedule(), filter) { snapshot, f ->
        val today = graph.clock.today()
        val rows = snapshot.expected.filter { matches(it, f) }
        UpcomingState(false, f, today, groupExpected(rows, today, snapshot.coverage), snapshot.archivedObligations,
            snapshot.drafts, if (f in setOf(UpcomingFilter.ALL, UpcomingFilter.CHECK)) snapshot.issues else emptyList(), ExpectedTotals.sum(rows, snapshot.coverage))
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), UpcomingState())

    fun setFilter(f: UpcomingFilter) {
        if (f.enabled) filter.value = f
    }

    companion object {
        fun isOpen(o: ObligationEntity) = o.status == ObligationStatus.PENDING.name || o.status == ObligationStatus.POSTPONED.name

        fun matches(o: ObligationEntity, f: UpcomingFilter) = when (f) {
            UpcomingFilter.ALL -> true
            UpcomingFilter.BILL, UpcomingFilter.INSTALLMENT -> o.type == f.name
            UpcomingFilter.CHECK, UpcomingFilter.DEBT, UpcomingFilter.INCOME -> false
        }

        /** Overdue and today first; then the next 7 days; then the rest of this month; then later. */
        fun sectionOf(due: LocalDate, today: LocalDate): UpcomingSection = when {
            !due.isAfter(today) -> UpcomingSection.DUE
            !due.isAfter(today.plusDays(7)) -> UpcomingSection.THIS_WEEK
            due.year == today.year && due.month == today.month -> UpcomingSection.THIS_MONTH
            else -> UpcomingSection.LATER
        }

        fun matches(item: ExpectedItem, filter: UpcomingFilter) = filter == UpcomingFilter.ALL || item.kind.name == filter.name
        fun groupExpected(open: List<ExpectedItem>, today: LocalDate, coverage: List<ExpectedCoverage> = emptyList()): List<UpcomingGroup> =
            open.filterNot { it.settled }.distinctBy { it.kind to it.id }.sortedWith(compareBy({ it.dueDate }, { it.id }))
                .groupBy { sectionOf(it.dueDate, today) }.toSortedMap()
                .map { (section, items) -> UpcomingGroup(section, items, ExpectedTotals.sum(items, coverage)) }
        fun group(open: List<ObligationEntity>, today: LocalDate): List<UpcomingGroup> = groupExpected(
            app.daftar.data.repository.TimelineRepository.expectedItems(open, emptyList()), today)

        /** Expected amounts per currency, never mixed (DR-11). */
        fun totals(items: List<ObligationEntity>): List<Money> = items.groupBy { it.currency }.mapNotNull { (code, list) ->
            val c = Currency.fromCode(code) ?: return@mapNotNull null
            Money(list.fold(0L) { acc, o -> Math.addExact(acc, o.expectedAmountMinor) }, c)
        }
    }
}

@Composable
fun UpcomingScreen(
    viewModel: UpcomingViewModel,
    permission: NotificationPermissionViewModel,
    onOpen: (String) -> Unit,
    onPay: (String) -> Unit,
    onArchive: () -> Unit,
    onCheck: (String) -> Unit = {}, onDebt: (String) -> Unit = {}, onDrafts: () -> Unit = {},
    onIncome: (String) -> Unit = {},
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var view by rememberSaveable { mutableStateOf(UpcomingView.LIST) }
    Column(Modifier.fillMaxSize().testTag("screen_UPCOMING")) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.tab_upcoming), style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.weight(1f).semantics { heading() })
            TextButton(onClick = onArchive, modifier = Modifier.testTag("open_archive")) {
                Text(stringResource(R.string.upcoming_archive, state.archivedCount))
            }
        }
        if (state.draftCount > 0) TextButton(onClick = onDrafts, modifier = Modifier.testTag("upcoming_drafts")) { Text(stringResource(R.string.upcoming_drafts, state.draftCount)) }
        ScheduleIssues(state.issues, onCheck)
        if (state.combined.isNotEmpty()) Text(stringResource(R.string.schedule_combined, state.combined.joinToString(" · ") { formatMoney(it) }), modifier = Modifier.padding(horizontal = 16.dp).testTag("upcoming_combined"))
        ScheduledIncomeSummary(state.groups.flatMap { it.items }, "upcoming_income")
        ViewSwitch(UpcomingView.entries, view, { it.label() }) { view = it }
        FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            UpcomingFilter.entries.forEach { f ->
                FilterChip(selected = state.filter == f, enabled = f.enabled, onClick = { viewModel.setFilter(f) },
                    label = { Text(stringResource(f.label())) }, modifier = Modifier.heightIn(min = 48.dp).testTag("upcoming_filter_${f.name}"))
            }
        }
        when (view) {
            UpcomingView.CALENDAR -> { UpcomingCalendar(hiltViewModel(), onOpen, onCheck, onDebt, state.filter, onIncome); return@Column }
            UpcomingView.AGENDA -> { UpcomingAgenda(hiltViewModel(), onOpen, onCheck, onDebt, state.filter, onIncome); return@Column }
            UpcomingView.LIST -> Unit
        }
        // TC-NTF-06: reminders are still computed, but say clearly that none will be delivered.
        if (state.groups.isNotEmpty()) RemindersOffCard(permission, Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
        when {
            state.loading -> Unit
            state.groups.isEmpty() -> EmptyState(stringResource(R.string.upcoming_empty), null, null)
            else -> LazyColumn(Modifier.fillMaxSize().testTag("upcoming_list")) {
                state.groups.forEach { g ->
                    item(key = "section_${g.section}") { SectionHeader(g) }
                    items(g.items, key = { it.id }) { o -> UpcomingRow(o, state.today, { openExpected(it, onOpen, onCheck, onDebt, onIncome) }, { if (it.kind == ExpectedKind.INCOME) onIncome(it.id) else if (it.kind == ExpectedKind.CHECK) onCheck(it.id) else if (it.kind == ExpectedKind.DEBT) onDebt(it.id) else onPay(it.id) }) }
                }
            }
        }
    }
}

@Composable
private fun SectionHeader(g: UpcomingGroup) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        HorizontalDivider()
        Text(stringResource(g.section.label()), style = MaterialTheme.typography.labelLarge, modifier = Modifier.semantics { heading() })
        Text(stringResource(R.string.schedule_combined, g.totals.joinToString(" · ") { formatMoney(it) }), style = MaterialTheme.typography.labelMedium)
        ScheduledIncomeSummary(g.items, "upcoming_income_${g.section}")
    }
}

/**
 * One open obligation. A horizontal swipe past the threshold opens "record payment" (SCR-11 quick
 * action); the same action is offered to accessibility services, and a tap opens the details.
 */
@Composable
private fun UpcomingRow(item: ExpectedItem, today: LocalDate, onOpen: (ExpectedItem) -> Unit, onPay: (ExpectedItem) -> Unit) {
    val amount = formatMoney(item.amount)
    val type = stringResource(item.kind.label())
    val dueText = when { item.dueDate.isBefore(today) -> stringResource(R.string.upcoming_overdue, item.dueDate.toString())
        item.dueDate == today -> stringResource(R.string.upcoming_due_today); else -> item.dueDate.toString() }
    val state = if (item.processingState != "NONE") stringResource(R.string.review_repairs) else if (item.postponed) stringResource(R.string.check_status_postponed) else ""
    val description = listOf(type, item.title, amount, dueText, state).joinToString("، ")
    val action = stringResource(if (item.kind == ExpectedKind.INCOME) R.string.schedule_income_action else if (item.kind == ExpectedKind.CHECK) R.string.check_postpone else R.string.obligation_pay)
    val threshold = with(LocalDensity.current) { 96.dp.toPx() }
    var offset by remember { mutableFloatStateOf(0f) }
    Row(Modifier.fillMaxWidth().offset { IntOffset(offset.roundToInt(), 0) }
        .draggable(orientation = Orientation.Horizontal, state = rememberDraggableState { offset += it }, onDragStopped = { if (abs(offset) > threshold) onPay(item); offset = 0f })
        .clickable { onOpen(item) }.padding(horizontal = 16.dp, vertical = 12.dp).clearAndSetSemantics {
            contentDescription = description; testTag = "upcoming_row_${item.id}"; onClick { onOpen(item); true }
            customActions = listOf(CustomAccessibilityAction(action) { onPay(item); true })
        }, verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) { Text(item.title.ifBlank { stringResource(R.string.scheduled_income_title) }); Text("$type · $dueText"); if (state.isNotEmpty()) Text(state) }
        Text(amount, style = MaterialTheme.typography.titleMedium)
    }
}

fun openExpected(item: ExpectedItem, obligation: (String) -> Unit, check: (String) -> Unit, debt: (String) -> Unit, income: (String) -> Unit = {}) {
    when (item.kind) { ExpectedKind.INCOME -> income(item.id); ExpectedKind.CHECK -> check(item.id); ExpectedKind.DEBT -> debt(item.id); else -> obligation(item.id) }
}

@Composable
internal fun ScheduledIncomeSummary(items: List<ExpectedItem>, tag: String) {
    items.filter { it.kind == ExpectedKind.INCOME && !it.settled }.distinctBy { it.id }.groupBy { it.amount.currency }.forEach { (currency, rows) ->
        val amount = Money(rows.fold(0L) { sum, item -> Math.addExact(sum, item.amount.minor) }, currency)
        Text(stringResource(R.string.scheduled_income_total, formatMoney(amount)), modifier = Modifier.testTag("${tag}_${currency.code}"))
    }
}

@Composable
fun ScheduleIssues(issues: List<ExpectedIssue>, onCheck: (String) -> Unit) {
    issues.forEach { issue -> TextButton(onClick = { onCheck(issue.id) }, modifier = Modifier.testTag("schedule_issue_${issue.id}")) {
        Text(listOf(stringResource(R.string.review_repairs), issue.title, issue.dueDate?.toString().orEmpty(), issue.amount?.let { formatMoney(it) }.orEmpty()).filter { it.isNotEmpty() }.joinToString(" · "))
    } }
}

/** Archive: paid and cancelled obligations, newest first (SCR-11 link, T01 acceptance). */
@HiltViewModel
class ObligationArchiveViewModel @Inject constructor(graph: LedgerGraph) : ViewModel() {
    val items: StateFlow<List<ObligationEntity>> = graph.db.obligationDao().observeAll()
        .map { all -> all.filterNot(UpcomingViewModel::isOpen).sortedByDescending { it.dueDate } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
}

@Composable
fun ObligationArchiveScreen(viewModel: ObligationArchiveViewModel, onOpen: (String) -> Unit, onBack: () -> Unit) {
    val items by viewModel.items.collectAsStateWithLifecycle()
    Surface(Modifier.fillMaxSize().testTag("screen_obligation_archive")) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = onBack) { Text(stringResource(R.string.action_back)) }
            Text(stringResource(R.string.archive_title), style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
            if (items.isEmpty()) Text(stringResource(R.string.archive_empty))
            LazyColumn {
                items(items, key = { it.id }) { o ->
                    val amount = formatMoney(Money(o.expectedAmountMinor, Currency.fromCode(o.currency) ?: Currency.USD))
                    val status = stringResource(obligationStatusLabel(o.status))
                    Row(
                        Modifier.fillMaxWidth().clickable { onOpen(o.id) }.padding(vertical = 10.dp)
                            .clearAndSetSemantics {
                                contentDescription = listOf(o.title, status, amount, o.dueDate).joinToString("، ")
                                testTag = "archive_row_${o.id}"
                                onClick { onOpen(o.id); true }
                            },
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(o.title)
                            Text("$status · ${o.dueDate}", style = MaterialTheme.typography.labelMedium)
                        }
                        Text(amount)
                    }
                }
            }
        }
    }
}

private fun UpcomingSection.label(): Int = when (this) {
    UpcomingSection.DUE -> R.string.upcoming_section_due
    UpcomingSection.THIS_WEEK -> R.string.upcoming_section_week
    UpcomingSection.THIS_MONTH -> R.string.upcoming_section_month
    UpcomingSection.LATER -> R.string.upcoming_section_later
}

private fun UpcomingFilter.label(): Int = when (this) {
    UpcomingFilter.ALL -> R.string.filter_all
    UpcomingFilter.BILL -> R.string.obligation_type_bill_plural
    UpcomingFilter.INSTALLMENT -> R.string.obligation_type_installment_plural
    UpcomingFilter.CHECK -> R.string.upcoming_filter_checks
    UpcomingFilter.DEBT -> R.string.upcoming_filter_debts
    UpcomingFilter.INCOME -> R.string.scheduled_income_title
}
