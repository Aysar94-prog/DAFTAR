package app.daftar.feature.debts

import app.daftar.designsystem.AccessibleSheetDragHandle

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.daftar.R
import app.daftar.data.db.DebtEntity
import app.daftar.designsystem.DaftarCard
import app.daftar.designsystem.EmptyState
import app.daftar.designsystem.PrimaryBottomButton
import app.daftar.domain.debt.DebtDirection
import app.daftar.domain.debt.DebtStatus
import app.daftar.domain.debt.OriginationType
import app.daftar.domain.money.Currency
import app.daftar.domain.money.Money
import app.daftar.domain.movement.Classification
import app.daftar.domain.reminder.ReminderPlanner
import app.daftar.feature.obligations.DatePick
import app.daftar.ui.ViewSwitch
import app.daftar.ui.amountErrorText
import app.daftar.ui.categoryName
import app.daftar.ui.classificationLabel
import app.daftar.ui.formatMoney
import java.time.LocalDate

private fun DebtEntity.money(minor: Long) = Money(minor, Currency.fromCode(currency) ?: Currency.USD)

fun OriginationType.label(): Int = when (this) {
    OriginationType.CASH_LENT -> R.string.debt_type_cash_lent
    OriginationType.CASH_BORROWED -> R.string.debt_type_cash_borrowed
    OriginationType.CREDIT_SALE -> R.string.debt_type_credit_sale
    OriginationType.CREDIT_PURCHASE -> R.string.debt_type_credit_purchase
}

fun debtStatusLabel(status: String): Int = when (status) {
    DebtStatus.PARTIALLY_PAID.name -> R.string.debt_status_partial
    DebtStatus.CLOSED.name -> R.string.debt_status_closed
    DebtStatus.CLOSED_MANUALLY.name -> R.string.debt_status_closed_manual
    else -> R.string.debt_status_active
}

private fun DebtStatusFilter.label(): Int = when (this) {
    DebtStatusFilter.ALL -> R.string.filter_all
    DebtStatusFilter.ACTIVE -> R.string.debt_status_active
    DebtStatusFilter.PARTIALLY_PAID -> R.string.debt_status_partial
    DebtStatusFilter.CLOSED -> R.string.debt_status_closed
}

/** SCR-22: "Owed to me | I owe", open totals per currency, rows with remaining-of-original progress. */
@Composable
fun DebtsScreen(viewModel: DebtsViewModel, onOpen: (String) -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize().testTag("screen_DEBTS")) {
        Text(stringResource(R.string.tab_debts), style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).semantics { heading() })
        ViewSwitch(DebtDirection.entries, state.side, { if (it == DebtDirection.RECEIVABLE) R.string.debts_receivable else R.string.debts_payable },
            viewModel::setSide)
        if (state.totals.isNotEmpty()) {
            Text(stringResource(R.string.debts_total_open, state.totals.joinToString(" · ") { formatMoney(it) }),
                style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 16.dp).testTag("debts_total"))
        }
        FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            DebtStatusFilter.entries.forEach { f ->
                FilterChip(selected = state.filter == f, onClick = { viewModel.setFilter(f) }, label = { Text(stringResource(f.label())) },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("debt_filter_${f.name}"))
            }
        }
        when {
            state.loading -> Unit
            state.debts.isEmpty() -> EmptyState(stringResource(R.string.debts_empty), null, null)
            else -> LazyColumn(Modifier.fillMaxSize().testTag("debts_list")) {
                items(state.debts, key = { it.id }) { d -> DebtRow(d, onOpen) }
            }
        }
    }
}

