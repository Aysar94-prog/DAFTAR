package app.daftar.feature.debts

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.daftar.data.db.CheckEntity
import app.daftar.data.db.DebtCheckLinkEntity
import app.daftar.data.db.CategoryEntity
import app.daftar.data.db.DebtEntity
import app.daftar.data.db.DebtSettlementEntity
import app.daftar.data.db.MovementWithState
import app.daftar.data.ops.NewDebt
import app.daftar.data.ops.OpError
import app.daftar.data.ops.OpResult
import app.daftar.domain.DomainError
import app.daftar.domain.Outcome
import app.daftar.domain.debt.DebtDirection
import app.daftar.domain.debt.DebtStatus
import app.daftar.domain.debt.OriginationType
import app.daftar.domain.money.AmountParser
import app.daftar.domain.money.Currency
import app.daftar.domain.money.Money
import app.daftar.domain.movement.Classification
import app.daftar.domain.reminder.ReminderPlanner
import app.daftar.root.LedgerGraph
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

// --- SCR-22: the Debts tab ------------------------------------------------------------------

enum class DebtStatusFilter { ALL, ACTIVE, PARTIALLY_PAID, CLOSED }

data class DebtsState(
    val loading: Boolean = true,
    val side: DebtDirection = DebtDirection.RECEIVABLE,
    val filter: DebtStatusFilter = DebtStatusFilter.ALL,
    val debts: List<DebtEntity> = emptyList(),
    /** Remaining of open debts on this side, per currency (never mixed). */
    val totals: List<Money> = emptyList(),
)

@HiltViewModel
class DebtsViewModel @Inject constructor(graph: LedgerGraph) : ViewModel() {
    private val side = MutableStateFlow(DebtDirection.RECEIVABLE)
    private val filter = MutableStateFlow(DebtStatusFilter.ALL)

    val state: StateFlow<DebtsState> = combine(graph.db.debtDao().observeAll(), side, filter) { all, s, f ->
        val onSide = all.filter { it.direction == s.name }
        DebtsState(false, s, f, onSide.filter { matches(it, f) }, totals(onSide))
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DebtsState())

    fun setSide(s: DebtDirection) {
        side.value = s
    }

    fun setFilter(f: DebtStatusFilter) {
        filter.value = f
    }

    companion object {
        fun isOpen(d: DebtEntity) = d.statusCached == DebtStatus.ACTIVE.name || d.statusCached == DebtStatus.PARTIALLY_PAID.name

        /** "Closed" includes manual closes (OQ-07). */
        fun matches(d: DebtEntity, f: DebtStatusFilter) = when (f) {
            DebtStatusFilter.ALL -> true
            DebtStatusFilter.ACTIVE -> d.statusCached == DebtStatus.ACTIVE.name
            DebtStatusFilter.PARTIALLY_PAID -> d.statusCached == DebtStatus.PARTIALLY_PAID.name
            DebtStatusFilter.CLOSED -> !isOpen(d)
        }

        fun totals(debts: List<DebtEntity>): List<Money> = debts.filter(::isOpen).groupBy { it.currency }.mapNotNull { (code, list) ->
            val c = Currency.fromCode(code) ?: return@mapNotNull null
            Money(list.fold(0L) { acc, d -> Math.addExact(acc, d.remainingCachedMinor) }, c)
        }
    }
}

// --- SCR-23: the debt form ------------------------------------------------------------------

/**
 * What saving does to the recorded balance (SCR-23 impact text). It is derived from the same
 * origination table the operation uses (02 §7.1), so the text always matches the real movement.
 */
enum class DebtImpact { OUT_AS_PRINCIPAL, IN_AS_PRINCIPAL, NONE_PRE_EXISTING, NONE_EXPENSE_LATER, NONE_INCOME_LATER }

