package app.daftar.feature.obligations

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.daftar.data.db.CategoryEntity
import app.daftar.data.db.DueDateChangeEntity
import app.daftar.data.db.ObligationEntity
import app.daftar.data.ops.NewInstallmentSeries
import app.daftar.data.ops.NewObligation
import app.daftar.data.ops.OpError
import app.daftar.domain.DomainError
import app.daftar.domain.Outcome
import app.daftar.domain.money.AmountParser
import app.daftar.domain.money.Currency
import app.daftar.domain.money.Money
import app.daftar.domain.obligation.ObligationRules
import app.daftar.domain.obligation.ObligationStatus
import app.daftar.domain.obligation.ObligationType
import app.daftar.domain.obligation.SeriesFrequency
import app.daftar.domain.reminder.ReminderPlanner
import app.daftar.root.LedgerGraph
import app.daftar.work.ReminderPrefs
import app.daftar.work.ReminderSettings
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.LocalDate
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Reminder offsets of SCR-13 (days before due) and their bits in `reminder_offsets` (04 §3.4). */
val REMINDER_OFFSETS = ReminderPlanner.ALLOWED_OFFSETS

fun reminderMask(days: Set<Int>): Int = ReminderPlanner.maskOf(days)

fun reminderDays(mask: Int): List<Int> = ReminderPlanner.offsetsOf(mask)

enum class ObligationFormError { TITLE_REQUIRED, AMOUNT, CATEGORY_REQUIRED, COUNT, DATE_TOO_FAR, CURRENCY, SAVE_FAILED }

/** "36 installments of 138.888, the last 138.920" (SCR-13 preview). */
data class SeriesPreview(val count: Int, val first: Money, val last: Money)

data class ObligationFormState(
    val loaded: Boolean = false,
    val type: ObligationType = ObligationType.BILL,
    val title: String = "",
    val amountText: String = "",
    val currency: Currency = Currency.USD,
    val currencies: List<Currency> = emptyList(),
    val categories: List<CategoryEntity> = emptyList(),
    val categoryId: String? = null,
    val dueDate: LocalDate = LocalDate.now(),
    val today: LocalDate = LocalDate.now(),
    val reminders: Set<Int> = ReminderPrefs.DEFAULT_OFFSETS,
    val note: String = "",
    val isSeries: Boolean = false,
    val countText: String = "12",
    val frequency: SeriesFrequency = SeriesFrequency.MONTHLY,
    val amountIsTotal: Boolean = false,
    val preview: SeriesPreview? = null,
    val amountError: AmountParser.Reason? = null,
    val error: ObligationFormError? = null,
    val saving: Boolean = false,
)

sealed interface ObligationFormEvent {
    /** [id] is the obligation id, or the series id when [series] is true. */
    data class Saved(val id: String, val series: Boolean, val withReminders: Boolean = false) : ObligationFormEvent
}

/**
 * SCR-13 bill / installment / series form (M03-P02-T02). Like SCR-07, the operation key lives in
 * [SavedStateHandle], so a double tap or a process restart creates the obligation once.
 */