@Composable
private fun DebtRow(d: DebtEntity, onOpen: (String) -> Unit) {
    val type = stringResource(OriginationType.valueOf(d.originationType).label())
    val status = stringResource(debtStatusLabel(d.statusCached))
    val progressText = stringResource(R.string.debt_remaining_of, formatMoney(d.money(d.remainingCachedMinor)), formatMoney(d.money(d.originalAmountMinor)))
    val description = listOfNotNull(d.counterpartyName, type, progressText, status, d.dueDate).joinToString("، ")
    Column(
        Modifier.fillMaxWidth().clickable { onOpen(d.id) }.padding(horizontal = 16.dp, vertical = 10.dp)
            .clearAndSetSemantics { contentDescription = description; testTag = "debt_row_${d.id}"; onClick { onOpen(d.id); true } },
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(d.counterpartyName, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            Text(formatMoney(d.money(d.remainingCachedMinor)), style = MaterialTheme.typography.titleMedium)
        }
        Text(listOfNotNull(type, status, d.dueDate).joinToString(" · "), style = MaterialTheme.typography.labelMedium)
        val paid = if (d.originalAmountMinor == 0L) 0f else 1f - d.remainingCachedMinor.toFloat() / d.originalAmountMinor
        LinearProgressIndicator(progress = { paid }, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
    }
}

/** SCR-23: "What happened?" first, then the fields, with the exact impact before saving. */
@Composable
fun DebtFormScreen(viewModel: DebtFormViewModel, onSaved: (String) -> Unit, onClose: () -> Unit) {
    LaunchedEffect(Unit) { viewModel.start() }
    LaunchedEffect(Unit) { viewModel.savedEvents.collect(onSaved) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    var pickDate by rememberSaveable { mutableStateOf(false) }
    var pickDue by rememberSaveable { mutableStateOf(false) }
    Surface(Modifier.fillMaxSize().testTag(if (state.loaded) "screen_debt_form" else "screen_debt_form_loading")) {
        if (!state.loaded) {
            app.daftar.designsystem.LoadingSkeleton(stringResource(R.string.loading_data),
                modifier = Modifier.padding(16.dp).testTag("debt_form_loading"))
            return@Surface
        }
        Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
            TextButton(onClick = onClose, modifier = Modifier.padding(8.dp)) { Text(stringResource(R.string.action_close)) }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.debt_what_happened), style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
                Column(Modifier.selectableGroup()) {
                    OriginationType.entries.forEach { t ->
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(selected = state.type == t, role = Role.RadioButton) { viewModel.setType(t) }
                                .padding(vertical = 4.dp).testTag("debt_type_${t.name}"),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = state.type == t, onClick = null)
                            Text(stringResource(t.question()), modifier = Modifier.padding(start = 8.dp))
                        }
                    }
                }
                val type = state.type
                if (type != null) {
                    OutlinedTextField(state.counterparty, viewModel::setCounterparty, singleLine = true,
                        label = { Text(stringResource(R.string.debt_counterparty)) }, isError = state.error == DebtFormError.COUNTERPARTY,
                        modifier = Modifier.fillMaxWidth().testTag("debt_counterparty"))
                    OutlinedTextField(state.amountText, viewModel::setAmount, singleLine = true,
                        label = { Text(stringResource(R.string.form_amount_label, state.currency.code)) },
                        isError = state.amountError != null, supportingText = { state.amountError?.let { Text(amountErrorText(it)) } },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.fillMaxWidth().testTag("debt_amount"))
                    if (state.currencies.size > 1) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        state.currencies.forEach { c -> FilterChip(selected = state.currency == c, onClick = { viewModel.setCurrency(c) }, label = { Text(c.code) }) }
                    }
                    if (type.needsCategory) {
                        Text(stringResource(R.string.form_category), style = MaterialTheme.typography.titleMedium)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            state.categories.forEach { c ->
                                FilterChip(selected = state.categoryId == c.id, onClick = { viewModel.setCategory(c.id) },
                                    label = { Text(categoryName(c)) }, modifier = Modifier.testTag("debt_category_${c.id}"))
                            }
                        }
                    }
                    AssistChip(onClick = { pickDate = true }, label = { Text(stringResource(R.string.debt_date, state.date.toString())) },
                        modifier = Modifier.testTag("debt_date"))
                    if (type.isCash) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(stringResource(R.string.debt_pre_existing))
                                Text(stringResource(R.string.debt_pre_existing_help), style = MaterialTheme.typography.bodySmall)
                            }
                            Switch(checked = state.preExisting, onCheckedChange = viewModel::setPreExisting, modifier = Modifier.testTag("debt_pre_existing"))
                        }
                    }
                    Text(stringResource(R.string.debt_due_optional), style = MaterialTheme.typography.titleMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = state.dueDate == null, onClick = { viewModel.setDueDate(null) }, label = { Text(stringResource(R.string.debt_no_due)) })
                        AssistChip(onClick = { pickDue = true }, label = { Text(state.dueDate?.toString() ?: stringResource(R.string.obligation_due_date)) },
                            modifier = Modifier.testTag("debt_due"))
                    }
                    if (state.dueDate != null) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ReminderPlanner.ALLOWED_OFFSETS.forEach { d ->
                            FilterChip(selected = d in state.reminders, onClick = { viewModel.toggleReminder(d) },
                                label = { Text(stringResource(R.string.reminder_days_before, d)) })
                        }
                    }
                    OutlinedTextField(state.description, viewModel::setDescription, label = { Text(stringResource(R.string.debt_description)) },
                        modifier = Modifier.fillMaxWidth())
                    ImpactText(state)
                }
                FormError(state.error)
            }
            PrimaryBottomButton(text = stringResource(R.string.action_save), onClick = viewModel::save,
                enabled = state.loaded && !state.saving, modifier = Modifier.testTag("debt_save"))
        }
    }
    if (pickDate) DatePick(state.date, onPicked = viewModel::setDate, onDismiss = { pickDate = false })
    if (pickDue) DatePick(state.dueDate ?: state.today.plusMonths(1), onPicked = { viewModel.setDueDate(it) }, onDismiss = { pickDue = false })
}

