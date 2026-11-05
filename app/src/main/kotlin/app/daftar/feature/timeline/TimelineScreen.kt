package app.daftar.feature.timeline

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.daftar.R
import app.daftar.designsystem.EmptyState
import app.daftar.domain.metrics.ExpectedItem
import app.daftar.domain.metrics.ExpectedKind
import app.daftar.domain.metrics.SourceBadge
import app.daftar.domain.metrics.Timeline
import app.daftar.domain.metrics.TimelineEvent
import app.daftar.domain.movement.Direction
import app.daftar.root.LedgerGraph
import app.daftar.ui.categoryName
import app.daftar.ui.classificationLabel
import app.daftar.ui.formatMoney
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

/** SCR-10 filter chips; checks and debts become selectable in M04. */
enum class TimelineFilter(val enabled: Boolean) { ALL(true), ACTUAL(true), UPCOMING(true), CHECKS(true), DEBTS(true) }

data class TimelineState(
    val loading: Boolean = true,
    val filter: TimelineFilter = TimelineFilter.ALL,
    val timeline: Timeline = Timeline(emptyList(), 0),
    val categoryNames: Map<String, app.daftar.data.db.CategoryEntity> = emptyMap(),
)

@HiltViewModel
class TimelineViewModel @Inject constructor(graph: LedgerGraph) : ViewModel() {
    private val filter = MutableStateFlow(TimelineFilter.ALL)

    val state: StateFlow<TimelineState> = combine(
        graph.timeline.observeTimeline { graph.clock.today() },
        graph.db.categoryDao().observeAll(),
        filter,
    ) { tl, cats, f -> TimelineState(false, f, apply(tl, f), cats.associateBy { it.id }) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), TimelineState())

    fun setFilter(f: TimelineFilter) {
        if (f.enabled) filter.value = f
    }

    companion object {
        /** Filtering keeps the "today" divider in the right place. */
        fun apply(tl: Timeline, f: TimelineFilter): Timeline = when (f) {
            TimelineFilter.ALL -> tl
            TimelineFilter.ACTUAL -> Timeline(tl.events.drop(tl.todayIndex), 0)
            TimelineFilter.UPCOMING -> Timeline(tl.events.take(tl.todayIndex), tl.todayIndex, tl.issues)
            TimelineFilter.CHECKS, TimelineFilter.DEBTS -> {
                val kind = if (f == TimelineFilter.CHECKS) ExpectedKind.CHECK else ExpectedKind.DEBT
                val badge = if (f == TimelineFilter.CHECKS) SourceBadge.CHECK else SourceBadge.DEBT
                val selected = tl.events.filter { when (it) {
                    is TimelineEvent.Actual -> badge in it.badges
                    is TimelineEvent.Expected -> it.item.kind == kind
                } }
                Timeline(selected, selected.count { it is TimelineEvent.Expected }, if (f == TimelineFilter.CHECKS) tl.issues else emptyList())
            }
        }
    }
}

private val monthFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.forLanguageTag("ar"))

/** SCR-10: expected items (dashed, grey) above the "today" divider, actual events (solid) below, grouped by month. */
@Composable
fun TimelineContent(viewModel: TimelineViewModel, onOpenMovement: (String) -> Unit, onOpenObligation: (String) -> Unit, onOpenCheck: (String) -> Unit = {}, onOpenDebt: (String) -> Unit = {}, onIncome: (String) -> Unit = {}) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize().testTag("screen_timeline")) {
        FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            TimelineFilter.entries.forEach { f ->
                FilterChip(selected = state.filter == f, enabled = f.enabled, onClick = { viewModel.setFilter(f) },
                    label = { Text(stringResource(f.label())) }, modifier = Modifier.heightIn(min = 48.dp).testTag("timeline_filter_${f.name}"))
            }
        }
        app.daftar.feature.upcoming.ScheduleIssues(state.timeline.issues, onOpenCheck)
        val events = state.timeline.events
        when {
            state.loading -> Unit
            events.isEmpty() && state.timeline.issues.isEmpty() -> EmptyState(stringResource(R.string.timeline_empty), null, null)
            else -> LazyColumn(Modifier.fillMaxSize().testTag("timeline_list")) {
                var month: YearMonth? = null
                events.forEachIndexed { i, e ->
                    if (i == state.timeline.todayIndex) item(key = "today") { TodayDivider() }
                    val m = YearMonth.from(e.date)
                    if (m != month) {
                        month = m
                        item(key = "month_${m}_$i") {
                            Text(m.format(monthFormat), style = MaterialTheme.typography.labelLarge,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp).semantics { heading() })
                        }
                    }
                    item(key = e.key()) {
                        when (e) {
                            is TimelineEvent.Actual -> ActualRow(e, state, onOpenMovement)
                            is TimelineEvent.Expected -> ExpectedRow(e) { app.daftar.feature.upcoming.openExpected(it, onOpenObligation, onOpenCheck, onOpenDebt, onIncome) }
                        }
                    }
                }
                if (state.timeline.todayIndex == events.size) item(key = "today") { TodayDivider() }
            }
        }
    }
}

