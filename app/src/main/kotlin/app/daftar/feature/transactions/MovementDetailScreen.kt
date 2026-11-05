package app.daftar.feature.transactions

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.daftar.R
import app.daftar.data.db.CategoryEntity
import app.daftar.data.db.MovementWithState
import app.daftar.data.ops.OpError
import app.daftar.designsystem.DaftarCard
import app.daftar.domain.Outcome
import app.daftar.domain.money.Currency
import app.daftar.domain.money.Money
import app.daftar.domain.movement.Classification
import app.daftar.root.LedgerGraph
import app.daftar.ui.categoryName
import app.daftar.ui.classificationLabel
import app.daftar.ui.formatMoney
import dagger.hilt.android.lifecycle.HiltViewModel
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class MovementDetailState(
    val movement: MovementWithState? = null,
    val categories: Map<String, CategoryEntity> = emptyMap(),
    val documentCount: Int = 0,
    val supersededAmount: Money? = null,
    val error: OpError? = null,
    val paidCheckId: String? = null,
)

/** SCR-08 (M02-P03-T03): details, edit (correction), delete (= reversal) and reclassification. */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class MovementDetailViewModel @Inject constructor(private val graph: LedgerGraph, private val saved: androidx.lifecycle.SavedStateHandle) : ViewModel() {
    fun documents(id:String)=graph.db.documentDao().forTarget("MOVEMENT",id)


    private val id = MutableStateFlow<String?>(null)
    private val error = MutableStateFlow<OpError?>(null)

    val state: StateFlow<MovementDetailState> = combine(
        id.filterNotNull().flatMapLatest { graph.db.movementDao().observe(it) },
        graph.db.categoryDao().observeAll(),
        error,
    ) { m, cats, err ->
        val docs = m?.let { graph.db.movementDao().documentIds(it.id).size } ?: 0
        val superseded = m?.supersedesId?.let { graph.db.movementDao().superseded(m.id) }?.let {
            Money(it.amountMinor, Currency.fromCode(it.currency) ?: Currency.USD)
        }
        val paidCheckId = m?.let { graph.db.checkDao().activeSettlementForMovement(it.id)?.checkId }
        MovementDetailState(m, cats.associateBy { it.id }, docs, superseded, err, paidCheckId)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), MovementDetailState())

    fun load(movementId: String) {
        id.value = movementId
    }

    /** "Delete" = reversal (DR-09): totals drop it, history and documents stay; SCR-09 can restore. */
    fun delete(onDone: () -> Unit) {
        val m = state.value.movement ?: return
        viewModelScope.launch {
            when (val r = graph.ops.reverseMovement("UI:${UUID.randomUUID()}", m.id, m.version)) {
                is Outcome.Ok -> onDone()
                is Outcome.Err -> error.value = r.error
            }
        }
    }

    /** DR-20: only between outflow classes; the amount and balance never change. */
    fun reclassify(to: Classification, categoryId: String?) {
        val m = state.value.movement ?: return
        viewModelScope.launch {
            val r = graph.ops.reclassifyMovement(saved.get<String>("class_${m.id}_${m.version}_${to}_${categoryId}") ?: "UI:${UUID.randomUUID()}".also {
                saved["class_${m.id}_${m.version}_${to}_${categoryId}"] = it
            }, m.id, m.version, to, categoryId)
            error.value = (r as? Outcome.Err)?.error
        }
    }
}

