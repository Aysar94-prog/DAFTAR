package app.daftar.feature.transactions

import android.net.Uri
import android.content.Context
import android.content.res.Configuration
import android.view.accessibility.AccessibilityManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.daftar.R
import app.daftar.attachment.CaptureTarget
import app.daftar.attachment.ContentSource
import app.daftar.data.attachment.ImportSource
import app.daftar.designsystem.PrimaryBottomButton
import app.daftar.domain.movement.Direction
import app.daftar.domain.schedule.IncomeFrequency
import app.daftar.ui.amountErrorText
import app.daftar.ui.categoryName
import java.time.Instant
import java.time.ZoneOffset

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MovementFormScreen(
    viewModel: MovementFormViewModel,
    direction: Direction,
    editingId: String?,
    onSaved: (FormEvent.Saved) -> Unit,
    onClose: () -> Unit,
    focusRequest: Int = 0,
) {
    LaunchedEffect(Unit) { viewModel.start(direction, editingId) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val accessibility = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
    val showSoftwareKeyboard = !accessibility.isTouchExplorationEnabled && configuration.keyboard == Configuration.KEYBOARD_NOKEYS
    val amountFocus = remember { FocusRequester() }
    var showDatePicker by rememberSaveable { mutableStateOf(false) }
    var pendingCapture by remember { mutableStateOf<CaptureTarget?>(null) }
    LaunchedEffect(focusRequest) {
        if (focusRequest > 0) {
            viewModel.setDirection(direction)
            viewModel.requestAmountFocus()
        }
    }

    LaunchedEffect(Unit) { viewModel.events.collect { onSaved(it as FormEvent.Saved) } }
    LaunchedEffect(state.loaded) {
        if (state.loaded) viewModel.focusAmount.collect { runCatching { amountFocus.requestFocus() } }
    }

    fun importUri(uri: Uri?, source: ImportSource) {
        uri ?: return
        val src = ContentSource(context.contentResolver, uri)
        viewModel.importAttachment(src::open, src.declaredSize, src.declaredMediaType, source, kind = "RECEIPT")
    }
    val pickImage = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { importUri(it, ImportSource.PHOTO_PICKER) }
    val pickDocument = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { importUri(it, ImportSource.DOCUMENT_PICKER) }
    val takePicture = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val target = pendingCapture ?: return@rememberLauncherForActivityResult
        pendingCapture = null
        if (ok && target.file.length() > 0) {
            // The plaintext camera file is deleted as soon as its private copy is staged (07 §3);
            // start-up recovery removes anything left behind by a crash.
            viewModel.importAttachment({ target.file.inputStream() }, target.file.length(), "image/jpeg", ImportSource.CAMERA,
                kind = "RECEIPT", cleanup = { target.delete() })
        } else {
            target.delete()
        }
    }

    Surface(Modifier.fillMaxSize().testTag(if (state.loaded) "screen_movement_form" else "screen_movement_form_loading")) {
        if (!state.loaded) {
            app.daftar.designsystem.LoadingSkeleton(stringResource(R.string.loading_data),
                modifier = Modifier.padding(16.dp).testTag("movement_form_loading"))
            return@Surface
        }
        Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
            Row(Modifier.fillMaxWidth().padding(8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(onClick = onClose, modifier = Modifier.testTag("form_close")) { Text(stringResource(R.string.action_close)) }
                if (state.editingId == null) {
                    SingleChoiceSegmentedButtonRow {
                        listOf(Direction.OUT, Direction.IN).forEachIndexed { i, d ->
                            SegmentedButton(
                                selected = state.direction == d,
                                onClick = { viewModel.setDirection(d) },
                                shape = SegmentedButtonDefaults.itemShape(i, 2),
                                modifier = Modifier.testTag("direction_${d.name}"),
                            ) { Text(stringResource(if (d == Direction.OUT) R.string.class_expense else R.string.class_income)) }
                        }
                    }
                } else {
                    Text(stringResource(R.string.form_edit_title), style = MaterialTheme.typography.titleMedium)
                }
            }
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedTextField(
                    value = state.amountText,
                    onValueChange = viewModel::setAmount,
                    label = { Text(stringResource(R.string.form_amount_label, state.currency.code)) },
                    textStyle = MaterialTheme.typography.displaySmall.copy(fontWeight = FontWeight.SemiBold, fontSize = 34.sp),
                    isError = state.amountError != null,
                    supportingText = { state.amountError?.let { Text(amountErrorText(it)) } },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, showKeyboardOnFocus = showSoftwareKeyboard && state.editingId != null),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().focusRequester(amountFocus).testTag("amount_field"),
                )
                if (state.editingId == null && showSoftwareKeyboard) AmountNumpad(state.amountText, viewModel::setAmount)
                if (state.direction == Direction.IN && state.editingId == null) {
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Text(stringResource(R.string.form_schedule_income), modifier = Modifier.weight(1f))
                        androidx.compose.material3.Switch(state.scheduleIncome, viewModel::setScheduleIncome,
                            modifier = Modifier.testTag("income_schedule_switch"))
                    }
                    if (state.scheduleIncome) {
                        Text(stringResource(R.string.form_schedule_frequency), style = MaterialTheme.typography.titleSmall)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            IncomeFrequency.entries.forEach { frequency ->
                                FilterChip(state.incomeFrequency == frequency, { viewModel.setIncomeFrequency(frequency) },
                                    label = { Text(stringResource(when (frequency) {
                                        IncomeFrequency.WEEKLY -> R.string.salary_weekly
                                        IncomeFrequency.MONTHLY -> R.string.salary_monthly
                                        IncomeFrequency.YEARLY -> R.string.salary_yearly
                                    })) }, modifier = Modifier.testTag("income_schedule_${frequency.name}"))
                            }
                        }
                        TextButton(onClick = { showDatePicker = true }, modifier = Modifier.testTag("income_schedule_date")) {
                            Text(stringResource(R.string.form_schedule_first_date, state.nextIncomeDate.toString()))
                        }
                    }
                }
                if (state.currencies.size > 1) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        state.currencies.forEach { c ->
                            FilterChip(selected = state.currency == c, onClick = { viewModel.setCurrency(c) }, label = { Text(c.code) })
                        }
                    }
                }
                Text(stringResource(R.string.form_category), style = MaterialTheme.typography.titleMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    state.categories.forEach { c ->
                        FilterChip(
                            selected = state.categoryId == c.id,
                            onClick = { viewModel.setCategory(c.id) },
                            label = { Text(categoryName(c)) },
                            modifier = Modifier.testTag("category_${c.id}"),
                        )
                    }
                }
                Text(stringResource(R.string.form_date), style = MaterialTheme.typography.titleMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = state.date == state.today, onClick = { viewModel.setDate(state.today) },
                        label = { Text(stringResource(R.string.date_today)) })
                    FilterChip(selected = state.date == state.today.minusDays(1), onClick = { viewModel.setDate(state.today.minusDays(1)) },
                        label = { Text(stringResource(R.string.date_yesterday)) })
                    AssistChip(onClick = { showDatePicker = true }, label = { Text(state.date.toString()) }, modifier = Modifier.testTag("date_pick"))
                }
                OutlinedTextField(
                    value = state.note,
                    onValueChange = viewModel::setNote,
                    label = { Text(stringResource(R.string.form_note)) },
                    modifier = Modifier.fillMaxWidth().testTag("note_field"),
                )
                Text(stringResource(R.string.form_attachments, state.attachments.size), style = MaterialTheme.typography.titleMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AssistChip(onClick = {
                        viewModel.beforeExternalActivity()
                        pickImage.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    }, label = { Text(stringResource(R.string.attach_photo)) })
                    AssistChip(onClick = {
                        viewModel.beforeExternalActivity()
                        pickDocument.launch(arrayOf("application/pdf", "image/*"))
                    }, label = { Text(stringResource(R.string.attach_file)) })
                    AssistChip(onClick = {
                        val target = CaptureTarget.create(context)
                        pendingCapture = target
                        viewModel.beforeExternalActivity()
                        takePicture.launch(target.uri)
                    }, label = { Text(stringResource(R.string.attach_camera)) })
                }
                if (state.importing) Text(stringResource(R.string.attach_importing), style = MaterialTheme.typography.bodyMedium)
                state.attachments.filter { it.reusedExisting && state.editingId == null }.takeIf { it.isNotEmpty() }?.let {
                    Text(stringResource(R.string.attach_reused_existing), style = MaterialTheme.typography.bodyMedium)
                }
                FormMessages(state)
            }
            PrimaryBottomButton(
                text = stringResource(R.string.action_save),
                onClick = viewModel::save,
                enabled = !state.saving && !state.importing && state.loaded,
                modifier = Modifier.testTag("form_save"),
            )
        }
    }

    if (showDatePicker) {
        val picker = rememberDatePickerState(
            initialSelectedDateMillis = (if (state.direction == Direction.IN && state.scheduleIncome && state.editingId == null) state.nextIncomeDate else state.date)
                .atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli(),
        )
        DatePickerDialog(
            onDismissRequest = { showDatePicker = false },
            confirmButton = {
                TextButton(onClick = {
                    picker.selectedDateMillis?.let {
                        val selected = Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate()
                        if (state.direction == Direction.IN && state.scheduleIncome && state.editingId == null) viewModel.setNextIncomeDate(selected)
                        else viewModel.setDate(selected)
                    }
                    showDatePicker = false
                }) { Text(stringResource(R.string.action_ok)) }
            },
            dismissButton = { TextButton(onClick = { showDatePicker = false }) { Text(stringResource(R.string.action_cancel)) } },
        ) { DatePicker(state = picker) }
    }
}

