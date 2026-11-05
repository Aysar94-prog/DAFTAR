package app.daftar.feature.transactions

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.daftar.data.attachment.ImportOutcome
import app.daftar.data.attachment.ImportSource
import app.daftar.data.db.CategoryEntity
import app.daftar.data.ops.NewMovement
import app.daftar.data.ops.OpError
import app.daftar.domain.DomainError
import app.daftar.domain.Outcome
import app.daftar.domain.money.AmountParser
import app.daftar.domain.money.Currency
import app.daftar.domain.money.Money
import app.daftar.domain.movement.Classification
import app.daftar.domain.movement.Direction
import app.daftar.lock.AppLockController
import app.daftar.root.LedgerGraph
import app.daftar.domain.schedule.IncomeFrequency
import app.daftar.work.ScheduledIncomeConfig
import app.daftar.work.ScheduledIncomeCoordinator
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.InputStream
import java.time.LocalDate
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class FormError { AMOUNT, CATEGORY_REQUIRED, FUTURE_DATE, SCHEDULE_DATE, CURRENCY, STALE, SAVE_FAILED, ATTACHMENT_FAILED }

data class AttachedDocument(val documentId: String, val reusedExisting: Boolean)

data class MovementFormState(
    val loaded: Boolean = false,
    val direction: Direction = Direction.OUT,
    val editingId: String? = null,
    val amountText: String = "",
    val currency: Currency = Currency.USD,
    val currencies: List<Currency> = emptyList(),
    val categories: List<CategoryEntity> = emptyList(),
    val categoryId: String? = null,
    val date: LocalDate = LocalDate.now(),
    val today: LocalDate = LocalDate.now(),
    val note: String = "",
    val attachments: List<AttachedDocument> = emptyList(),
    val amountError: AmountParser.Reason? = null,
    val error: FormError? = null,
    val possibleDuplicate: Boolean = false,
    val saving: Boolean = false,
    val importing: Boolean = false,
    val scheduleIncome: Boolean = false,
    val incomeFrequency: IncomeFrequency = IncomeFrequency.MONTHLY,
    val nextIncomeDate: LocalDate = LocalDate.now(),
)

sealed interface FormEvent {
    /** Saved (or replayed). [undoable] is true for new entries (undo = reverse, 05 SCR-07). */
    data class Saved(val movementId: String, val undoable: Boolean) : FormEvent
}

/**
 * SCR-07 expense/income form (M02-P03-T02). The operation key is created once per form instance
 * and kept in [SavedStateHandle], so a double tap, a rotation or a process restart can never post
 * twice (TC-TXN-02). Future-dated money is refused with guidance to create an obligation (DR-40).
 */