private fun OriginationType.question(): Int = when (this) {
    OriginationType.CASH_LENT -> R.string.debt_q_lent
    OriginationType.CASH_BORROWED -> R.string.debt_q_borrowed
    OriginationType.CREDIT_SALE -> R.string.debt_q_sale
    OriginationType.CREDIT_PURCHASE -> R.string.debt_q_purchase
}

/** SCR-23 impact text, from [debtImpact] — the same table the operation uses. */
@Composable
private fun ImpactText(state: DebtFormState) {
    val impact = state.impact ?: return
    val amount = (app.daftar.domain.money.AmountParser.parse(state.amountText, state.currency) as? app.daftar.domain.Outcome.Ok)?.value
    val amountText = amount?.let { formatMoney(it) } ?: state.currency.code
    val text = when (impact) {
        DebtImpact.OUT_AS_PRINCIPAL -> stringResource(R.string.debt_impact_out, amountText)
        DebtImpact.IN_AS_PRINCIPAL -> stringResource(R.string.debt_impact_in, amountText)
        DebtImpact.NONE_PRE_EXISTING -> stringResource(R.string.debt_impact_pre)
        DebtImpact.NONE_EXPENSE_LATER -> stringResource(R.string.debt_impact_expense)
        DebtImpact.NONE_INCOME_LATER -> stringResource(R.string.debt_impact_income)
    }
    DaftarCard(modifier = Modifier.testTag("debt_impact_${impact.name}")) { Text(text, style = MaterialTheme.typography.bodyLarge) }
}

@Composable
private fun FormError(error: DebtFormError?) {
    val res = when (error) {
        DebtFormError.TYPE_REQUIRED -> R.string.debt_err_type
        DebtFormError.COUNTERPARTY -> R.string.debt_err_counterparty
        DebtFormError.CATEGORY_REQUIRED -> R.string.form_err_category
        DebtFormError.FUTURE_DATE -> R.string.debt_err_future
        DebtFormError.DUE_TOO_FAR -> R.string.obligation_err_date_far
        DebtFormError.CURRENCY -> R.string.form_err_currency
        DebtFormError.SAVE_FAILED -> R.string.form_err_save
        DebtFormError.AMOUNT, null -> null
    }
    Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
        res?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("debt_form_error")) }
    }
}