@HiltViewModel
class ObligationFormViewModel @Inject constructor(
    private val graph: LedgerGraph,
    private val saved: SavedStateHandle,
    private val reminderSettings: ReminderSettings,
) : ViewModel() {

    private val _state = MutableStateFlow(ObligationFormState())
    val state: StateFlow<ObligationFormState> = _state.asStateFlow()

    private val _events = Channel<ObligationFormEvent>(Channel.BUFFERED)
    val events = _events.receiveAsFlow()

    private val operationKey: String
        get() = saved.get<String>(KEY_FORM) ?: "UI:${UUID.randomUUID()}".also { saved[KEY_FORM] = it }

    fun start() {
        if (_state.value.loaded) return
        viewModelScope.launch {
            val db = graph.db
            val currencies = db.currencyDao().all()
            val default = currencies.firstOrNull { it.isDefault }?.code?.let(Currency::fromCode)
                ?: currencies.firstNotNullOfOrNull { Currency.fromCode(it.code) } ?: Currency.USD
            val categories = db.categoryDao().active("EXPENSE")
            val today = graph.clock.today()
            _state.value = ObligationFormState(
                loaded = true, currency = default, currencies = currencies.mapNotNull { Currency.fromCode(it.code) },
                categories = categories, categoryId = categories.firstOrNull { it.id == DEFAULT_CATEGORY }?.id,
                dueDate = today, today = today, reminders = reminderSettings.current().defaultOffsets,
            )
        }
    }

    fun setType(type: ObligationType) = update { it.copy(type = type, amountIsTotal = if (type == ObligationType.BILL) false else it.amountIsTotal) }
    fun setTitle(title: String) = update { it.copy(title = title, error = it.error.takeUnless { e -> e == ObligationFormError.TITLE_REQUIRED }) }
    fun setAmount(text: String) = update { it.copy(amountText = text, amountError = null, error = it.error.takeUnless { e -> e == ObligationFormError.AMOUNT }) }
    fun setCurrency(currency: Currency) = update { it.copy(currency = currency, amountError = null) }
    fun setCategory(id: String) = update { it.copy(categoryId = id, error = it.error.takeUnless { e -> e == ObligationFormError.CATEGORY_REQUIRED }) }
    fun setDueDate(date: LocalDate) = update { it.copy(dueDate = date, error = it.error.takeUnless { e -> e == ObligationFormError.DATE_TOO_FAR }) }
    fun toggleReminder(days: Int) = update { it.copy(reminders = if (days in it.reminders) it.reminders - days else it.reminders + days) }
    fun setNote(note: String) = update { it.copy(note = note) }
    fun setSeries(on: Boolean) = update { it.copy(isSeries = on) }
    fun setCount(text: String) = update { it.copy(countText = text.filter(Char::isDigit).take(3), error = it.error.takeUnless { e -> e == ObligationFormError.COUNT }) }
    fun setFrequency(f: SeriesFrequency) = update { it.copy(frequency = f) }
    fun setAmountIsTotal(total: Boolean) = update { it.copy(amountIsTotal = total) }

    /** Applies [change] and recomputes the series preview. */
    private fun update(change: (ObligationFormState) -> ObligationFormState) = _state.update { s -> change(s).let { it.copy(preview = preview(it)) } }

    fun save() {
        val s = _state.value
        if (s.saving || !s.loaded) return
        if (s.title.isBlank()) return fail(ObligationFormError.TITLE_REQUIRED)
        val amount = when (val r = AmountParser.parse(s.amountText, s.currency)) {
            is Outcome.Err -> {
                _state.update { it.copy(amountError = (r.error as? DomainError.InvalidAmount)?.reason, error = ObligationFormError.AMOUNT) }
                return
            }
            is Outcome.Ok -> r.value
        }
        val categoryId = s.categoryId ?: return fail(ObligationFormError.CATEGORY_REQUIRED)
        val count = if (s.isSeries) s.countText.toIntOrNull()?.takeIf { it in 1..ObligationRules.MAX_SERIES_COUNT }
            ?: return fail(ObligationFormError.COUNT) else 1
        val note = s.note.trim().ifEmpty { null }
        _state.update { it.copy(saving = true, error = null) }
        viewModelScope.launch {
            val result = if (s.isSeries) {
                graph.ops.createInstallmentSeries(operationKey, NewInstallmentSeries(s.title, amount,
                    amountIsTotal = s.type == ObligationType.INSTALLMENT && s.amountIsTotal, count = count, frequency = s.frequency,
                    firstDueDate = s.dueDate, categoryId = categoryId, note = note, reminderOffsets = reminderMask(s.reminders), type = s.type))
            } else {
                graph.ops.createObligation(operationKey, NewObligation(s.type, s.title, amount, categoryId, s.dueDate, note, reminderMask(s.reminders)))
            }
            when (result) {
                is Outcome.Ok -> {
                    _state.update { it.copy(saving = false) }
                    _events.send(ObligationFormEvent.Saved(result.value.value, s.isSeries, withReminders = s.reminders.isNotEmpty()))
                }
                is Outcome.Err -> _state.update { it.copy(saving = false, error = result.error.toFormError()) }
            }
        }
    }

    private fun fail(e: ObligationFormError) = _state.update { it.copy(error = e) }

    private fun OpError.toFormError(): ObligationFormError = when (this) {
        OpError.CurrencyNotEnabled -> ObligationFormError.CURRENCY
        OpError.CategoryUnavailable -> ObligationFormError.CATEGORY_REQUIRED
        is OpError.Rule -> when (error) {
            DomainError.DueDateTooFar -> ObligationFormError.DATE_TOO_FAR
            DomainError.InvalidSeriesCount -> ObligationFormError.COUNT
            is DomainError.InvalidAmount -> ObligationFormError.AMOUNT
            else -> ObligationFormError.SAVE_FAILED
        }
        else -> ObligationFormError.SAVE_FAILED
    }

    companion object {
        const val KEY_FORM = "obligation_form_operation_key"
        const val DEFAULT_CATEGORY = "sys.expense.bills"

        fun preview(s: ObligationFormState): SeriesPreview? {
            if (!s.isSeries) return null
            val count = s.countText.toIntOrNull() ?: return null
            val amount = (AmountParser.parse(s.amountText, s.currency) as? Outcome.Ok)?.value ?: return null
            val parts = (if (s.amountIsTotal) ObligationRules.splitTotal(amount, count) else ObligationRules.repeatAmount(amount, count))
                .let { (it as? Outcome.Ok)?.value } ?: return null
            return SeriesPreview(count, parts.first(), parts.last())
        }
    }
}

