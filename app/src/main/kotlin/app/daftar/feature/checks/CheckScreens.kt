package app.daftar.feature.checks

import app.daftar.designsystem.AccessibleSheetDragHandle
import androidx.compose.material3.rememberModalBottomSheetState

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import app.daftar.attachment.CaptureTarget
import app.daftar.attachment.ContentSource
import app.daftar.lock.AppLockController
import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import app.daftar.data.attachment.ImportSource
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.window.Dialog
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.daftar.R
import app.daftar.data.db.CheckEntity
import app.daftar.designsystem.*
import app.daftar.domain.check.*
import app.daftar.domain.money.*
import app.daftar.domain.reminder.ReminderPlanner
import app.daftar.feature.obligations.DatePick
import app.daftar.ui.categoryName
import app.daftar.ui.formatMoney
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

@HiltViewModel
class CheckExternalActivityViewModel @Inject constructor(private val lock: AppLockController) : ViewModel() {
    fun beforeExternalActivity() = lock.allowOneExternalActivity()
}

fun checkPurposeLabel(p: CheckPurpose): Int = when (p) {
    CheckPurpose.OTHER_PAYMENT -> R.string.check_other
    CheckPurpose.EXPENSE -> R.string.class_expense
    CheckPurpose.LOAN_PRINCIPAL_REPAYMENT -> R.string.check_principal
}
fun checkStatusLabel(s: String): Int = when (CheckStatus.valueOf(s)) {
    CheckStatus.DRAFT -> R.string.check_status_draft
    CheckStatus.UPCOMING -> R.string.check_status_upcoming
    CheckStatus.POSTPONED -> R.string.check_status_postponed
    CheckStatus.PAID -> R.string.check_status_paid
    CheckStatus.CANCELLED -> R.string.check_status_cancelled
    CheckStatus.RETURNED -> R.string.check_status_returned
}
@Composable
fun CheckMessageText(m: CheckMessage?) {
    if (m == null) return
    val res = when (m) {
        CheckMessage.AMOUNT -> R.string.check_msg_amount
        CheckMessage.CURRENCY -> R.string.check_msg_currency
        CheckMessage.DATE -> R.string.check_msg_date
        CheckMessage.CATEGORY -> R.string.check_msg_category
        CheckMessage.PURPOSE -> R.string.check_msg_purpose
        CheckMessage.FUTURE_ONLY -> R.string.check_msg_future
        CheckMessage.TOO_FAR -> R.string.check_msg_far
        CheckMessage.STALE -> R.string.check_msg_stale
        CheckMessage.FAILED -> R.string.check_msg_failed
        CheckMessage.LINKED -> R.string.check_msg_linked
        CheckMessage.OVERLAP -> R.string.check_msg_overlap
        CheckMessage.TRANSITION -> R.string.check_msg_transition
        CheckMessage.DUPLICATE -> R.string.check_duplicate_title
    }
    Text(stringResource(res), color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("check_error_$m").semantics { liveRegion = LiveRegionMode.Polite })
}
private fun CheckEntity.money(): Money? = amountMinor?.let { n -> currency?.let { Currency.fromCode(it)?.let { c -> Money(n, c) } } }