@HiltViewModel
class MovementFormViewModel @Inject constructor(
    private val graph: LedgerGraph,
    private val lock: AppLockController,
    private val saved: SavedStateHandle,
    private val scheduledIncome: ScheduledIncomeCoordinator?,
) : ViewModel() {

    private val _state = MutableStateFlow(MovementFormState())
    val state: StateFlow<MovementFormState> = _state.asStateFlow()

    private val _events = Channel<FormEvent>(Channel.BUFFERED)
    val events = _events.receiveAsFlow()

    /** Emits when the amount field should take focus (opened from the launcher shortcut, M02-P04). */
    private val _focusAmount = Channel<Unit>(Channel.CONFLATED)
    val focusAmount = _focusAmount.receiveAsFlow()

    private var editingVersion = 0
    private var originalNote: String? = null

    private val operationKey: String
        get() = saved.get<String>(KEY_FORM) ?: "UI:${UUID.randomUUID()}".also { saved[KEY_FORM] = it }

    /** Called once by the screen with its route arguments. */
    fun start(direction: Direction, editingId: String?) {
        if (_state.value.loaded) return
        viewModelScope.launch {
            val db = graph.db
            val currencies = db.currencyDao().all()
            val default = currencies.firstOrNull { it.isDefault }?.code?.let(Currency::fromCode)
                ?: currencies.firstNotNullOfOrNull { Currency.fromCode(it.code) } ?: Currency.USD
            val today = graph.clock.today()
            var s = MovementFormState(
                loaded = true, direction = direction, currency = default,
                currencies = currencies.mapNotNull { Currency.fromCode(it.code) }, date = today, today = today,
            )
            if (editingId != null) {
                val m = db.movementDao().find(editingId)
                if (m != null) {
                    editingVersion = m.version
                    originalNote = m.note
                    val amount = Money(m.amountMinor, Currency.fromCode(m.currency) ?: default)
                    s = s.copy(
                        direction = Direction.valueOf(m.direction), editingId = editingId,
                        amountText = amount.toMajor().toPlainString(), currency = amount.currency,
                        categoryId = m.categoryId, date = LocalDate.parse(m.effectiveDate), note = m.note.orEmpty(),
                        attachments = db.movementDao().documentIds(editingId).map { AttachedDocument(it, reusedExisting = true) },
                    )
                }
            }
            _state.value = s.copy(categories = categoriesFor(s.direction), nextIncomeDate = today)
            _focusAmount.trySend(Unit)
        }
    }

    fun requestAmountFocus() {
        _focusAmount.trySend(Unit)
    }

    fun setDirection(direction: Direction) {
        if (_state.value.editingId != null || direction == _state.value.direction) return
        viewModelScope.launch {
            _state.update { it.copy(direction = direction, categoryId = null, categories = categoriesFor(direction), error = null) }
        }
    }

    fun setScheduleIncome(enabled: Boolean) = _state.update { it.copy(scheduleIncome = enabled) }
    fun setIncomeFrequency(value: IncomeFrequency) = _state.update { it.copy(incomeFrequency = value) }
    fun setNextIncomeDate(value: LocalDate) = _state.update { it.copy(nextIncomeDate = value) }

    fun setAmount(text: String) {
        _state.update { it.copy(amountText = text, amountError = null, error = it.error.takeUnless { e -> e == FormError.AMOUNT }) }
        refreshDuplicateHint()
    }

    fun setCurrency(currency: Currency) {
        _state.update { it.copy(currency = currency, amountError = null) }
        refreshDuplicateHint()
    }

    fun setCategory(id: String) {
        _state.update { it.copy(categoryId = id, error = it.error.takeUnless { e -> e == FormError.CATEGORY_REQUIRED }) }
        refreshDuplicateHint()
    }

    fun setDate(date: LocalDate) {
        _state.update { it.copy(date = date, error = if (date.isAfter(it.today)) FormError.FUTURE_DATE else null) }
        refreshDuplicateHint()
    }

    fun setNote(note: String) = _state.update { it.copy(note = note) }

    /** Must be called right before launching a picker or the camera, so returning does not relock. */
    fun beforeExternalActivity() = lock.allowOneExternalActivity()

    /** Imports a picked/captured file into a private copy (08 §2); duplicates link the existing document. */
    fun importAttachment(
        open: () -> InputStream?,
        declaredSize: Long?,
        declaredType: String?,
        source: ImportSource,
        kind: String,
        cleanup: () -> Unit = {},
    ) {
        val service = graph.attachments() ?: run {
            cleanup()
            _state.update { it.copy(error = FormError.ATTACHMENT_FAILED) }
            return
        }
        _state.update { it.copy(importing = true) }
        viewModelScope.launch {
            val outcome = try {
                service.stage(open, declaredSize, declaredType, kind, source)
            } finally {
                cleanup() // e.g. delete the plaintext camera file once the encrypted copy is staged
            }
            val attached = when (val r = outcome) {
                is ImportOutcome.Failed -> null
                is ImportOutcome.Staged -> {
                    val existing = r.staged.duplicateOfDocumentId
                    if (existing != null) {
                        service.discard(r.staged.jobId)
                        AttachedDocument(existing, reusedExisting = true)
                    } else {
                        service.commit(r.staged.jobId, title = "")?.let { AttachedDocument(it, reusedExisting = false) }
                    }
                }
            }
            _state.update {
                if (attached == null) it.copy(importing = false, error = FormError.ATTACHMENT_FAILED)
                else it.copy(importing = false, attachments = (it.attachments + attached).distinctBy { a -> a.documentId })
            }
        }
    }

    fun removeAttachment(documentId: String) {
        if (_state.value.editingId != null) return // links of a posted movement are kept (history)
        _state.update { it.copy(attachments = it.attachments.filterNot { a -> a.documentId == documentId }) }
    }

    fun save() {
        val s = _state.value
        if (s.saving || !s.loaded) return
        val amount = when (val r = AmountParser.parse(s.amountText, s.currency)) {
            is Outcome.Err -> {
                _state.update { it.copy(amountError = (r.error as? DomainError.InvalidAmount)?.reason, error = FormError.AMOUNT) }
                return
            }
            is Outcome.Ok -> r.value
        }
        if (s.categoryId == null) {
            _state.update { it.copy(error = FormError.CATEGORY_REQUIRED) }
            return
        }
        if (s.date.isAfter(s.today)) {
            _state.update { it.copy(error = FormError.FUTURE_DATE) }
            return
        }
        if (s.direction == Direction.IN && s.scheduleIncome && s.nextIncomeDate.isBefore(s.today)) {
            _state.update { it.copy(error = FormError.SCHEDULE_DATE) }
            return
        }
        if (s.direction == Direction.IN && s.scheduleIncome && s.editingId == null) {
            _state.update { it.copy(saving = true, error = null) }
            viewModelScope.launch {
                checkNotNull(scheduledIncome).save(ScheduledIncomeConfig(amount.minor, s.currency.code, s.incomeFrequency, s.nextIncomeDate))
                _state.update { it.copy(saving = false) }
                _events.send(FormEvent.Saved("scheduled-income", undoable = false))
            }
            return
        }
        val classification = if (s.direction == Direction.IN) Classification.INCOME else Classification.EXPENSE
        val input = NewMovement(
            direction = s.direction, classification = classification, categoryId = s.categoryId, amount = amount,
            effectiveDate = s.date, note = s.note.trim().ifEmpty { null }, documentIds = s.attachments.map { it.documentId },
        )
        _state.update { it.copy(saving = true, error = null) }
        viewModelScope.launch {
            val result = when (val editing = s.editingId) {
                null -> graph.ops.recordMovement(operationKey, input)
                else -> saveEdit(editing, input)
            }
            when (result) {
                is Outcome.Ok -> {
                    _state.update { it.copy(saving = false) }
                    _events.send(FormEvent.Saved(result.value.value, undoable = s.editingId == null && !result.value.replayed))
                }
                is Outcome.Err -> _state.update { it.copy(saving = false, error = result.error.toFormError()) }
            }
        }
    }

    /** Note-only edits change the note in place; any financial change is a correction (DR-41). */
    private suspend fun saveEdit(id: String, input: NewMovement): Outcome<app.daftar.data.ops.OpResult<String>, OpError> {
        val current = graph.db.movementDao().find(id) ?: return Outcome.Err(OpError.NotFound)
        val financialChange = current.amountMinor != input.amount.minor || current.currency != input.amount.currency.code ||
            current.categoryId != input.categoryId || current.effectiveDate != input.effectiveDate.toString() ||
            current.direction != input.direction.name
        return if (financialChange) {
            graph.ops.correctMovement(operationKey, id, editingVersion, input)
        } else {
            graph.ops.updateNote(operationKey, id, editingVersion, input.note)
        }
    }

    private fun refreshDuplicateHint() {
        val s = _state.value
        if (s.editingId != null) return
        val amount = (AmountParser.parse(s.amountText, s.currency) as? Outcome.Ok)?.value
        if (amount == null || s.categoryId == null) {
            _state.update { it.copy(possibleDuplicate = false) }
            return
        }
        viewModelScope.launch {
            val since = graph.clock.now().toEpochMilli() - DUPLICATE_WINDOW_MS
            val n = graph.db.movementDao().countSimilarRecent(amount.minor, amount.currency.code, s.categoryId, s.date.toString(), since)
            _state.update { it.copy(possibleDuplicate = n > 0) }
        }
    }

    private suspend fun categoriesFor(direction: Direction): List<CategoryEntity> =
        graph.db.categoryDao().active(if (direction == Direction.IN) "INCOME" else "EXPENSE")

    private fun OpError.toFormError(): FormError = when (this) {
        OpError.StaleVersion -> FormError.STALE
        OpError.CurrencyNotEnabled -> FormError.CURRENCY
        OpError.CategoryUnavailable -> FormError.CATEGORY_REQUIRED
        is OpError.Rule -> when (error) {
            DomainError.FutureEffectiveDate -> FormError.FUTURE_DATE
            is DomainError.InvalidAmount -> FormError.AMOUNT
            else -> FormError.SAVE_FAILED
        }
        else -> FormError.SAVE_FAILED
    }

    companion object {
        const val KEY_FORM = "form_operation_key"
        const val DUPLICATE_WINDOW_MS = 10L * 60 * 1000
    }
}