fun debtImpact(type: OriginationType, preExisting: Boolean): DebtImpact = when {
    preExisting && type.isCash -> DebtImpact.NONE_PRE_EXISTING
    type.origination == Classification.PRINCIPAL_OUT -> DebtImpact.OUT_AS_PRINCIPAL
    type.origination == Classification.PRINCIPAL_IN -> DebtImpact.IN_AS_PRINCIPAL
    type.settlement == Classification.EXPENSE -> DebtImpact.NONE_EXPENSE_LATER
    else -> DebtImpact.NONE_INCOME_LATER
}

enum class DebtFormError { TYPE_REQUIRED, COUNTERPARTY, AMOUNT, CATEGORY_REQUIRED, FUTURE_DATE, DUE_TOO_FAR, CURRENCY, SAVE_FAILED }

data class DebtFormState(
    val loaded: Boolean = false,
    val type: OriginationType? = null,
    val counterparty: String = "",
    val amountText: String = "",
    val currency: Currency = Currency.USD,
    val currencies: List<Currency> = emptyList(),
    val incomeCategories: List<CategoryEntity> = emptyList(),
    val expenseCategories: List<CategoryEntity> = emptyList(),
    val categoryId: String? = null,
    val date: LocalDate = LocalDate.now(),
    val today: LocalDate = LocalDate.now(),
    val dueDate: LocalDate? = null,
    val description: String = "",
    val preExisting: Boolean = false,
    val reminders: Set<Int> = emptySet(),
    val amountError: AmountParser.Reason? = null,
    val error: DebtFormError? = null,
    val saving: Boolean = false,
) {
    val categories: List<CategoryEntity>
        get() = when (type?.settlement) {
            Classification.INCOME -> incomeCategories
            Classification.EXPENSE -> expenseCategories
            else -> emptyList()
        }
    val impact: DebtImpact? get() = type?.let { debtImpact(it, preExisting) }
}