@Composable
private fun FormMessages(state: MovementFormState) {
    val error = when (state.error) {
        FormError.CATEGORY_REQUIRED -> R.string.form_err_category
        FormError.FUTURE_DATE -> R.string.form_err_future
        FormError.SCHEDULE_DATE -> R.string.form_err_schedule_date
        FormError.CURRENCY -> R.string.form_err_currency
        FormError.STALE -> R.string.form_err_stale
        FormError.SAVE_FAILED -> R.string.form_err_save
        FormError.ATTACHMENT_FAILED -> R.string.form_err_attachment
        FormError.AMOUNT, null -> null
    }
    Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
        if (error != null) {
            Text(stringResource(error), color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("form_error"))
        }
        if (state.possibleDuplicate) {
            Text(stringResource(R.string.form_possible_duplicate), color = MaterialTheme.colorScheme.tertiary,
                modifier = Modifier.testTag("form_duplicate_hint"))
        }
    }
}



/** Big on-screen numpad for quick add: amount first, no system keyboard. Always left-to-right, Western digits. */
@Composable
private fun AmountNumpad(text: String, onChange: (String) -> Unit) {
    val keys = listOf(listOf("1", "2", "3"), listOf("4", "5", "6"), listOf("7", "8", "9"), listOf(".", "0", "⌫"))
    androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Ltr) {
        Column(Modifier.fillMaxWidth().testTag("amount_numpad"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            keys.forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { k ->
                        androidx.compose.material3.FilledTonalButton(
                            onClick = {
                                when (k) {
                                    "⌫" -> onChange(text.dropLast(1))
                                    "." -> if ('.' !in text) onChange(if (text.isEmpty()) "0." else "$text.")
                                    else -> onChange(text + k)
                                }
                            },
                            modifier = Modifier.weight(1f).heightIn(min = 60.dp).testTag("numpad_$k"),
                        ) { Text(k, fontSize = 26.sp, fontWeight = FontWeight.SemiBold) }
                    }
                }
            }
        }
    }
}
