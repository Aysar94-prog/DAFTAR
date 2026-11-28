package app.daftar.feature.checks

import androidx.lifecycle.*
import app.daftar.data.db.*
import app.daftar.domain.Outcome
import app.daftar.domain.money.*
import app.daftar.domain.movement.Classification
import app.daftar.root.LedgerGraph
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.util.UUID
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.daftar.R
import app.daftar.ui.categoryName
import app.daftar.ui.formatMoney

data class ReviewPayment(val check: CheckEntity, val movement: MovementWithState, val unappliedDebtIds: List<String>)
data class CheckReviewState(val payments: List<ReviewPayment> = emptyList(), val repairs: List<CheckEntity> = emptyList(),
    val categories: List<CategoryEntity> = emptyList(), val busy: Boolean = false, val changed: Boolean = false, val message: CheckMessage? = null, val otherTypes:List<MovementWithState> = emptyList(),
    val drafts: List<CheckEntity> = emptyList(), val loaded: Boolean = false) {
    val types get() = payments.filter { it.movement.classification == "OTHER_OUTFLOW" }
    val unapplied get() = payments.filter { it.unappliedDebtIds.isNotEmpty() }
    val assumed get() = payments.filter { it.movement.provenance == "AUTO_ASSUMED" }
    val unappliedLinkCount get() = unapplied.sumOf { it.unappliedDebtIds.size }
    val isEmpty get() = types.isEmpty() && otherTypes.isEmpty() && repairs.isEmpty() &&
        unapplied.isEmpty() && assumed.isEmpty() && drafts.isEmpty()
    fun amounts(rows:List<ReviewPayment>,extra:List<MovementWithState> = emptyList()):List<Money> =
        (rows.map {it.movement}+extra).distinctBy {it.id}.groupBy {it.currency}.mapNotNull {(code,ms)->
            Currency.fromCode(code)?.let {Money(ms.fold(0L){sum,m->Math.addExact(sum,m.amountMinor)},it)}
        }

}

@HiltViewModel
class CheckReviewViewModel @Inject constructor(private val graph: LedgerGraph, private val saved: SavedStateHandle) : ViewModel() {
    private val reportFilter=MutableStateFlow<Pair<app.daftar.domain.metrics.Period?,Currency?>>(null to null)
    fun filter(period:app.daftar.domain.metrics.Period?,currency:Currency?){reportFilter.value=period to currency}
    private val feedback = MutableStateFlow(Triple(false, false, null as CheckMessage?))
    private val content = combine(graph.db.checkDao().observeAll(), graph.db.movementDao().observeAll(),
        graph.db.checkDao().observeLinks(), graph.db.debtDao().observeAll(), graph.db.categoryDao().observeAll()) { checks, movements, links, debts, cats ->
        val rows = checks.filter { it.status == "PAID" }.mapNotNull { check ->
            val settlement = graph.db.checkDao().liveSettlement(check.id) ?: return@mapNotNull null
            val movement = movements.find { it.id == settlement.movementId && !it.reversed } ?: return@mapNotNull null
            val unapplied = links.filter { it.checkId == check.id }.mapNotNull { link ->
                val debt = debts.find { it.id == link.debtId && it.remainingCachedMinor > 0 && it.statusCached in setOf("ACTIVE", "PARTIALLY_PAID") } ?: return@mapNotNull null
                if (graph.db.debtDao().settlements(debt.id).any { it.movementId == movement.id && it.reversedAt == null }) null else debt.id
            }.distinct()
            ReviewPayment(check, movement, unapplied)
        }
        CheckReviewState(rows, checks.filter { it.processingState in setOf("NEEDS_REPAIR", "NEEDS_CLASSIFICATION") && it.status in setOf("UPCOMING", "POSTPONED") }, cats.filter { it.kind == "EXPENSE" && it.archivedAt == null }, otherTypes=movements.filter {!it.reversed && it.classification=="OTHER_OUTFLOW" && rows.none {row->row.movement.id==it.id}},
            drafts = checks.filter { it.status == "DRAFT" }, loaded = true)
    }
    val state = combine(content,feedback,reportFilter) {s,f,selection ->
        fun matches(m:MovementWithState)= (selection.first?.contains(java.time.LocalDate.parse(m.effectiveDate)) ?: true) && (selection.second?.code?.let {it==m.currency} ?: true)
        s.copy(payments=s.payments.filter {matches(it.movement)},otherTypes=s.otherTypes.filter(::matches),
            repairs=if(selection.first!=null) emptyList() else s.repairs.filter {selection.second==null || it.currency==selection.second?.code},
            drafts=if(selection.first==null && selection.second==null) s.drafts else emptyList(),
            busy=f.first,changed=f.second,message=f.third)
    }.stateIn(viewModelScope,SharingStarted.WhileSubscribed(5_000),CheckReviewState())
    fun reclassify(row: ReviewPayment, to: Classification, categoryId: String?) {
        if (feedback.value.first) return
        feedback.value = Triple(true, false, null)
        val name = "review_${row.movement.id}_${row.movement.version}_${to}_${categoryId}"
        val key = saved.get<String>(name) ?: "UI:${UUID.randomUUID()}".also { saved[name] = it }
        viewModelScope.launch {
            try {
                when (val result = graph.ops.reclassifyMovement(key, row.movement.id, row.movement.version, to, categoryId)) {
                    is Outcome.Ok -> feedback.value = Triple(false, true, null)
                    is Outcome.Err -> feedback.value = Triple(false, false, result.error.checkMessage())
                }
            } finally { feedback.update { it.copy(first = false) } }
        }
    }
}