@HiltViewModel
class DebtFormViewModel @Inject constructor(
    private val graph: LedgerGraph,
    private val saved: SavedStateHandle,
    private val reminderSettings: ReminderSettings,
) : ViewModel() {

    private val _state = MutableStateFlow(DebtFormState())
    val state: StateFlow<DebtFormState> = _state.asStateFlow()

    private val _saved = Channel<String>(Channel.BUFFERED)
    val savedEvents = _saved.receiveAsFlow()

    private val operationKey: String
        get() = saved.get<String>(KEY_FORM) ?: "UI:${UUID.randomUUID()}".also { saved[KEY_FORM] = it }

    fun start() {
        if (_state.value.loaded) return
        viewModelScope.launch {
            val db = graph.db
            val currencies = db.currencyDao().all()
            val default = currencies.firstOrNull { it.isDefault }?.code?.let(Currency::fromCode)
                ?: currencies.firstNotNullOfOrNull { Currency.fromCode(it.code) } ?: Currency.USD
            val today = graph.clock.today()
            _state.value = DebtFormState(
                loaded = true, currency = default, currencies = currencies.mapNotNull { Currency.fromCode(it.code) },
                incomeCategories = db.categoryDao().active("INCOME"), expenseCategories = db.categoryDao().active("EXPENSE"),
                date = today, today = today, reminders = reminderSettings.current().defaultOffsets,
            )
        }
    }

    /** "What happened?" (SCR-23); changing the answer resets what no longer applies. */
    fun setType(type: OriginationType) = _state.update {
        it.copy(type = type, categoryId = null, preExisting = it.preExisting && type.isCash,
            error = it.error.takeUnless { e -> e == DebtFormError.TYPE_REQUIRED })
    }

    fun setCounterparty(v: String) = _state.update { it.copy(counterparty = v, error = it.error.takeUnless { e -> e == DebtFormError.COUNTERPARTY }) }
    fun setAmount(v: String) = _state.update { it.copy(amountText = v, amountError = null, error = it.error.takeUnless { e -> e == DebtFormError.AMOUNT }) }
    fun setCurrency(c: Currency) = _state.update { it.copy(currency = c, amountError = null) }
    fun setCategory(id: String) = _state.update { it.copy(categoryId = id, error = it.error.takeUnless { e -> e == DebtFormError.CATEGORY_REQUIRED }) }
    fun setDate(d: LocalDate) = _state.update { it.copy(date = d, error = it.error.takeUnless { e -> e == DebtFormError.FUTURE_DATE }) }
    fun setDueDate(d: LocalDate?) = _state.update { it.copy(dueDate = d, error = it.error.takeUnless { e -> e == DebtFormError.DUE_TOO_FAR }) }
    fun setDescription(v: String) = _state.update { it.copy(description = v) }
    fun setPreExisting(on: Boolean) = _state.update { it.copy(preExisting = on && it.type?.isCash == true) }
    fun toggleReminder(days: Int) = _state.update { it.copy(reminders = if (days in it.reminders) it.reminders - days else it.reminders + days) }

    fun save() {
        val s = _state.value
        if (s.saving || !s.loaded) return
        val type = s.type ?: return fail(DebtFormError.TYPE_REQUIRED)
        if (s.counterparty.isBlank()) return fail(DebtFormError.COUNTERPARTY)
        val amount = when (val r = AmountParser.parse(s.amountText, s.currency)) {
            is Outcome.Err -> {
                _state.update { it.copy(amountError = (r.error as? DomainError.InvalidAmount)?.reason, error = DebtFormError.AMOUNT) }
                return
            }
            is Outcome.Ok -> r.value
        }
        if (type.needsCategory && s.categoryId == null) return fail(DebtFormError.CATEGORY_REQUIRED)
        val input = NewDebt(
            origination = type, counterparty = s.counterparty, original = amount, debtDate = s.date, dueDate = s.dueDate,
            description = s.description.trim().ifEmpty { null }, categoryId = s.categoryId.takeIf { type.needsCategory },
            preExisting = s.preExisting && type.isCash,
            reminderOffsets = if (s.dueDate != null) ReminderPlanner.maskOf(s.reminders) else 0,
        )
        _state.update { it.copy(saving = true, error = null) }
        viewModelScope.launch {
            when (val r = graph.ops.createDebt(operationKey, input)) {
                is Outcome.Ok -> {
                    _state.update { it.copy(saving = false) }
                    _saved.send(r.value.value)
                }
                is Outcome.Err -> _state.update { it.copy(saving = false, error = r.error.toFormError()) }
            }
        }
    }

    private fun fail(e: DebtFormError) = _state.update { it.copy(error = e) }

    private fun OpError.toFormError(): DebtFormError = when (this) {
        OpError.CurrencyNotEnabled -> DebtFormError.CURRENCY
        OpError.CategoryUnavailable -> DebtFormError.CATEGORY_REQUIRED
        is OpError.Rule -> when (error) {
            DomainError.FutureEffectiveDate -> DebtFormError.FUTURE_DATE
            DomainError.DueDateTooFar -> DebtFormError.DUE_TOO_FAR
            DomainError.CounterpartyRequired -> DebtFormError.COUNTERPARTY
            DomainError.CategoryRequired, DomainError.CategoryKindMismatch -> DebtFormError.CATEGORY_REQUIRED
            is DomainError.InvalidAmount -> DebtFormError.AMOUNT
            else -> DebtFormError.SAVE_FAILED
        }
        else -> DebtFormError.SAVE_FAILED
    }

    companion object {
        const val KEY_FORM = "debt_form_operation_key"
    }
}

// --- SCR-24 / SCR-25: details, pay / collect, apply an existing payment --------------------------

/** A movement that could be applied to this debt (SCR-25), with what is still unapplied. */
data class EligibleMovement(val movement: MovementWithState, val unapplied: Money, val fromCheck: Boolean)

/** A row of the payment history: the settlement and its movement. */
data class LinkedCheck(val link: DebtCheckLinkEntity, val check: CheckEntity)

data class DebtPayment(val settlement: DebtSettlementEntity, val movement: MovementWithState?)

enum class DebtMessage {
    OVERPAYMENT, CURRENCY, CLOSED, RECLASSIFY_NEEDED, INCOMPATIBLE, EXCEEDS_MOVEMENT, DIRECTION, ALREADY_LINKED,
    STALE, AMOUNT, FUTURE, REASON, FAILED,
}