/** SCR-20 plus the confirmed list, reachable from Home (integration into Upcoming is M04-P07). */
@Composable
fun ChecksScreen(vm: ChecksViewModel, drafts: Boolean, onOpen: (CheckEntity) -> Unit, onAdd: () -> Unit, onBack: () -> Unit) {
    LaunchedEffect(drafts) { vm.showDrafts(drafts) }
    val s by vm.state.collectAsStateWithLifecycle()
    var deletion by remember { mutableStateOf<CheckEntity?>(null) }
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp).testTag("screen_checks")) {
        TextButton(onClick = onBack, modifier = Modifier.testTag("checks_back")) { Text(stringResource(R.string.action_back)) }
        Text(stringResource(R.string.checks_title), style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            FilterChip(selected = !s.drafts, onClick = { vm.showDrafts(false) }, label = { Text(stringResource(R.string.checks_records)) }, modifier = Modifier.heightIn(min = 48.dp).testTag("checks_records"))
            FilterChip(selected = s.drafts, onClick = { vm.showDrafts(true) }, label = { Text(stringResource(R.string.checks_drafts)) }, modifier = Modifier.heightIn(min = 48.dp).testTag("checks_drafts"))
        }
        CheckMessageText(s.message)
        if (!s.drafts) {
            val totals = s.checks.filter { it.amountMinor != null && it.currency != null }.groupBy { it.currency!! }
                .mapNotNull { (cur, rows) -> Currency.fromCode(cur)?.let { cc -> Money(rows.sumOf { it.amountMinor!! }, cc) } }
            if (totals.isNotEmpty()) DaftarCard(modifier = Modifier.fillMaxWidth().testTag("checks_total")) {
                Text(stringResource(R.string.checks_total_owed), style = MaterialTheme.typography.titleMedium)
                totals.forEach { Text(formatMoney(it), style = MaterialTheme.typography.headlineSmall) }
            }
        }
        LazyColumn(Modifier.weight(1f).testTag("checks_list"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!s.loading && s.checks.isEmpty()) item { EmptyState(stringResource(if (s.drafts) R.string.check_drafts_empty else R.string.checks_empty), null, null) }
            items(s.checks, key = { it.id }) { c ->
                Column {
                    val number = c.checkNumber ?: stringResource(R.string.check_unnumbered)
                    val amount = c.money()?.let { formatMoney(it) }.orEmpty()
                    val daysLeft = c.dueDate?.let { runCatching { ChronoUnit.DAYS.between(LocalDate.now(), LocalDate.parse(it)) }.getOrNull() }
                    val left = when {
                        s.drafts || daysLeft == null -> ""
                        daysLeft < 0L -> stringResource(R.string.check_overdue_days, -daysLeft)
                        daysLeft == 0L -> stringResource(R.string.check_due_today)
                        else -> stringResource(R.string.check_days_left, daysLeft)
                    }
                    val dueText = c.dueDate?.let { d -> runCatching { LocalDate.parse(d).format(java.time.format.DateTimeFormatter.ofPattern("d/M/yyyy", java.util.Locale.ENGLISH)) }.getOrDefault(d) }.orEmpty()
                    val description = listOfNotNull(number, amount, dueText, left.ifEmpty { null }).joinToString(" · ")
                    DaftarCard(modifier = Modifier.fillMaxWidth().clickable { onOpen(c) }.clearAndSetSemantics {
                        contentDescription = description; testTag = "check_row_${c.id}"; onClick { onOpen(c); true }
                    }) {
                        Text(amount, style = MaterialTheme.typography.titleLarge)
                        Text(listOf(dueText, left).filter { it.isNotEmpty() }.joinToString(" · "))
                        if (c.checkNumber != null) Text(number, style = MaterialTheme.typography.bodySmall)
                    }
                    if (s.drafts) {
                        TextButton(onClick = { onOpen(c) }, modifier = Modifier.testTag("check_edit_draft_${c.id}")) {
                            Text(stringResource(R.string.action_edit))
                        }
                        val missing = buildList {
                            if (c.amountMinor == null) add(stringResource(R.string.check_amount))
                            if (c.currency == null) add(stringResource(R.string.check_currency))
                            if (c.dueDate == null) add(stringResource(R.string.check_due))
                            if (c.purpose == "EXPENSE" && c.categoryId == null) add(stringResource(R.string.form_category))
                        }
                        if (missing.isNotEmpty()) Text(stringResource(R.string.check_missing, missing.joinToString("، ")))
                        val created = Instant.ofEpochMilli(c.createdAt).atZone(ZoneId.systemDefault()).toLocalDate()
                        Text(stringResource(R.string.check_age, ChronoUnit.DAYS.between(created, LocalDate.now()).coerceAtLeast(0)))
                        TextButton(onClick = { deletion = c }, enabled = !s.busy, modifier = Modifier.testTag("check_delete_${c.id}")) { Text(stringResource(R.string.check_delete_draft)) }
                    }
                }
            }
        }
        PrimaryBottomButton(stringResource(R.string.check_manual), onAdd, modifier = Modifier.testTag("check_add"))
    }
    deletion?.let { c -> AlertDialog(onDismissRequest = { deletion = null }, title = { Text(stringResource(R.string.check_delete_draft)) },
        text = { Text(stringResource(R.string.check_delete_body)) }, confirmButton = {
            TextButton(onClick = { vm.delete(c); deletion = null }, modifier = Modifier.testTag("check_delete_confirm")) { Text(stringResource(R.string.action_ok)) }
        }, dismissButton = { TextButton(onClick = { deletion = null }, modifier = Modifier.testTag("check_delete_cancel")) { Text(stringResource(R.string.action_cancel)) } }) }
}

