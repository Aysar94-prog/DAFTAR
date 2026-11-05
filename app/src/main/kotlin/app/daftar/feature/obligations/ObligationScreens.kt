package app.daftar.feature.obligations

import app.daftar.designsystem.AccessibleSheetDragHandle

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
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
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.daftar.R
import app.daftar.designsystem.DaftarCard
import app.daftar.designsystem.PrimaryBottomButton
import app.daftar.domain.money.Currency
import app.daftar.domain.money.Money
import app.daftar.domain.obligation.ObligationStatus
import app.daftar.domain.obligation.ObligationType
import app.daftar.domain.obligation.SeriesFrequency
import app.daftar.ui.amountErrorText
import app.daftar.ui.categoryName
import app.daftar.ui.formatMoney
import app.daftar.ui.obligationStatusLabel
import app.daftar.ui.obligationTypeLabel
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ObligationFormScreen(viewModel: ObligationFormViewModel, onSaved: (ObligationFormEvent.Saved) -> Unit, onClose: () -> Unit) {
    LaunchedEffect(Unit) { viewModel.start() }
    LaunchedEffect(Unit) { viewModel.events.collect { onSaved(it as ObligationFormEvent.Saved) } }
    val state by viewModel.state.collectAsStateWithLifecycle()
    var pickDate by rememberSaveable { mutableStateOf(false) }

    Surface(Modifier.fillMaxSize().testTag(if (state.loaded) "screen_obligation_form" else "screen_obligation_form_loading")) {
        if (!state.loaded) {
            app.daftar.designsystem.LoadingSkeleton(stringResource(R.string.loading_data),
                modifier = Modifier.padding(16.dp).testTag("obligation_form_loading"))
            return@Surface
        }
        Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
            Row(Modifier.fillMaxWidth().padding(8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(onClick = onClose, modifier = Modifier.testTag("obl_form_close")) { Text(stringResource(R.string.action_close)) }
                SingleChoiceSegmentedButtonRow {
                    ObligationType.entries.forEachIndexed { i, t ->
                        SegmentedButton(selected = state.type == t, onClick = { viewModel.setType(t) },
                            shape = SegmentedButtonDefaults.itemShape(i, ObligationType.entries.size),
                            modifier = Modifier.testTag("obl_type_${t.name}")) { Text(stringResource(obligationTypeLabel(t.name))) }
                    }
                }
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(value = state.title, onValueChange = viewModel::setTitle, singleLine = true,
                    label = { Text(stringResource(R.string.obligation_title)) },
                    isError = state.error == ObligationFormError.TITLE_REQUIRED,
                    modifier = Modifier.fillMaxWidth().testTag("obl_title"))
                if (state.type == ObligationType.INSTALLMENT) LoanGuidance()
                if (state.type == ObligationType.INSTALLMENT || state.type == ObligationType.BILL) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(if (state.type == ObligationType.BILL) R.string.obligation_bill_schedule else R.string.obligation_series), modifier = Modifier.weight(1f))
                        Switch(checked = state.isSeries, onCheckedChange = viewModel::setSeries,
                            modifier = Modifier.testTag(if (state.type == ObligationType.BILL) "obl_bill_schedule_switch" else "obl_series_switch"))
                    }
                }
                if (state.isSeries && state.type == ObligationType.INSTALLMENT) {
                    SingleChoiceSegmentedButtonRow {
                        listOf(false, true).forEachIndexed { i, total ->
                            SegmentedButton(selected = state.amountIsTotal == total, onClick = { viewModel.setAmountIsTotal(total) },
                                shape = SegmentedButtonDefaults.itemShape(i, 2), modifier = Modifier.testTag("obl_amount_mode_${if (total) "total" else "each"}")) {
                                Text(stringResource(if (total) R.string.obligation_entered_total else R.string.obligation_entered_each))
                            }
                        }
                    }
                }
                OutlinedTextField(
                    value = state.amountText, onValueChange = viewModel::setAmount, singleLine = true,
                    label = { Text(stringResource(R.string.obligation_expected_amount, state.currency.code)) },
                    isError = state.amountError != null,
                    supportingText = { state.amountError?.let { Text(amountErrorText(it)) } },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth().testTag("obl_amount"),
                )
                if (state.currencies.size > 1) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    state.currencies.forEach { c -> FilterChip(selected = state.currency == c, onClick = { viewModel.setCurrency(c) }, label = { Text(c.code) }) }
                }
                if (state.isSeries) {
                    OutlinedTextField(value = state.countText, onValueChange = viewModel::setCount, singleLine = true,
                        label = { Text(stringResource(if (state.type == ObligationType.BILL) R.string.obligation_bill_count else R.string.obligation_count)) },
                        isError = state.error == ObligationFormError.COUNT,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth().testTag("obl_count"))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SeriesFrequency.entries.forEach { f ->
                            FilterChip(selected = state.frequency == f, onClick = { viewModel.setFrequency(f) },
                                label = { Text(stringResource(if (f == SeriesFrequency.MONTHLY) R.string.frequency_monthly else R.string.frequency_weekly)) })
                        }
                    }
                    state.preview?.let { p ->
                        Text(stringResource(if (state.type == ObligationType.BILL) R.string.obligation_bill_schedule_preview else R.string.obligation_series_preview,
                            p.count, formatMoney(p.first), formatMoney(p.last)),
                            style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("obl_series_preview"))
                    }
                }
                Text(stringResource(R.string.form_category), style = MaterialTheme.typography.titleMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    state.categories.forEach { c ->
                        FilterChip(selected = state.categoryId == c.id, onClick = { viewModel.setCategory(c.id) },
                            label = { Text(categoryName(c)) }, modifier = Modifier.testTag("obl_category_${c.id}"))
                    }
                }
                Text(stringResource(if (state.isSeries) {
                    if (state.type == ObligationType.BILL) R.string.obligation_bill_first_due else R.string.obligation_first_due
                } else R.string.obligation_due_date),
                    style = MaterialTheme.typography.titleMedium)
                AssistChip(onClick = { pickDate = true }, label = { Text(state.dueDate.toString()) }, modifier = Modifier.testTag("obl_due_pick"))
                if (state.dueDate.isBefore(state.today.minusYears(1))) {
                    Text(stringResource(R.string.obligation_old_date_warning), color = MaterialTheme.colorScheme.tertiary)
                }
                Text(stringResource(R.string.obligation_reminders), style = MaterialTheme.typography.titleMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    REMINDER_OFFSETS.forEach { d ->
                        FilterChip(selected = d in state.reminders, onClick = { viewModel.toggleReminder(d) },
                            label = { Text(stringResource(R.string.reminder_days_before, d)) }, modifier = Modifier.testTag("obl_reminder_$d"))
                    }
                }
                OutlinedTextField(value = state.note, onValueChange = viewModel::setNote, label = { Text(stringResource(R.string.form_note)) },
                    modifier = Modifier.fillMaxWidth().testTag("obl_note"))
                FormError(state.error)
            }
            PrimaryBottomButton(text = stringResource(R.string.action_save), onClick = viewModel::save,
                enabled = state.loaded && !state.saving, modifier = Modifier.testTag("obl_save"))
        }
    }

    if (pickDate) DatePick(state.dueDate, onPicked = viewModel::setDueDate, onDismiss = { pickDate = false })
}