enum class DetailMessage { ALREADY_PAID, STALE, INVALID, PAY_AMOUNT, PAY_FUTURE, SAME_DATE, DATE_TOO_FAR, FAILED }

data class ObligationDetailState(
    val obligation: ObligationEntity? = null,
    val category: CategoryEntity? = null,
    val seriesCount: Int? = null,
    val dueChanges: List<DueDateChangeEntity> = emptyList(),
    val paymentMovementId: String? = null,
    val today: LocalDate = LocalDate.now(),
    val message: DetailMessage? = null,
    val busy: Boolean = false,
)

/** SCR-14 details and SCR-15 payment sheet (M03-P02-T02). */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class ObligationDetailViewModel @Inject constructor(private val graph: LedgerGraph) : ViewModel() {
    fun documents(id:String)=graph.db.documentDao().forTarget("OBLIGATION",id)


    private val id = MutableStateFlow<String?>(null)
    private val message = MutableStateFlow<DetailMessage?>(null)
    private val busy = MutableStateFlow(false)

    val state: StateFlow<ObligationDetailState> = combine(
        id.filterNotNull().flatMapLatest { graph.db.obligationDao().observe(it) },
        message,
        busy,
    ) { o, msg, isBusy ->
        val dao = graph.db.obligationDao()
        ObligationDetailState(
            obligation = o,
            category = o?.let { graph.db.categoryDao().find(it.categoryId) },
            seriesCount = o?.seriesId?.let { dao.findSeries(it)?.count },
            dueChanges = o?.let { dao.dueDateChanges(it.id) }.orEmpty(),
            paymentMovementId = o?.let { dao.activeSettlement(it.id)?.movementId },
            today = graph.clock.today(),
            message = msg,
            busy = isBusy,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ObligationDetailState())

    fun load(obligationId: String) {
        id.value = obligationId
    }

    fun dismissMessage() {
        message.value = null
    }

    /**
     * SCR-15: one expense, keyed `OBLIGATION_PAY:{id}:{revision}`. A replay or a PAID refusal means
     * another screen already paid it: "this obligation was already paid" (TC-OBL-01).
     */
    fun pay(amountText: String, date: LocalDate, note: String?, onPaid: () -> Unit) = act { o ->
        val currency = Currency.fromCode(o.currency) ?: return@act
        val amount = when (val r = AmountParser.parse(amountText, currency)) {
            is Outcome.Err -> return@act run { message.value = DetailMessage.PAY_AMOUNT }
            is Outcome.Ok -> r.value
        }
        when (val r = graph.ops.payObligation(o.id, o.dueRevision, o.version, amount, date, note?.trim()?.ifEmpty { null })) {
            is Outcome.Ok -> if (r.value.replayed) message.value = DetailMessage.ALREADY_PAID else onPaid()
            is Outcome.Err -> message.value = r.error.toMessage()
        }
    }

    fun postpone(newDate: LocalDate) = act { o ->
        val r = graph.ops.postponeObligation(key(), o.id, o.version, newDate)
        message.value = (r as? Outcome.Err)?.error?.toMessage()
    }

    fun cancel() = act { o ->
        val r = graph.ops.cancelObligation(key(), o.id, o.version)
        message.value = (r as? Outcome.Err)?.error?.toMessage()
    }

    /** "Undo payment" (TC-OBL-05): reverses the expense and reopens the obligation. */
    fun undoPayment() = act { o ->
        val r = graph.ops.undoObligationPayment(key(), o.id, o.version)
        message.value = (r as? Outcome.Err)?.error?.toMessage()
    }

    private fun act(block: suspend (ObligationEntity) -> Unit) {
        val o = state.value.obligation ?: return
        if (busy.value) return
        busy.value = true
        message.value = null
        viewModelScope.launch {
            try {
                // Re-read so the version and revision are current even if the flow has not emitted yet.
                block(graph.db.obligationDao().find(o.id) ?: o)
            } finally {
                busy.value = false
            }
        }
    }

    private fun key() = "UI:${UUID.randomUUID()}"

    private fun OpError.toMessage(): DetailMessage = when (this) {
        OpError.StaleVersion -> DetailMessage.STALE
        is OpError.Rule -> when (val e = error) {
            is DomainError.InvalidTransition ->
                if (e.from == ObligationStatus.PAID) DetailMessage.ALREADY_PAID else DetailMessage.INVALID
            is DomainError.InvalidAmount, is DomainError.CurrencyMismatch -> DetailMessage.PAY_AMOUNT
            DomainError.FutureEffectiveDate -> DetailMessage.PAY_FUTURE
            DomainError.SameDueDate -> DetailMessage.SAME_DATE
            DomainError.DueDateTooFar -> DetailMessage.DATE_TOO_FAR
            else -> DetailMessage.FAILED
        }
        else -> DetailMessage.FAILED
    }
}