/** SCR-24: remaining in large type, payment history, linked checks (from M04-P03), actions. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DebtDetailScreen(viewModel: DebtDetailViewModel, debtId: String, onOpenMovement: (String) -> Unit, onBack: () -> Unit,
    onOpenCheck: (String) -> Unit = {}, onLinkCheck: () -> Unit = {}, applyFromCheck: Boolean = false, onDocument:(String)->Unit = {}) {
    val documents by androidx.compose.runtime.remember(debtId){viewModel.documents(debtId)}.collectAsStateWithLifecycle(emptyList())
    LaunchedEffect(debtId) { viewModel.load(debtId) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    var settleSheet by rememberSaveable { mutableStateOf(false) }
    var applySheet by rememberSaveable { mutableStateOf(false) }
    var closeDialog by rememberSaveable { mutableStateOf(false) }
    val d = state.debt
    LaunchedEffect(d?.id, applyFromCheck) { if (d != null && applyFromCheck) { viewModel.loadEligible(); applySheet = true } }
    Surface(Modifier.fillMaxSize().testTag("screen_debt_detail")) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            app.daftar.feature.documents.RecordDocumentLinks(documents,onDocument)
            TextButton(onClick = onBack, modifier = Modifier.testTag("debt_detail_back")) { Text(stringResource(R.string.action_back)) }
            if (d == null) return@Column
            val type = OriginationType.valueOf(d.originationType)
            Text(d.counterpartyName, style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
            Text(stringResource(R.string.debt_remaining), style = MaterialTheme.typography.labelLarge)
            Text(formatMoney(d.money(d.remainingCachedMinor)), style = MaterialTheme.typography.displaySmall, modifier = Modifier.testTag("debt_detail_remaining"))
            DaftarCard {
                Text(stringResource(R.string.debt_original, formatMoney(d.money(d.originalAmountMinor))))
                Text(stringResource(R.string.debt_status_line, stringResource(debtStatusLabel(d.statusCached))), modifier = Modifier.testTag("debt_detail_status"))
                Text(stringResource(R.string.debt_type_line, stringResource(type.label())))
                state.category?.let { Text(stringResource(R.string.detail_category, categoryName(it))) }
                Text(stringResource(R.string.debt_date, d.debtDate))
                d.dueDate?.let { Text(stringResource(R.string.debt_due_line, it)) }
                d.description?.let { Text(stringResource(R.string.detail_note, it)) }
                d.manualCloseReason?.let { Text(stringResource(R.string.debt_manual_reason, it)) }
                Text(stringResource(R.string.detail_documents, state.documentCount))
            }
            Text(stringResource(R.string.debt_payments), style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
            if (state.payments.isEmpty()) Text(stringResource(R.string.debt_no_payments))
            state.payments.forEach { p ->
                val m = p.movement
                val source = stringResource(if (m?.sourceType == "CHECK_PAYMENT") R.string.debt_source_check else R.string.debt_source_payment)
                val reversed = p.settlement.reversedAt != null
                Row(
                    Modifier.fillMaxWidth().clickable(enabled = m != null) { m?.let { onOpenMovement(it.id) } }.padding(vertical = 6.dp)
                        .testTag("debt_payment_${p.settlement.id}"),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(listOfNotNull(m?.effectiveDate, source).joinToString(" · "))
                        if (reversed) Text(stringResource(R.string.debt_payment_reversed), color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.labelMedium)
                    }
                    Text(formatMoney(d.money(p.settlement.amountMinor)))
                }
            }
            Text(stringResource(R.string.debt_linked_checks), style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
            if (state.linkedChecks.isEmpty()) Text(stringResource(R.string.debt_no_linked_checks), modifier = Modifier.testTag("debt_linked_checks_empty"))
            state.linkedChecks.forEach { linked ->
                TextButton(onClick = { onOpenCheck(linked.check.id) }, modifier = Modifier.testTag("debt_check_${linked.check.id}")) {
                    Text(linked.check.checkNumber ?: stringResource(R.string.check_unnumbered))
                }
                if (linked.link.linkType == "COVERS") {
                    val c = linked.check
                    val overlap = minOf(linked.link.overlapAmountMinor ?: 0, d.remainingCachedMinor,
                        if (c.status in listOf("UPCOMING", "POSTPONED")) c.amountMinor ?: 0 else 0)
                    Text(stringResource(R.string.check_cover_line, formatMoney(d.money(overlap))))
                } else Text(stringResource(R.string.check_context))
            }
            TextButton(onClick = onLinkCheck, modifier = Modifier.testTag("debt_link_check")) { Text(stringResource(R.string.check_link_from_debt)) }
            MessageText(state)
            val open = d.statusCached == DebtStatus.ACTIVE.name || d.statusCached == DebtStatus.PARTIALLY_PAID.name
            if (open) {
                PrimaryBottomButton(
                    text = stringResource(if (type.direction == DebtDirection.RECEIVABLE) R.string.debt_settle_receivable else R.string.debt_settle_payable),
                    onClick = { viewModel.openSettle(); settleSheet = true }, enabled = !state.busy, modifier = Modifier.testTag("debt_settle"),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { viewModel.loadEligible(); applySheet = true }, modifier = Modifier.testTag("debt_apply")) {
                        Text(stringResource(R.string.debt_apply))
                    }
                    OutlinedButton(onClick = { closeDialog = true }, modifier = Modifier.testTag("debt_close")) { Text(stringResource(R.string.debt_close_manual)) }
                }
            }
        }
    }
    if (settleSheet && d != null) {
        ModalBottomSheet(dragHandle = { AccessibleSheetDragHandle() }, onDismissRequest = { settleSheet = false; viewModel.dismissMessage() }) {
            SettleSheet(d, state, onConfirm = { amount, date, note -> viewModel.settle(amount, date, note) { settleSheet = false } })
        }
    }
    if (applySheet && d != null) {
        ModalBottomSheet(dragHandle = { AccessibleSheetDragHandle() }, onDismissRequest = { applySheet = false; viewModel.dismissMessage() }) {
            ApplySheet(d, state, onApply = { mid, amount, confirmed -> viewModel.apply(mid, amount, confirmed) { applySheet = false } })
        }
    }
    if (closeDialog) {
        var reason by rememberSaveable { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { closeDialog = false },
            title = { Text(stringResource(R.string.debt_close_manual)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.debt_close_body))
                    OutlinedTextField(reason, { reason = it }, label = { Text(stringResource(R.string.debt_close_reason)) },
                        modifier = Modifier.fillMaxWidth().testTag("debt_close_reason"))
                }
            },
            confirmButton = {
                TextButton(onClick = { viewModel.closeManually(reason) { closeDialog = false } }, modifier = Modifier.testTag("debt_close_confirm")) {
                    Text(stringResource(R.string.action_ok))
                }
            },
            dismissButton = { TextButton(onClick = { closeDialog = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

/** SCR-25 new payment: amount ≤ remaining with a "full remaining" shortcut, date ≤ today, the exact impact. */
@Composable
private fun SettleSheet(d: DebtEntity, state: DebtDetailState, onConfirm: (String, LocalDate, String?) -> Unit) {
    val type = OriginationType.valueOf(d.originationType)
    val remaining = d.money(d.remainingCachedMinor)
    var amount by rememberSaveable { mutableStateOf("") }
    var date by rememberSaveable { mutableStateOf(state.today.toString()) }
    var note by rememberSaveable { mutableStateOf("") }
    var pickDate by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp).testTag("debt_settle_sheet"),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(if (type.direction == DebtDirection.RECEIVABLE) R.string.debt_settle_receivable else R.string.debt_settle_payable),
            style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
        OutlinedTextField(amount, { amount = it }, singleLine = true, label = { Text(stringResource(R.string.form_amount_label, d.currency)) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.fillMaxWidth().testTag("debt_settle_amount"))
        AssistChip(onClick = { amount = remaining.toMajor().toPlainString() }, label = { Text(stringResource(R.string.debt_full_remaining) + " · " + formatMoney(remaining)) },
            modifier = Modifier.testTag("debt_full_remaining"))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = date == state.today.toString(), onClick = { date = state.today.toString() }, label = { Text(stringResource(R.string.date_today)) })
            FilterChip(selected = date == state.today.minusDays(1).toString(), onClick = { date = state.today.minusDays(1).toString() },
                label = { Text(stringResource(R.string.date_yesterday)) })
            AssistChip(onClick = { pickDate = true }, label = { Text(date) })
        }
        OutlinedTextField(note, { note = it }, label = { Text(stringResource(R.string.form_note)) }, modifier = Modifier.fillMaxWidth())
        Text(stringResource(settleImpact(type.settlement)), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.testTag("debt_settle_impact"))
        if (type.isCash) Text(stringResource(R.string.debt_help_interest), style = MaterialTheme.typography.bodySmall)
        MessageText(state)
        PrimaryBottomButton(text = stringResource(R.string.debt_settle_confirm), enabled = !state.busy,
            onClick = { onConfirm(amount, LocalDate.parse(date), note) }, modifier = Modifier.testTag("debt_settle_confirm"))
    }
    if (pickDate) DatePick(LocalDate.parse(date), onPicked = { date = it.toString() }, onDismiss = { pickDate = false })
}