data class DebtDetailState(
    val debt: DebtEntity? = null,
    val category: CategoryEntity? = null,
    val payments: List<DebtPayment> = emptyList(),
    val documentCount: Int = 0,
    val linkedChecks: List<LinkedCheck> = emptyList(),
    val eligible: List<EligibleMovement> = emptyList(),
    val today: LocalDate = LocalDate.now(),
    val message: DebtMessage? = null,
    /** The classification an apply needs (DR-28), shown for explicit confirmation. */
    val reclassifyTo: Classification? = null,
    val busy: Boolean = false,
)

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class DebtDetailViewModel @Inject constructor(private val graph: LedgerGraph) : ViewModel() {
    fun documents(id:String)=graph.db.documentDao().forTarget("DEBT",id)


    private val id = MutableStateFlow<String?>(null)
    private val extra = MutableStateFlow(Extra())

    private data class Extra(
        val eligible: List<EligibleMovement> = emptyList(),
        val message: DebtMessage? = null,
        val reclassifyTo: Classification? = null,
        val busy: Boolean = false,
    )

    /** DEBT_SETTLE:{form_instance_uuid} (02 §10): one key per opened sheet, so a double tap pays once. */
    private var settleKey: String = newSettleKey()

    val state: StateFlow<DebtDetailState> = combine(
        id.filterNotNull().flatMapLatest { graph.db.debtDao().observe(it) },
        id.filterNotNull().flatMapLatest { graph.db.debtDao().observeSettlements(it) },
        extra,
        combine(graph.db.checkDao().observeAll(), graph.db.checkDao().observeLinks()) { checks, links -> checks to links },
    ) { d, settlements, x, checkLinks ->
        DebtDetailState(
            debt = d,
            category = d?.categoryId?.let { graph.db.categoryDao().find(it) },
            payments = settlements.map { DebtPayment(it, graph.db.movementDao().find(it.movementId)) },
            documentCount = d?.let { graph.db.debtDao().documentIds(it.id).size } ?: 0,
            linkedChecks = checkLinks.second.filter { it.debtId == d?.id }.mapNotNull { l -> checkLinks.first.find { it.id == l.checkId }?.let { LinkedCheck(l, it) } },
            eligible = x.eligible, today = graph.clock.today(), message = x.message, reclassifyTo = x.reclassifyTo, busy = x.busy,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DebtDetailState())

    fun load(debtId: String) {
        id.value = debtId
    }

    fun dismissMessage() = extra.update { it.copy(message = null, reclassifyTo = null) }

    /** Opening the pay sheet starts a new form instance. */
    fun openSettle() {
        settleKey = newSettleKey()
        dismissMessage()
    }

    fun settle(amountText: String, date: LocalDate, note: String?, onDone: () -> Unit) = act { d ->
        val amount = parse(amountText, d) ?: return@act
        handle(graph.ops.settleDebt(settleKey, d.id, d.version, amount, date, note?.trim()?.ifEmpty { null }), onDone)
    }

    /**
     * SCR-25 apply mode: movements of the debt's currency and settlement direction that still have
     * an unapplied amount, are not reversed, and are not another record's money (DR-27). Check
     * payments come first (they are the usual case, AE-12/16).
     */
    fun loadEligible() {
        val d = state.value.debt ?: return
        viewModelScope.launch {
            val db = graph.db
            val direction = OriginationType.valueOf(d.originationType).direction.settlementDirection.name
            val applied = db.debtDao().appliedByMovement().associate { it.movementId to it.appliedMinor }
            val origins = db.debtDao().all().mapNotNull { it.originationMovementId }.toSet()
            val obligationPaid = db.obligationDao().observeActiveSettlements().first().map { it.movementId }.toSet()
            val onThisDebt = db.debtDao().settlements(d.id).filter { it.reversedAt == null }.map { it.movementId }.toSet()
            val currency = Currency.fromCode(d.currency) ?: return@launch
            val list = db.movementDao().all()
                .filter { !it.reversed && it.currency == d.currency && it.direction == direction }
                .filter { it.id !in origins && it.id !in obligationPaid && it.id !in onThisDebt }
                .mapNotNull { m ->
                    val left = m.amountMinor - (applied[m.id] ?: 0L)
                    if (left > 0) EligibleMovement(m, Money(left, currency), m.sourceType == "CHECK_PAYMENT") else null
                }
                .sortedWith(compareByDescending<EligibleMovement> { it.fromCheck }.thenByDescending { it.movement.effectiveDate })
            extra.update { it.copy(eligible = list, message = null, reclassifyTo = null) }
        }
    }

    /**
     * Applies [movementId]. Without [confirmed], an incompatible classification comes back as
     * [DebtDetailState.reclassifyTo] for the user to confirm (DR-28); nothing changes until then.
     */
    fun apply(movementId: String, amountText: String, confirmed: Boolean, onDone: () -> Unit) = act { d ->
        val amount = parse(amountText, d) ?: return@act
        handle(graph.ops.applyMovementToDebt("UI:${UUID.randomUUID()}", d.id, d.version, movementId, amount, confirmed), onDone)
    }

    fun closeManually(reason: String, onDone: () -> Unit) = act { d ->
        handle(graph.ops.closeDebtManually("UI:${UUID.randomUUID()}", d.id, d.version, reason), onDone)
    }

    private fun parse(text: String, d: DebtEntity): Money? {
        val currency = Currency.fromCode(d.currency) ?: return null
        return when (val r = AmountParser.parse(text, currency)) {
            is Outcome.Ok -> r.value
            is Outcome.Err -> null.also { extra.update { it.copy(message = DebtMessage.AMOUNT) } }
        }
    }

    private fun handle(r: Outcome<OpResult<String>, OpError>, onDone: () -> Unit) {
        when (r) {
            is Outcome.Ok -> {
                extra.update { it.copy(message = null, reclassifyTo = null, eligible = emptyList()) }
                onDone()
            }
            is Outcome.Err -> {
                val e = r.error
                val to = ((e as? OpError.Rule)?.error as? DomainError.ReclassificationRequired)?.to
                extra.update { it.copy(message = e.toMessage(), reclassifyTo = to) }
            }
        }
    }

    private fun act(block: suspend (DebtEntity) -> Unit) {
        val d = state.value.debt ?: return
        if (extra.value.busy) return
        extra.update { it.copy(busy = true) }
        viewModelScope.launch {
            try {
                block(graph.db.debtDao().find(d.id) ?: d) // current version
            } finally {
                extra.update { it.copy(busy = false) }
            }
        }
    }

    private fun OpError.toMessage(): DebtMessage = when (this) {
        OpError.StaleVersion -> DebtMessage.STALE
        is OpError.Rule -> when (error) {
            DomainError.Overpayment -> DebtMessage.OVERPAYMENT
            is DomainError.CurrencyMismatch -> DebtMessage.CURRENCY
            DomainError.DebtClosed -> DebtMessage.CLOSED
            is DomainError.ReclassificationRequired -> DebtMessage.RECLASSIFY_NEEDED
            is DomainError.IncompatibleClassification -> DebtMessage.INCOMPATIBLE
            DomainError.ExceedsMovementAmount -> DebtMessage.EXCEEDS_MOVEMENT
            DomainError.DirectionMismatch -> DebtMessage.DIRECTION
            DomainError.InconsistentLink -> DebtMessage.ALREADY_LINKED
            is DomainError.InvalidAmount -> DebtMessage.AMOUNT
            DomainError.FutureEffectiveDate -> DebtMessage.FUTURE
            DomainError.ReasonRequired -> DebtMessage.REASON
            else -> DebtMessage.FAILED
        }
        else -> DebtMessage.FAILED
    }

    private fun newSettleKey() = "DEBT_SETTLE:${UUID.randomUUID()}"
}