/** 02 §9.3 / SCR-13: a cash-loan repayment belongs in debts so reports stay right (debts arrive in M04). */
@Composable
private fun LoanGuidance() {
    DaftarCard(modifier = Modifier.testTag("obl_loan_guidance")) {
        Text(stringResource(R.string.obligation_loan_guidance), style = MaterialTheme.typography.bodyMedium)
        OutlinedButton(onClick = {}, enabled = false) { Text(stringResource(R.string.obligation_loan_convert_soon)) }
    }
}

@Composable
private fun FormError(error: ObligationFormError?) {
    val res = when (error) {
        ObligationFormError.TITLE_REQUIRED -> R.string.obligation_err_title
        ObligationFormError.CATEGORY_REQUIRED -> R.string.form_err_category
        ObligationFormError.COUNT -> R.string.obligation_err_count
        ObligationFormError.DATE_TOO_FAR -> R.string.obligation_err_date_far
        ObligationFormError.CURRENCY -> R.string.form_err_currency
        ObligationFormError.SAVE_FAILED -> R.string.form_err_save
        ObligationFormError.AMOUNT, null -> null
    }
    Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
        res?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("obl_form_error")) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DatePick(initial: LocalDate, onPicked: (LocalDate) -> Unit, onDismiss: () -> Unit) {
    val picker = rememberDatePickerState(initialSelectedDateMillis = initial.atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli())
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(onClick = {
                picker.selectedDateMillis?.let { onPicked(Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate()) }
                onDismiss()
            }, modifier = Modifier.testTag("date_ok")) { Text(stringResource(R.string.action_ok)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    ) { DatePicker(state = picker) }
}

/** SCR-14 details; [openPay] opens the SCR-15 sheet right away (swipe from SCR-11). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ObligationDetailScreen(
    viewModel: ObligationDetailViewModel,
    obligationId: String,
    openPay: Boolean,
    onOpenMovement: (String) -> Unit,
    onBack: () -> Unit,
    onDocument:(String)->Unit = {},
) {
    LaunchedEffect(obligationId) { viewModel.load(obligationId) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val documents by androidx.compose.runtime.remember(obligationId){viewModel.documents(obligationId)}.collectAsStateWithLifecycle(emptyList())
    var paySheet by rememberSaveable { mutableStateOf(openPay) }
    var postponePicker by rememberSaveable { mutableStateOf(false) }
    var confirmCancel by rememberSaveable { mutableStateOf(false) }
    var confirmUndo by rememberSaveable { mutableStateOf(false) }
    val o = state.obligation

    Surface(Modifier.fillMaxSize().testTag("screen_obligation_detail")) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            app.daftar.feature.documents.RecordDocumentLinks(documents,onDocument)
            TextButton(onClick = onBack) { Text(stringResource(R.string.action_back)) }
            if (o == null) return@Column
            val expected = Money(o.expectedAmountMinor, Currency.fromCode(o.currency) ?: Currency.USD)
            Text(o.title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
            Text(formatMoney(expected), style = MaterialTheme.typography.displaySmall, modifier = Modifier.testTag("obl_detail_amount"))
            DaftarCard {
                Text(stringResource(R.string.obligation_detail_status, stringResource(obligationStatusLabel(o.status))),
                    modifier = Modifier.testTag("obl_detail_status"))
                Text(stringResource(R.string.detail_type, stringResource(obligationTypeLabel(o.type))))
                state.category?.let { Text(stringResource(R.string.detail_category, categoryName(it))) }
                Text(stringResource(R.string.obligation_detail_due, o.dueDate))
                if (o.dueDate != o.originalDueDate) Text(stringResource(R.string.obligation_detail_original_due, o.originalDueDate))
                val index = o.seriesIndex
                val total = state.seriesCount
                if (index != null && total != null) Text(stringResource(R.string.obligation_detail_series, index, total))
                val days = reminderDays(o.reminderOffsets)
                Text(if (days.isEmpty()) stringResource(R.string.obligation_detail_no_reminders)
                    else stringResource(R.string.obligation_detail_reminders, days.joinToString("، ")))
                o.note?.let { Text(stringResource(R.string.detail_note, it)) }
            }
            if (state.dueChanges.isNotEmpty()) {
                Text(stringResource(R.string.obligation_postpone_history), style = MaterialTheme.typography.titleMedium)
                state.dueChanges.forEach { c ->
                    Text(stringResource(R.string.obligation_postpone_entry, c.oldDate, c.newDate), modifier = Modifier.testTag("obl_due_change"))
                }
            }
            DetailMessageText(state.message)
            val open = o.status == ObligationStatus.PENDING.name || o.status == ObligationStatus.POSTPONED.name
            if (open) {
                PrimaryBottomButton(text = stringResource(R.string.obligation_pay), onClick = { paySheet = true },
                    enabled = !state.busy, modifier = Modifier.testTag("obl_pay"))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { postponePicker = true }, enabled = !state.busy, modifier = Modifier.testTag("obl_postpone")) {
                        Text(stringResource(R.string.obligation_postpone))
                    }
                    OutlinedButton(onClick = { confirmCancel = true }, enabled = !state.busy, modifier = Modifier.testTag("obl_cancel")) {
                        Text(stringResource(R.string.obligation_cancel))
                    }
                }
            }
            if (o.status == ObligationStatus.PAID.name) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    state.paymentMovementId?.let { mid ->
                        OutlinedButton(onClick = { onOpenMovement(mid) }, modifier = Modifier.testTag("obl_view_movement")) {
                            Text(stringResource(R.string.obligation_view_movement))
                        }
                    }
                    OutlinedButton(onClick = { confirmUndo = true }, enabled = !state.busy, modifier = Modifier.testTag("obl_undo")) {
                        Text(stringResource(R.string.obligation_undo_payment))
                    }
                }
            }
        }
    }

    if (paySheet && o != null) {
        ModalBottomSheet(dragHandle = { AccessibleSheetDragHandle() }, onDismissRequest = { paySheet = false }) {
            PaySheet(state, onPay = { amount, date, note -> viewModel.pay(amount, date, note) { paySheet = false } },
                onViewMovement = { mid -> paySheet = false; onOpenMovement(mid) })
        }
    }
    if (postponePicker && o != null) {
        DatePick(LocalDate.parse(o.dueDate).plusDays(7), onPicked = viewModel::postpone, onDismiss = { postponePicker = false })
    }
    if (confirmCancel) ConfirmDialog(R.string.obligation_cancel_title, R.string.obligation_cancel_body, "confirm_cancel_obligation",
        onConfirm = { confirmCancel = false; viewModel.cancel() }, onDismiss = { confirmCancel = false })
    if (confirmUndo) ConfirmDialog(R.string.obligation_undo_title, R.string.obligation_undo_body, "confirm_undo_payment",
        onConfirm = { confirmUndo = false; viewModel.undoPayment() }, onDismiss = { confirmUndo = false })
}

/** SCR-15: amount prefilled with the expected amount and editable; date today or earlier. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PaySheet(state: ObligationDetailState, onPay: (String, LocalDate, String?) -> Unit, onViewMovement: (String) -> Unit) {
    val o = state.obligation ?: return
    val expected = Money(o.expectedAmountMinor, Currency.fromCode(o.currency) ?: Currency.USD)
    var amount by rememberSaveable { mutableStateOf(expected.toMajor().toPlainString()) }
    var date by rememberSaveable { mutableStateOf(state.today.toString()) }
    var note by rememberSaveable { mutableStateOf("") }
    var pickDate by rememberSaveable { mutableStateOf(false) }
    val paidElsewhere = o.status == ObligationStatus.PAID.name || state.message == DetailMessage.ALREADY_PAID
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp).testTag("obl_pay_sheet"),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.obligation_pay_title, o.title), style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.semantics { heading() })
        if (paidElsewhere) {
            Text(stringResource(R.string.obligation_already_paid), color = MaterialTheme.colorScheme.tertiary, modifier = Modifier.testTag("obl_already_paid"))
            state.paymentMovementId?.let { mid -> OutlinedButton(onClick = { onViewMovement(mid) }) { Text(stringResource(R.string.obligation_view_movement)) } }
            return@Column
        }
        OutlinedTextField(value = amount, onValueChange = { amount = it }, singleLine = true,
            label = { Text(stringResource(R.string.form_amount_label, o.currency)) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            modifier = Modifier.fillMaxWidth().testTag("obl_pay_amount"))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = date == state.today.toString(), onClick = { date = state.today.toString() },
                label = { Text(stringResource(R.string.date_today)) })
            FilterChip(selected = date == state.today.minusDays(1).toString(), onClick = { date = state.today.minusDays(1).toString() },
                label = { Text(stringResource(R.string.date_yesterday)) })
            AssistChip(onClick = { pickDate = true }, label = { Text(date) })
        }
        state.category?.let { Text(stringResource(R.string.detail_category, categoryName(it))) }
        OutlinedTextField(value = note, onValueChange = { note = it }, label = { Text(stringResource(R.string.form_note)) },
            modifier = Modifier.fillMaxWidth())
        Text(stringResource(R.string.obligation_pay_note), style = MaterialTheme.typography.bodyMedium)
        DetailMessageText(state.message)
        PrimaryBottomButton(text = stringResource(R.string.obligation_pay_confirm), enabled = !state.busy,
            onClick = { onPay(amount, LocalDate.parse(date), note) }, modifier = Modifier.testTag("obl_pay_confirm"))
    }
    if (pickDate) DatePick(LocalDate.parse(date), onPicked = { date = it.toString() }, onDismiss = { pickDate = false })
}

@Composable
private fun DetailMessageText(message: DetailMessage?) {
    val res = when (message) {
        DetailMessage.ALREADY_PAID -> R.string.obligation_already_paid
        DetailMessage.STALE -> R.string.form_err_stale
        DetailMessage.INVALID -> R.string.obligation_err_invalid
        DetailMessage.PAY_AMOUNT -> R.string.amount_err_nan
        DetailMessage.PAY_FUTURE -> R.string.obligation_err_pay_future
        DetailMessage.SAME_DATE -> R.string.obligation_err_same_date
        DetailMessage.DATE_TOO_FAR -> R.string.obligation_err_date_far
        DetailMessage.FAILED -> R.string.detail_error
        null -> null
    }
    Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
        res?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("obl_message")) }
    }
}

@Composable
private fun ConfirmDialog(title: Int, body: Int, tag: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(title)) },
        text = { Text(stringResource(body)) },
        confirmButton = { TextButton(onClick = onConfirm, modifier = Modifier.testTag(tag)) { Text(stringResource(R.string.action_ok)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}