@Composable
fun CheckFormScreen(vm: CheckFormViewModel, checkId: String?, onSaved: (CheckSaved) -> Unit, onExisting: (String) -> Unit, onClose: () -> Unit) {
    LaunchedEffect(checkId) { vm.start(checkId) }
    LaunchedEffect(vm) { vm.savedEvents.collect(onSaved) }
    val s by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val external: CheckExternalActivityViewModel = hiltViewModel()
    var pendingCapture by remember { mutableStateOf<CaptureTarget?>(null) }
    var zoomed by rememberSaveable { mutableStateOf(false) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        uri?.let { val src = ContentSource(context.contentResolver, it); vm.importImage(src::open, src.declaredSize, src.declaredMediaType, ImportSource.PHOTO_PICKER) }
    }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { success ->
        pendingCapture?.let { target ->
            if (success && target.file.length() > 0) vm.importImage({ target.file.inputStream() }, target.file.length(), "image/jpeg", ImportSource.CAMERA) { target.delete() }
            else target.delete()
        }; pendingCapture = null
    }
    var picker by rememberSaveable { mutableStateOf(false) }
    var deletion by rememberSaveable { mutableStateOf(false) }
    val focus = remember { listOf(CheckMessage.AMOUNT, CheckMessage.CURRENCY, CheckMessage.DATE, CheckMessage.CATEGORY).associateWith { FocusRequester() } }
    LaunchedEffect(s.focusRequest) { if (s.focusRequest > 0) focus[if (s.message in listOf(CheckMessage.FUTURE_ONLY, CheckMessage.TOO_FAR)) CheckMessage.DATE else s.message]?.requestFocus() }
    Surface(Modifier.fillMaxSize().testTag(if (s.loaded) "screen_check_form" else "screen_check_form_loading")) {
        if (!s.loaded) {
            app.daftar.designsystem.LoadingSkeleton(stringResource(R.string.loading_data),
                modifier = Modifier.padding(16.dp).testTag("check_form_loading"))
            return@Surface
        }
        Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
            TextButton(onClick = onClose, modifier = Modifier.testTag("check_form_close")) { Text(stringResource(R.string.action_close)) }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(when { s.repair -> R.string.check_repair; s.editing -> R.string.check_edit_details; else -> R.string.check_manual }),
                    style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
                if (s.checkId == null || s.editing) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    OutlinedButton(onClick = { external.beforeExternalActivity(); pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                        enabled = !s.importing && !s.busy && s.ocrStatus != "RUNNING", modifier = Modifier.testTag("check_pick_image")) {
                        Text(stringResource(if (s.editing && s.imageDocumentId != null) R.string.check_replace_image else R.string.attach_photo))
                    }
                    OutlinedButton(onClick = {
                        val target = CaptureTarget.create(context); pendingCapture = target; external.beforeExternalActivity(); camera.launch(target.uri)
                    }, enabled = !s.importing && !s.busy && s.ocrStatus != "RUNNING", modifier = Modifier.testTag("check_capture")) { Text(stringResource(R.string.attach_camera)) }
                }
                if (s.importing) Text(stringResource(R.string.attach_importing), modifier = Modifier.testTag("check_importing"))
                s.image?.let { bitmap ->
                    Image(bitmap.asImageBitmap(), stringResource(R.string.check_image), modifier = Modifier.fillMaxWidth().aspectRatio(bitmap.width.toFloat() / bitmap.height)
                        .clickable { zoomed = true }.testTag("check_image").drawWithContent {
                            drawContent()
                            val sx = size.width / bitmap.width; val sy = size.height / bitmap.height
                            s.ocrLines.forEach { line -> drawRect(Color.Blue.copy(alpha = 0.15f), Offset(line.left * sx, line.top * sy), Size(line.width * sx, line.height * sy)) }
                        })
                    if (!s.repair) {
                    Text(stringResource(R.string.check_ocr_latin))
                    Text(stringResource(R.string.check_ocr_amount_cap))
                    Text(stringResource(when (s.ocrStatus) {
                        "RUNNING" -> R.string.check_ocr_running
                        "READY" -> R.string.check_ocr_ready
                        "EMPTY" -> R.string.check_ocr_empty
                        else -> R.string.check_ocr_failed
                    }), modifier = Modifier.testTag("check_ocr_status"))
                    if (s.ocrStatus != "NONE") {
                        if (s.ocrStatus == "RUNNING") {
                            Text(stringResource(R.string.check_ocr_source_running), modifier = Modifier.testTag("check_ocr_source_running"))
                        } else if (s.ocrSourceKnown) {
                            val amountSource = when {
                                s.ocrRemoteAmountSuggested -> R.string.check_ocr_amount_from_remote
                                else -> R.string.check_ocr_amount_from_local
                            }
                            val dateSource = when {
                                s.ocrRemoteDateSuggested -> R.string.check_ocr_date_from_remote
                                else -> R.string.check_ocr_date_from_local
                            }
                            Text(stringResource(amountSource), modifier = Modifier.testTag("check_ocr_source_amount"))
                            if (s.ocrRemoteAmountAttempted && !s.ocrRemoteAmountSuggested)
                                Text(stringResource(R.string.check_ocr_amount_remote_no_result), modifier = Modifier.testTag("check_ocr_source_amount_remote_no_result"))
                            Text(stringResource(dateSource), modifier = Modifier.testTag("check_ocr_source_date"))
                            if (s.ocrRemoteDateAttempted && !s.ocrRemoteDateSuggested)
                                Text(stringResource(R.string.check_ocr_date_remote_no_result), modifier = Modifier.testTag("check_ocr_source_date_remote_no_result"))
                            Text(stringResource(R.string.check_ocr_number_source_local), modifier = Modifier.testTag("check_ocr_source_number"))
                        } else {
                            val unknown = if (s.suggestions.isNotEmpty()) R.string.check_ocr_source_unknown_saved
                                else R.string.check_ocr_source_unknown
                            Text(stringResource(unknown), modifier = Modifier.testTag("check_ocr_source_unknown"))
                        }
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(onClick = { vm.runOcr() }, enabled = !s.repair && s.ocrStatus != "RUNNING", modifier = Modifier.testTag("check_ocr_retry")) { Text(stringResource(R.string.check_ocr_retry)) }
                        TextButton(onClick = { vm.runOcr(true) }, enabled = !s.repair && s.ocrStatus != "RUNNING", modifier = Modifier.testTag("check_image_rotate")) { Text(stringResource(R.string.check_image_rotate)) }
                    }
                    if ("CURRENCY" !in s.reviewedFields) Text(stringResource(R.string.check_currency_verify), modifier = Modifier.testTag("check_currency_verify"))
                    s.suggestions.groupBy { it.field }.forEach { (field, candidates) ->
                        Text(stringResource(when (field) {
                            "DUE_DATE" -> if (s.ocrRemoteDateSuggested) R.string.check_ocr_field_date_remote else R.string.check_ocr_field_date
                            "AMOUNT" -> R.string.check_ocr_field_amount
                            "CHECK_NUMBER" -> R.string.check_ocr_field_number
                            "BANK_NAME" -> R.string.check_ocr_field_bank
                            else -> R.string.check_ocr_suggested
                        }), modifier = Modifier.testTag("check_ocr_field_$field"))
                        if (field == "DUE_DATE") Text(stringResource(R.string.check_ocr_confidence_note),
                            modifier = Modifier.testTag("check_ocr_confidence_note"))
                        if (field !in s.reviewedFields) Text(stringResource(R.string.check_ocr_suggested), modifier = Modifier.testTag("check_suggested_$field"))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) { candidates.forEach { suggestion ->
                            AssistChip(onClick = { vm.useSuggestion(suggestion) }, label = {
                                Text("${suggestion.suggestedValue} · ${(suggestion.confidence * 100).toInt()}%")
                            },
                                modifier = Modifier.testTag("check_suggestion_${suggestion.id}"))
                        } }
                    }
                    if (s.ocrStatus in setOf("READY", "EMPTY") && s.suggestions.none { it.field == "DUE_DATE" }) {
                        Text(stringResource(R.string.check_ocr_no_date_suggestion), modifier = Modifier.testTag("check_ocr_no_date"))
                    }
                    if (s.ocrStatus in setOf("READY", "EMPTY") && s.suggestions.none { it.field == "CHECK_NUMBER" }) {
                        Text(stringResource(R.string.check_ocr_no_number_suggestion), modifier = Modifier.testTag("check_ocr_no_number"))
                    }
                }
                }
                OutlinedTextField(s.amount, vm::setAmount, singleLine = true, label = { Text(stringResource(R.string.check_amount)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { vm.confirm() }),
                    isError = s.message == CheckMessage.AMOUNT, modifier = Modifier.fillMaxWidth().focusRequester(focus.getValue(CheckMessage.AMOUNT)).testTag("check_amount"))
                Text(stringResource(R.string.check_currency))
                FlowRow(Modifier.focusRequester(focus.getValue(CheckMessage.CURRENCY)).focusable(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    s.currencies.forEach { c -> FilterChip(selected = s.currency == c, onClick = { vm.setCurrency(c) }, label = { Text(c.code) }, modifier = Modifier.testTag("check_currency_${c.code}")) }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    AssistChip(onClick = { picker = true }, label = { Text(s.due?.toString() ?: stringResource(R.string.check_due)) },
                        modifier = Modifier.focusRequester(focus.getValue(CheckMessage.DATE)).testTag("check_due"))
                    AssistChip(onClick = { vm.setDue(s.today.plusDays(1)) }, label = { Text(stringResource(R.string.check_tomorrow)) }, modifier = Modifier.testTag("check_due_tomorrow"))
                    AssistChip(onClick = { vm.setDue(s.today.plusDays(7)) }, label = { Text(stringResource(R.string.check_next_week)) }, modifier = Modifier.testTag("check_due_week"))
                }
                OutlinedTextField(s.number, vm::setNumber, singleLine = true, label = { Text(stringResource(R.string.check_number)) },
                    textStyle = LocalTextStyle.current.copy(textDirection = TextDirection.Ltr),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { vm.confirm() }),
                    modifier = Modifier.fillMaxWidth().testTag("check_number"))
                Text(stringResource(R.string.check_purpose))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) { CheckPurpose.entries.forEach { p ->
                    FilterChip(selected = s.purposeReviewed && s.purpose == p, onClick = { vm.setPurpose(p) }, label = { Text(stringResource(checkPurposeLabel(p))) }, modifier = Modifier.testTag("check_purpose_$p"))
                } }
                if (s.purpose == CheckPurpose.OTHER_PAYMENT) Text(stringResource(R.string.check_neutral_help), modifier = Modifier.testTag("check_neutral_help"))
                if (s.purpose == CheckPurpose.EXPENSE) FlowRow(Modifier.focusRequester(focus.getValue(CheckMessage.CATEGORY)).focusable(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    s.categories.forEach { c -> FilterChip(selected = s.categoryId == c.id, onClick = { vm.setCategory(c.id) }, label = { Text(categoryName(c)) }, modifier = Modifier.testTag("check_category_${c.id}")) }
                }
                OutlinedTextField(s.bank, vm::setBank, label = { Text(stringResource(R.string.check_bank)) }, modifier = Modifier.fillMaxWidth().testTag("check_bank"))
                OutlinedTextField(s.payee, vm::setPayee, label = { Text(stringResource(R.string.check_payee)) }, modifier = Modifier.fillMaxWidth().testTag("check_payee"))
                OutlinedTextField(s.note, vm::setNote, label = { Text(stringResource(R.string.form_note)) }, modifier = Modifier.fillMaxWidth().testTag("check_note"))
                if (!s.repair) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) { ReminderPlanner.ALLOWED_OFFSETS.forEach { days ->
                    FilterChip(selected = days in s.reminders, onClick = { vm.toggleReminder(days) }, label = { Text(stringResource(R.string.reminder_days_before, days)) }, modifier = Modifier.testTag("check_reminder_$days"))
                } }
                if (s.due?.let { requiresImmediatePayment(it, s.today) } == true) {
                    Text(stringResource(if (CheckFeatures.immediatePayment) R.string.check_immediate_warning else R.string.check_msg_future), modifier = Modifier.testTag("check_date_warning"))
                }
                CheckMessageText(s.message)
                if (s.checkId != null && !s.repair && !s.editing) TextButton(onClick = { deletion = true }, enabled = !s.busy && !s.finished && !s.importing,
                    modifier = Modifier.testTag("check_form_delete")) { Text(stringResource(R.string.check_delete_draft)) }
                if (!s.repair && !s.editing) TextButton(onClick = vm::saveDraft, enabled = s.loaded && !s.busy && !s.finished && !s.importing, modifier = Modifier.testTag("check_save_draft")) { Text(stringResource(R.string.check_save_draft)) }
            }
            PrimaryBottomButton(stringResource(when { s.repair -> R.string.check_repair; s.editing -> R.string.action_save; else -> R.string.check_confirm }),
                { vm.confirm() }, enabled = s.loaded && s.canActivate && !s.busy && !s.finished && !s.importing, modifier = Modifier.testTag("check_confirm"))
        }
    }
    s.duplicateImport?.let {
        AlertDialog(onDismissRequest = vm::cancelImportDuplicate, title = { Text(stringResource(R.string.check_import_duplicate)) },
            confirmButton = { TextButton(onClick = { vm.resolveImportDuplicate(true) }, enabled = !s.importing,
                modifier = Modifier.testTag("check_import_reuse")) { Text(stringResource(R.string.check_import_reuse)) } },
            dismissButton = { TextButton(onClick = { vm.resolveImportDuplicate(false) }, enabled = !s.importing,
                modifier = Modifier.testTag("check_import_separate")) { Text(stringResource(R.string.check_import_separate)) } })
    }
    if (zoomed) s.image?.let { bitmap -> Dialog(onDismissRequest = { zoomed = false }) {
        var scale by remember { mutableFloatStateOf(1f) }
        val transform = rememberTransformableState { _, change, _, _ -> scale = (scale * change).coerceIn(1f, 4f) }
        Surface { Column {
            Image(bitmap.asImageBitmap(), stringResource(R.string.check_image), Modifier.fillMaxWidth().transformable(transform)
                .graphicsLayer(scaleX = scale, scaleY = scale).testTag("check_image_zoom"))
            TextButton(onClick = { zoomed = false }, modifier = Modifier.testTag("check_zoom_close")) { Text(stringResource(R.string.action_close)) }
        } }
    } }
    if (deletion) AlertDialog(onDismissRequest = { deletion = false }, title = { Text(stringResource(R.string.check_delete_draft)) },
        text = { Text(stringResource(R.string.check_delete_body)) }, confirmButton = {
            TextButton(onClick = { deletion = false; vm.deleteDraft() }, modifier = Modifier.testTag("check_form_delete_confirm")) { Text(stringResource(R.string.action_ok)) }
        }, dismissButton = { TextButton(onClick = { deletion = false }, modifier = Modifier.testTag("check_form_delete_cancel")) { Text(stringResource(R.string.action_cancel)) } })
    if (picker) DatePick(s.due ?: s.today.plusDays(1), onPicked = vm::setDue, onDismiss = { picker = false })
    if (s.duplicates.isNotEmpty()) AlertDialog(onDismissRequest = vm::dismissDuplicates, title = { Text(stringResource(R.string.check_duplicate_title)) },
        text = { Column {
            Text(stringResource(R.string.check_duplicate_body))
            s.duplicates.forEach { c -> TextButton(onClick = { onExisting(c.id) }, modifier = Modifier.testTag("check_duplicate_existing_${c.id}")) { Text(listOfNotNull(stringResource(R.string.check_duplicate_existing), c.checkNumber, c.bankName, c.payee).joinToString(" · ")) } }
        } }, confirmButton = { TextButton(onClick = { vm.confirm(true) }, enabled = !s.busy, modifier = Modifier.testTag("check_duplicate_continue")) { Text(stringResource(R.string.check_duplicate_continue)) } },
        dismissButton = { TextButton(onClick = vm::dismissDuplicates, modifier = Modifier.testTag("check_duplicate_cancel")) { Text(stringResource(R.string.action_cancel)) } })
}