@Composable
fun MovementDetailScreen(
    viewModel: MovementDetailViewModel,
    movementId: String,
    onEdit: (String) -> Unit,
    onBack: () -> Unit,
    onDocument:(String)->Unit = {},
    onCheck:(String)->Unit = {},
) {
    androidx.compose.runtime.LaunchedEffect(movementId) { viewModel.load(movementId) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    val m = state.movement
    Surface(Modifier.fillMaxSize().testTag("screen_movement_detail")) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            TextButton(onClick = onBack,modifier=Modifier.testTag("movement_detail_back")) { Text(stringResource(R.string.action_back)) }
            if (m == null) return@Column
            val c = Classification.valueOf(m.classification)
            val amount = Money(m.amountMinor, Currency.fromCode(m.currency) ?: Currency.USD)
            Text(formatMoney(amount), style = MaterialTheme.typography.displaySmall, modifier = Modifier.semantics { heading() }.testTag("detail_amount"))
            DaftarCard {
                Text(stringResource(R.string.detail_type, stringResource(classificationLabel(c))))
                m.categoryId?.let { state.categories[it] }?.let { Text(stringResource(R.string.detail_category, categoryName(it))) }
                Text(stringResource(R.string.detail_date, m.effectiveDate))
                m.note?.let { Text(stringResource(R.string.detail_note, it)) }
                Text(stringResource(R.string.detail_documents, state.documentCount))
                val documents by androidx.compose.runtime.remember(movementId){viewModel.documents(movementId)}.collectAsStateWithLifecycle(emptyList())
                app.daftar.feature.documents.RecordDocumentLinks(documents,onDocument)
                if (m.provenance == "AUTO_ASSUMED") Text(stringResource(R.string.badge_assumed))
                state.supersededAmount?.let { Text(stringResource(R.string.detail_corrected_from, formatMoney(it))) }
                if (m.reversed) Text(stringResource(R.string.detail_reversed), color = MaterialTheme.colorScheme.error)
            }
            state.error?.let { Text(stringResource(R.string.detail_error), color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("detail_error")) }
            if (!m.reversed) {
                val paidCheckId = state.paidCheckId
                if (paidCheckId != null) {
                    Text(stringResource(R.string.detail_paid_check_delete_explanation), modifier = Modifier.testTag("detail_paid_check_explanation"))
                    OutlinedButton({ onCheck(paidCheckId) }, modifier = Modifier.testTag("detail_manage_paid_check")) { Text(stringResource(R.string.detail_manage_paid_check)) }
                } else {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { onEdit(m.id) }, modifier = Modifier.testTag("detail_edit")) { Text(stringResource(R.string.action_edit)) }
                    OutlinedButton(onClick = { confirmDelete = true }, modifier = Modifier.testTag("detail_delete")) { Text(stringResource(R.string.action_delete)) }
                }
                }
                if (m.direction == "OUT") {
                    Text(stringResource(R.string.detail_reclassify), style = MaterialTheme.typography.titleMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = c == Classification.OTHER_OUTFLOW,
                            onClick = { viewModel.reclassify(Classification.OTHER_OUTFLOW, null) },
                            label = { Text(stringResource(R.string.class_other_outflow)) })
                        FilterChip(selected = c == Classification.PRINCIPAL_OUT,
                            onClick = { viewModel.reclassify(Classification.PRINCIPAL_OUT, null) },
                            label = { Text(stringResource(R.string.class_principal_out)) })
                        state.categories.values.filter { it.kind == "EXPENSE" && it.archivedAt == null }.forEach { cat ->
                            FilterChip(selected = c == Classification.EXPENSE && m.categoryId == cat.id,
                                onClick = { viewModel.reclassify(Classification.EXPENSE, cat.id) },
                                label = { Text(categoryName(cat)) })
                        }
                    }
                }
            }
        }
    }
    if (confirmDelete && m != null) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(stringResource(R.string.delete_title)) },
            text = { Text(stringResource(R.string.delete_body)) },
            confirmButton = {
                TextButton(onClick = { confirmDelete = false; viewModel.delete(onBack) }, modifier = Modifier.testTag("confirm_delete")) {
                    Text(stringResource(R.string.action_delete))
                }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

/** SCR-09: user-deleted movements with restore (a new movement with the same values). */
@HiltViewModel
class DeletedMovementsViewModel @Inject constructor(private val graph: LedgerGraph, private val saved: androidx.lifecycle.SavedStateHandle) : ViewModel() {
    val items: StateFlow<List<MovementWithState>> = graph.db.movementDao().observeUserDeleted()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun restore(id: String) {
        viewModelScope.launch { graph.ops.restoreMovement("UI:${UUID.randomUUID()}", id) }
    }
}

@Composable
fun DeletedMovementsScreen(viewModel: DeletedMovementsViewModel, onBack: () -> Unit) {
    val items by viewModel.items.collectAsStateWithLifecycle()
    Surface(Modifier.fillMaxSize().testTag("screen_deleted")) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = onBack) { Text(stringResource(R.string.action_back)) }
            Text(stringResource(R.string.tx_deleted), style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
            if (items.isEmpty()) Text(stringResource(R.string.deleted_empty))
            items.forEach { m ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Column(Modifier.weight(1f)) {
                        Text(formatMoney(Money(m.amountMinor, Currency.fromCode(m.currency) ?: Currency.USD)))
                        Text(m.effectiveDate, style = MaterialTheme.typography.labelMedium)
                    }
                    TextButton(onClick = { viewModel.restore(m.id) }, modifier = Modifier.testTag("restore_${m.id}")) {
                        Text(stringResource(R.string.action_restore))
                    }
                }
            }
        }
    }
}