fun settleImpact(c: Classification): Int = when (c) {
    Classification.PRINCIPAL_OUT -> R.string.settle_impact_principal_out
    Classification.PRINCIPAL_IN -> R.string.settle_impact_principal_in
    Classification.EXPENSE -> R.string.settle_impact_expense
    else -> R.string.settle_impact_income
}

/** SCR-25 apply mode: choose an eligible payment, the amount, and confirm any reclassification (DR-28). */
@Composable
private fun ApplySheet(d: DebtEntity, state: DebtDetailState, onApply: (String, String, Boolean) -> Unit) {
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var amount by rememberSaveable { mutableStateOf("") }
    var confirmed by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp).testTag("debt_apply_sheet"),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(stringResource(R.string.debt_apply), style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
        Text(stringResource(R.string.debt_apply_explain), style = MaterialTheme.typography.bodyMedium)
        Text(stringResource(R.string.debt_apply_pick), style = MaterialTheme.typography.titleSmall)
        if (state.eligible.isEmpty()) Text(stringResource(R.string.debt_apply_none), modifier = Modifier.testTag("debt_apply_none"))
        state.eligible.forEach { e ->
            val m = e.movement
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(selected = selected == m.id, role = Role.RadioButton) {
                    selected = m.id
                    confirmed = false
                    val remaining = d.money(d.remainingCachedMinor)
                    amount = minOf(e.unapplied.minor, remaining.minor).let { Money(it, e.unapplied.currency) }.toMajor().toPlainString()
                }.padding(vertical = 4.dp).testTag("debt_eligible_${m.id}"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = selected == m.id, onClick = null)
                Column(Modifier.weight(1f).padding(start = 8.dp)) {
                    Text(listOfNotNull(m.effectiveDate, if (e.fromCheck) stringResource(R.string.debt_source_check) else null,
                        stringResource(classificationLabel(Classification.valueOf(m.classification)))).joinToString(" · "))
                    Text(stringResource(R.string.debt_apply_unapplied, formatMoney(e.unapplied)), style = MaterialTheme.typography.labelMedium)
                }
                Text(formatMoney(d.money(m.amountMinor)))
            }
        }
        if (selected != null) {
            OutlinedTextField(amount, { amount = it }, singleLine = true, label = { Text(stringResource(R.string.form_amount_label, d.currency)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.fillMaxWidth().testTag("debt_apply_amount"))
        }
        state.reclassifyTo?.let { to ->
            DaftarCard(modifier = Modifier.testTag("debt_apply_reclassify")) {
                Text(stringResource(R.string.debt_apply_reclassify, stringResource(classificationLabel(to))), style = MaterialTheme.typography.bodyLarge)
                Row(Modifier.heightIn(min = 48.dp).selectable(selected = confirmed, role = Role.Checkbox) { confirmed = !confirmed }.testTag("debt_apply_confirm_reclassify"),
                    verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = confirmed, onCheckedChange = null)
                    Text(stringResource(R.string.debt_apply_confirm_reclassify))
                }
            }
        }
        // A needed reclassification is explained by the card above, not as an error.
        if (state.message != DebtMessage.RECLASSIFY_NEEDED) MessageText(state)
        PrimaryBottomButton(text = stringResource(R.string.debt_apply_confirm), enabled = selected != null && !state.busy,
            onClick = { selected?.let { onApply(it, amount, confirmed) } }, modifier = Modifier.testTag("debt_apply_confirm"))
    }
}

@Composable
private fun MessageText(state: DebtDetailState) {
    val res = when (state.message) {
        DebtMessage.OVERPAYMENT -> R.string.debt_msg_overpayment
        DebtMessage.CURRENCY -> R.string.debt_msg_currency
        DebtMessage.CLOSED -> R.string.debt_msg_closed
        DebtMessage.RECLASSIFY_NEEDED -> R.string.debt_msg_reclassify
        DebtMessage.INCOMPATIBLE -> R.string.debt_msg_incompatible
        DebtMessage.EXCEEDS_MOVEMENT -> R.string.debt_msg_exceeds
        DebtMessage.DIRECTION -> R.string.debt_msg_direction
        DebtMessage.ALREADY_LINKED -> R.string.debt_msg_linked
        DebtMessage.STALE -> R.string.form_err_stale
        DebtMessage.AMOUNT -> R.string.amount_err_nan
        DebtMessage.FUTURE -> R.string.obligation_err_pay_future
        DebtMessage.REASON -> R.string.debt_msg_reason
        DebtMessage.FAILED -> R.string.detail_error
        null -> null
    }
    Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
        res?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("debt_message")) }
    }
}