/** SCR-18 / 19. Payment corrections and repair actions arrive with M04-P06. */
@Composable
fun CheckDetailScreen(vm: CheckDetailViewModel, checkId: String, onBack: () -> Unit, onLink: () -> Unit,
    onDebt: (String, Boolean) -> Unit, onMovement: (String) -> Unit, onAddDebt: () -> Unit, onReplace: () -> Unit, onRepair: () -> Unit, onDocument:(String)->Unit = {}) {
    LaunchedEffect(checkId) { vm.load(checkId) }
    val s by vm.state.collectAsStateWithLifecycle()
    var action by rememberSaveable { mutableStateOf<CheckEvent?>(null) }
    var due by rememberSaveable { mutableStateOf(LocalDate.now().plusDays(1).toString()) }
    var picker by rememberSaveable { mutableStateOf(false) }
    var unlink by rememberSaveable { mutableStateOf<String?>(null) }
    var deleteVersion by rememberSaveable { mutableStateOf<Int?>(null) }
    Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp).testTag("screen_check_detail"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        TextButton(onClick = onBack, modifier = Modifier.testTag("check_detail_back")) { Text(stringResource(R.string.action_back)) }
        val c = s.check ?: return@Column
        Text("\u2066${c.checkNumber ?: stringResource(R.string.check_unnumbered)}\u2069", style = MaterialTheme.typography.titleLarge, modifier = Modifier.testTag("check_detail_number").semantics { heading() })
        c.money()?.takeIf { c.processingState != "NEEDS_REPAIR" }?.let { Text(formatMoney(it), style = MaterialTheme.typography.displaySmall) }
        StatusChip(if (c.status in listOf("UPCOMING", "POSTPONED")) FinancialStatus.Upcoming else FinancialStatus.Review,
            stringResource(checkStatusLabel(c.status)), modifier = Modifier.testTag("check_detail_status"))
        Text(stringResource(R.string.check_due_line, c.dueDate.orEmpty()))
        if (c.originalDueDate != c.dueDate) Text(stringResource(R.string.check_original_due, c.originalDueDate.orEmpty()), modifier = Modifier.testTag("check_original_due"))
        c.bankName?.let { Text(stringResource(R.string.check_bank_line, it)) }
        c.payee?.let { Text(stringResource(R.string.check_payee_line, it)) }
        c.purpose?.let { raw -> CheckPurpose.entries.find { it.name == raw }?.let { Text(stringResource(R.string.check_purpose_line, stringResource(checkPurposeLabel(it)))) } }
        c.note?.let { Text(it) }
        if (c.status in setOf("UPCOMING", "POSTPONED") && c.processingState == "NONE") {
            OutlinedButton(onClick = onRepair, enabled = !s.busy,
                modifier = Modifier.testTag("check_edit")) { Text(stringResource(R.string.action_edit)) }
        }
        Text(stringResource(R.string.detail_documents, s.documentCount))
        val documents by androidx.compose.runtime.remember(checkId){vm.documents(checkId)}.collectAsStateWithLifecycle(emptyList())
        app.daftar.feature.documents.RecordDocumentLinks(documents,onDocument)
        s.settlement?.let { p -> TextButton(onClick = { onMovement(p.movementId) }, modifier = Modifier.testTag("check_payment")) { Text(stringResource(R.string.debt_source_check)) } }
        if (c.processingState in setOf("NEEDS_REPAIR", "NEEDS_CLASSIFICATION")) {
            Text(stringResource(R.string.review_repairs), modifier = Modifier.testTag("check_needs_repair"))
            OutlinedButton(onClick = onRepair, modifier = Modifier.testTag("check_repair")) { Text(stringResource(R.string.check_repair)) }
        }
        if (s.movement?.provenance == "AUTO_ASSUMED" && c.status == "PAID") {
            Text(stringResource(R.string.badge_assumed), modifier = Modifier.testTag("check_assumed"))
            OutlinedButton(onClick = vm::confirmPayment, enabled = !s.busy, modifier = Modifier.testTag("check_confirm_payment")) { Text(stringResource(R.string.check_confirm_payment)) }
            Text(stringResource(R.string.check_not_paid))
        }
        Text(stringResource(R.string.check_linked_debts), style = MaterialTheme.typography.titleMedium)
        if (s.links.isEmpty()) Text(stringResource(R.string.check_no_debts))
        s.links.forEach { linked ->
            val d = linked.debt; val l = linked.link
            TextButton(onClick = { onDebt(d.id, false) }, modifier = Modifier.testTag("check_debt_${d.id}")) { Text(d.counterpartyName) }
            if (l.linkType == "COVERS") {
                val overlap = minOf(l.overlapAmountMinor ?: 0, d.remainingCachedMinor, if (c.status in listOf("UPCOMING", "POSTPONED")) c.amountMinor ?: 0 else 0)
                Text(stringResource(R.string.check_cover_line, formatMoney(Money(overlap, requireNotNull(Currency.fromCode(d.currency))))))
            } else Text(stringResource(R.string.check_context))
            if (s.settlement != null && !linked.applied) TextButton(onClick = { onDebt(d.id, true) }, modifier = Modifier.testTag("check_apply_${d.id}")) { Text(stringResource(R.string.check_apply_payment)) }
            TextButton(onClick = { unlink = l.id }, enabled = !s.busy, modifier = Modifier.testTag("check_unlink_${l.id}")) { Text(stringResource(R.string.check_unlink)) }
        }
        TextButton(onClick = onLink, modifier = Modifier.testTag("check_link")) { Text(stringResource(R.string.check_link)) }
        if (c.status in listOf("UPCOMING", "POSTPONED", "PAID")) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            listOf(CheckEvent.POSTPONE, CheckEvent.CANCEL, CheckEvent.RETURN).filter { c.status != "PAID" || it != CheckEvent.POSTPONE || s.movement?.provenance == "AUTO_ASSUMED" }.forEach { e -> OutlinedButton(onClick = { vm.openAction(); action = e }, enabled = !s.busy,
                modifier = Modifier.testTag("check_action_$e")) { Text(stringResource(when (e) { CheckEvent.POSTPONE -> R.string.check_postpone; CheckEvent.CANCEL -> R.string.check_cancel; else -> R.string.check_return })) } }
        }
        if (c.status == "RETURNED") {
            Text(stringResource(R.string.check_return_suggestion))
            TextButton(onClick = onAddDebt, modifier = Modifier.testTag("check_return_create_debt")) { Text(stringResource(R.string.quick_debt)) }
            TextButton(onClick = onReplace, modifier = Modifier.testTag("check_return_replace")) { Text(stringResource(R.string.check_replacement)) }
        }
        if (s.canDelete) {
            TextButton(onClick = { deleteVersion = c.version }, enabled = !s.busy,
                modifier = Modifier.testTag("check_delete_recorded")) { Text(stringResource(R.string.check_delete_recorded)) }
        } else {
            Text(stringResource(R.string.check_delete_has_history))
        }
        CheckMessageText(s.message)
    }
    deleteVersion?.let { version ->
        AlertDialog(
            onDismissRequest = { if (!s.busy) deleteVersion = null },
            title = { Text(stringResource(R.string.check_delete_recorded)) },
            text = { Column {
                Text(stringResource(R.string.check_delete_recorded_body))
                CheckMessageText(s.message)
            } },
            confirmButton = {
                TextButton(onClick = { vm.deleteCheck(version) { deleteVersion = null; onBack() } },
                    enabled = !s.busy, modifier = Modifier.testTag("check_delete_recorded_confirm")) {
                    Text(stringResource(R.string.check_delete_recorded))
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteVersion = null }, enabled = !s.busy) { Text(stringResource(R.string.action_back)) }
            },
        )
    }
    action?.let { e -> AlertDialog(onDismissRequest = { action = null }, title = { Text(stringResource(when (e) { CheckEvent.POSTPONE -> R.string.check_postpone; CheckEvent.CANCEL -> R.string.check_cancel; else -> R.string.check_return })) },
        text = { Column {
            Text(stringResource(if (s.check?.status == "PAID") R.string.check_paid_reversal_warning else R.string.check_change_body))
            if (e == CheckEvent.CANCEL) Text(stringResource(R.string.check_cancel_explanation))
            if (e == CheckEvent.POSTPONE) {
                OutlinedTextField(due, { due = it }, label = { Text(stringResource(R.string.check_due)) }, modifier = Modifier.testTag("check_postpone_date"))
                TextButton(onClick = { picker = true }, modifier = Modifier.testTag("check_postpone_picker")) { Text(stringResource(R.string.check_due)) }
            }
            CheckMessageText(s.message)
        } }, confirmButton = { TextButton(onClick = { vm.change(e, runCatching { LocalDate.parse(due) }.getOrNull()) { action = null } }, enabled = !s.busy,
            modifier = Modifier.testTag("check_action_confirm")) { Text(stringResource(R.string.action_ok)) } }, dismissButton = {
            TextButton(onClick = { action = null }, modifier = Modifier.testTag("check_action_cancel")) { Text(stringResource(R.string.action_cancel)) }
        }) }
    if (picker) DatePick(runCatching { LocalDate.parse(due) }.getOrDefault(LocalDate.now().plusDays(1)), { due = it.toString() }, { picker = false })
    unlink?.let { id -> AlertDialog(onDismissRequest = { unlink = null }, text = { Text(stringResource(R.string.check_unlink_body)) },
        confirmButton = { TextButton(onClick = { vm.unlink(id); unlink = null }, modifier = Modifier.testTag("check_unlink_confirm")) { Text(stringResource(R.string.action_ok)) } },
        dismissButton = { TextButton(onClick = { unlink = null }, modifier = Modifier.testTag("check_unlink_cancel")) { Text(stringResource(R.string.action_cancel)) } }) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DebtCheckLinkSheet(vm: DebtCheckLinkViewModel, debtId: String?, checkId: String?, onDone: () -> Unit) {
    LaunchedEffect(Unit) { vm.load(debtId, checkId) }
    LaunchedEffect(vm) { vm.done.collect { onDone() } }
    val s by vm.state.collectAsStateWithLifecycle()
    ModalBottomSheet(dragHandle = { AccessibleSheetDragHandle() },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), onDismissRequest = onDone) {
        Column(Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState()).padding(16.dp).testTag("screen_check_link"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(R.string.check_link), style = MaterialTheme.typography.titleLarge)
            Text(stringResource(R.string.check_link_help), modifier = Modifier.testTag("check_link_help"))
            if (debtId == null) s.debts.forEach { d -> FilterChip(selected = s.debtId == d.id, onClick = { vm.selectDebt(d.id) }, label = { Text(d.counterpartyName) }, modifier = Modifier.testTag("check_link_debt_${d.id}")) }
            if (checkId == null) s.checks.forEach { c -> FilterChip(selected = s.checkId == c.id, onClick = { vm.selectCheck(c.id) }, label = { Text(c.checkNumber.orEmpty()) }, modifier = Modifier.testTag("check_link_check_${c.id}")) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.check_covers), modifier = Modifier.weight(1f))
                Switch(s.covers, vm::setCovers, modifier = Modifier.testTag("check_link_covers"))
            }
            if (s.covers) {
                val d = s.debts.find { it.id == s.debtId }; val c = s.checks.find { it.id == s.checkId }
                Text(listOfNotNull(d?.currency, c?.currency).joinToString(" · "))
                OutlinedTextField(s.amount, vm::setAmount, label = { Text(stringResource(R.string.check_overlap)) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.fillMaxWidth().testTag("check_link_amount"))
            }
            CheckMessageText(s.message)
            PrimaryBottomButton(stringResource(R.string.check_link), vm::link, enabled = s.loaded && !s.busy && s.debtId != null && s.checkId != null,
                modifier = Modifier.testTag("check_link_confirm"))
            TextButton(onClick = onDone, modifier = Modifier.testTag("check_link_close")) { Text(stringResource(R.string.action_close)) }
        }
    }
}