@Composable
fun CheckReviewScreen(vm: CheckReviewViewModel, onCheck: (String) -> Unit, onRepair: (String) -> Unit,
    onDebt: (String) -> Unit, onMovement: (String) -> Unit, onBack: () -> Unit,
    period:app.daftar.domain.metrics.Period?=null,currency:Currency?=null) {
    LaunchedEffect(period,currency){vm.filter(period,currency)}
    val s by vm.state.collectAsStateWithLifecycle()
    var expenseId by rememberSaveable { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp).testTag("screen_check_review"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        TextButton(onClick = onBack, modifier = Modifier.testTag("review_back")) { Text(stringResource(R.string.action_back)) }
        Text(stringResource(R.string.review_title), style = MaterialTheme.typography.titleLarge)
        if (s.changed) Text(stringResource(R.string.review_changed), modifier = Modifier.testTag("review_changed"))
        CheckMessageText(s.message)
        if (!s.loaded) return@Column
        if (s.isEmpty) Text(stringResource(R.string.review_empty), modifier = Modifier.testTag("review_empty"))
        @Composable fun title(label: Int, tag: String, rows: List<ReviewPayment>, extra:List<MovementWithState> = emptyList(),
            count: Int = rows.size + extra.size, countLabel: Int = R.string.review_count) {
            Text(stringResource(label), style = MaterialTheme.typography.titleMedium, modifier = Modifier.testTag("review_section_$tag"))
            Text(stringResource(countLabel, count), modifier = Modifier.testTag("review_count_$tag"))
            s.amounts(rows,extra).forEach { Text(formatMoney(it), modifier = Modifier.testTag("review_amount_${tag}_${it.currency.code}")) }
        }
        @Composable fun payment(row: ReviewPayment) {
            TextButton(onClick = { onCheck(row.check.id) }, modifier = Modifier.testTag("review_check_${row.check.id}")) { Text(row.check.checkNumber.orEmpty()) }
            Text(formatMoney(Money(row.movement.amountMinor, requireNotNull(Currency.fromCode(row.movement.currency)))))
            Text(row.movement.effectiveDate)
        }
        if (period == null && currency == null && s.drafts.isNotEmpty()) {
            Text(stringResource(R.string.checks_drafts), style = MaterialTheme.typography.titleMedium, modifier = Modifier.testTag("review_section_drafts"))
            Text(stringResource(R.string.review_draft_count, s.drafts.size), modifier = Modifier.testTag("review_count_drafts"))
            s.drafts.forEach { draft ->
                TextButton(onClick = { onRepair(draft.id) }, modifier = Modifier.testTag("review_draft_${draft.id}")) {
                    Text(draft.checkNumber?.takeIf { it.isNotBlank() } ?: stringResource(R.string.check_unnumbered))
                }
            }
        }
        title(R.string.review_types, "types", s.types,s.otherTypes)
        s.otherTypes.forEach {m->TextButton({onMovement(m.id)},modifier=Modifier.testTag("review_movement_${m.id}")){Text(m.note ?: m.effectiveDate);Text(formatMoney(Money(m.amountMinor,requireNotNull(Currency.fromCode(m.currency)))))} }
        s.types.forEach { row ->
            payment(row)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { expenseId = row.movement.id }, enabled = !s.busy, modifier = Modifier.testTag("review_expense_${row.check.id}")) { Text(stringResource(R.string.class_expense)) }
                OutlinedButton(onClick = { vm.reclassify(row, Classification.PRINCIPAL_OUT, null) }, enabled = !s.busy, modifier = Modifier.testTag("review_principal_${row.check.id}")) { Text(stringResource(R.string.class_principal_out)) }
            }
        }
        Text(stringResource(R.string.review_repairs), style = MaterialTheme.typography.titleMedium, modifier = Modifier.testTag("review_section_repairs"))
        Text(stringResource(R.string.review_check_count, s.repairs.size), modifier = Modifier.testTag("review_count_repairs"))
        s.repairs.forEach { row -> TextButton(onClick = { onRepair(row.id) }, modifier = Modifier.testTag("review_repair_${row.id}")) { Text(row.checkNumber ?: stringResource(R.string.check_repair)) } }
        title(R.string.review_unapplied, "unapplied", s.unapplied, count = s.unappliedLinkCount, countLabel = R.string.review_link_count)
        s.unapplied.forEach { row -> payment(row); row.unappliedDebtIds.forEach { debt ->
            TextButton(onClick = { onDebt(debt) }, modifier = Modifier.testTag("review_apply_$debt")) { Text(stringResource(R.string.check_apply_payment)) }
        } }
        title(R.string.review_assumed, "assumed", s.assumed)
        s.assumed.forEach { row -> payment(row)
            TextButton(onClick = { onMovement(row.movement.id) }, modifier = Modifier.testTag("review_movement_${row.check.id}")) { Text(stringResource(R.string.detail_reclassify)) }
        }
    }
    expenseId?.let { id -> AlertDialog(onDismissRequest = { expenseId = null }, title = { Text(stringResource(R.string.form_category)) },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) { s.categories.forEach { category ->
            TextButton(onClick = { s.types.find { it.movement.id == id }?.let { vm.reclassify(it, Classification.EXPENSE, category.id) }; expenseId = null }, modifier = Modifier.testTag("review_category_${category.id}")) { Text(categoryName(category)) }
        } } }, confirmButton = {}, dismissButton = { TextButton(onClick = { expenseId = null }) { Text(stringResource(R.string.action_cancel)) } }) }
}