private fun TimelineEvent.key(): String = when (this) {
    is TimelineEvent.Actual -> "a_${movement.id}"
    is TimelineEvent.Expected -> "e_${item.kind}_${item.id}"
}

@Composable
private fun TodayDivider() {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).testTag("timeline_today"), verticalAlignment = Alignment.CenterVertically) {
        HorizontalDivider(Modifier.weight(1f), color = MaterialTheme.colorScheme.primary)
        Text(stringResource(R.string.timeline_today), color = MaterialTheme.colorScheme.primary,
            style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(horizontal = 8.dp).semantics { heading() })
        HorizontalDivider(Modifier.weight(1f), color = MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun ActualRow(e: TimelineEvent.Actual, state: TimelineState, onOpen: (String) -> Unit) {
    val m = e.movement
    val amount = formatMoney(m.amount)
    val title = m.category?.let { state.categoryNames[it.id] }?.let { categoryName(it) } ?: stringResource(classificationLabel(m.classification))
    val badges = e.badges.sorted().map { stringResource(it.label()) } + if (e.assumed) listOf(stringResource(R.string.badge_assumed)) else emptyList()
    val dir = stringResource(if (m.direction == Direction.IN) R.string.dir_in else R.string.dir_out)
    val description = (listOf(stringResource(R.string.timeline_done), title, "$dir $amount", m.effectiveDate.toString()) + badges).joinToString("، ")
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(8.dp))
            .clickable { onOpen(m.id) }.padding(12.dp)
            .clearAndSetSemantics {
                contentDescription = description; testTag = "timeline_actual_${m.id}"; onClick { onOpen(m.id); true }
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text((listOf(m.effectiveDate.toString()) + badges).joinToString(" · "), style = MaterialTheme.typography.labelMedium)
        }
        Text("$dir $amount", style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
private fun ExpectedRow(e: TimelineEvent.Expected, onOpen: (ExpectedItem) -> Unit) {
    val item = e.item
    val status = stringResource(when {
        item.processingState != "NONE" -> R.string.review_repairs
        e.overdue -> R.string.timeline_overdue
        e.dueToday -> R.string.timeline_due_today
        else -> R.string.timeline_upcoming
    })
    val kind = stringResource(item.kind.label())
    val amount = formatMoney(item.amount)
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val dashColor = MaterialTheme.colorScheme.outline
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
            .drawBehind {
                drawRoundRect(dashColor, cornerRadius = CornerRadius(8.dp.toPx()),
                    style = Stroke(width = 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f))))
            }
            .clickable { onOpen(item) }.padding(12.dp)
            .clearAndSetSemantics {
                // Announced "upcoming" (or due today / overdue) before anything else (SCR-10).
                contentDescription = listOf(status, kind, item.title, amount, item.dueDate.toString()).joinToString("، ")
                testTag = "timeline_expected_${item.id}"; onClick { onOpen(item); true }
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(item.title, style = MaterialTheme.typography.bodyLarge, color = muted)
            Text("$status · $kind · ${item.dueDate}", style = MaterialTheme.typography.labelMedium,
                color = if (e.overdue) MaterialTheme.colorScheme.error else muted)
        }
        Text(amount, style = MaterialTheme.typography.titleMedium, color = muted)
    }
}

fun SourceBadge.label(): Int = when (this) {
    SourceBadge.OBLIGATION -> R.string.badge_source_obligation
    SourceBadge.CHECK -> R.string.badge_source_check
    SourceBadge.DEBT -> R.string.badge_source_debt
}

fun ExpectedKind.label(): Int = when (this) {
    ExpectedKind.BILL -> R.string.obligation_type_bill
    ExpectedKind.INSTALLMENT -> R.string.obligation_type_installment
    ExpectedKind.CHECK -> R.string.badge_source_check
    ExpectedKind.DEBT -> R.string.badge_source_debt
    ExpectedKind.INCOME -> R.string.rpt_scheduled_income
}

private fun TimelineFilter.label(): Int = when (this) {
    TimelineFilter.ALL -> R.string.filter_all
    TimelineFilter.ACTUAL -> R.string.timeline_filter_actual
    TimelineFilter.UPCOMING -> R.string.timeline_filter_upcoming
    TimelineFilter.CHECKS -> R.string.upcoming_filter_checks
    TimelineFilter.DEBTS -> R.string.upcoming_filter_debts
}
