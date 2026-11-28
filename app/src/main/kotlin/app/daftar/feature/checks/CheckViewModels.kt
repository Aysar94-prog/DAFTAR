package app.daftar.feature.checks

import android.graphics.Bitmap
import app.daftar.data.attachment.*
import java.io.InputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.daftar.data.db.*
import app.daftar.data.ops.*
import app.daftar.domain.DomainError
import app.daftar.domain.Outcome
import app.daftar.domain.check.*
import app.daftar.domain.money.*
import app.daftar.domain.reminder.ReminderPlanner
import app.daftar.root.LedgerGraph
import app.daftar.work.ReminderSettings
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.LocalDate
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

/** M04-P04: activation for today/past is enabled only with M04-P06 reconciliation. */
object CheckFeatures { const val immediatePayment = true }
fun requiresImmediatePayment(due: LocalDate, today: LocalDate) = !due.isAfter(today)
enum class CheckMessage { AMOUNT, CURRENCY, DATE, CATEGORY, PURPOSE, FUTURE_ONLY, TOO_FAR, STALE, FAILED, LINKED, OVERLAP, TRANSITION, DUPLICATE }

fun OpError.checkMessage(): CheckMessage = when (this) {
    OpError.StaleVersion -> CheckMessage.STALE
    OpError.CurrencyNotEnabled -> CheckMessage.CURRENCY
    OpError.CategoryUnavailable -> CheckMessage.CATEGORY
    is OpError.Rule -> when (val e = error) {
        is DomainError.InvalidAmount -> CheckMessage.AMOUNT
        is DomainError.CurrencyMismatch -> CheckMessage.CURRENCY
        DomainError.CategoryRequired, DomainError.CategoryKindMismatch -> CheckMessage.CATEGORY
        DomainError.DueDateTooFar -> CheckMessage.TOO_FAR
        DomainError.SameDueDate -> CheckMessage.DATE
        DomainError.InconsistentLink -> CheckMessage.LINKED
        is DomainError.CheckRule -> when (e.reason) {
            CheckFailure.INVALID_OVERLAP -> CheckMessage.OVERLAP
            CheckFailure.INVALID_TRANSITION -> CheckMessage.TRANSITION
            CheckFailure.DUPLICATE_NUMBER -> CheckMessage.DUPLICATE
            else -> CheckMessage.FAILED
        }
        else -> CheckMessage.FAILED
    }
    else -> CheckMessage.FAILED
}

data class CheckFormState(
    val repair: Boolean = false, val editing: Boolean = false, val purposeReviewed: Boolean = true,
    val loaded: Boolean = false, val checkId: String? = null, val version: Int = 1,
    val amount: String = "", val currency: Currency? = null, val currencies: List<Currency> = emptyList(),
    val due: LocalDate? = null, val today: LocalDate = LocalDate.now(), val number: String = "",
    val bank: String = "", val payee: String = "", val note: String = "",
    val purpose: CheckPurpose = CheckPurpose.OTHER_PAYMENT, val categoryId: String? = null,
    val categories: List<CategoryEntity> = emptyList(), val reminders: Set<Int> = emptySet(),
    val importing: Boolean = false, val image: Bitmap? = null, val imageDocumentId: String? = null,
    val ocrStatus: String = "NONE", val ocrLines: List<OcrLine> = emptyList(), val suggestions: List<CheckOcrSuggestionEntity> = emptyList(),
    val ocrSourceKnown: Boolean = false, val ocrRemoteAmountAttempted: Boolean = false, val ocrRemoteDateAttempted: Boolean = false,
    val ocrRemoteAmountSuggested: Boolean = false, val ocrRemoteDateSuggested: Boolean = false,
    val reviewedFields: Set<String> = emptySet(), val duplicateImport: StagedImport? = null,
    val busy: Boolean = false, val message: CheckMessage? = null, val focusRequest: Int = 0,
    val duplicates: List<CheckEntity> = emptyList(), val finished: Boolean = false,
) {
    val complete: Boolean get() = purposeReviewed && amount.isNotBlank() && currency != null && due != null &&
        (purpose != CheckPurpose.EXPENSE || categoryId != null)
    val canActivate: Boolean get() = complete && (CheckFeatures.immediatePayment || !requiresImmediatePayment(requireNotNull(due), today))
}
data class CheckSaved(val id: String, val active: Boolean, val deleted: Boolean = false)

@HiltViewModel
class CheckFormViewModel @Inject constructor(private val graph: LedgerGraph, private val saved: SavedStateHandle,
    private val settings: ReminderSettings) : ViewModel() {
    private val _state = MutableStateFlow(CheckFormState())
    val state = _state.asStateFlow()
    private val events = Channel<CheckSaved>(Channel.BUFFERED)
    val savedEvents = events.receiveAsFlow()
    private fun key(name: String): String = saved.get<String>(name) ?: "UI:${UUID.randomUUID()}".also { saved[name] = it }

    fun start(checkId: String?) {
        if (_state.value.loaded || _state.value.busy || _state.value.importing) return
        _state.update { it.copy(busy = true) }
        viewModelScope.launch {
            var draftId = checkId ?: saved.get<String>("draft_id")
            saved.get<String>("import_doc")?.let { doc ->
                if (draftId == null) when (val r = graph.ops.createCheckDraft(key("create_key"), imageDocumentId = doc)) {
                    is Outcome.Ok -> { draftId = r.value.value; saved["draft_id"] = draftId }
                    is Outcome.Err -> Unit
                }
            }
            val row = draftId?.let { graph.db.checkDao().find(it) }
            if (row == null && draftId != null && saved.get<String>("delete_key")?.let { graph.db.operationLogDao().find(it) } != null) {
                _state.update { it.copy(loaded = true, busy = false, finished = true) }
                events.send(CheckSaved(draftId, false, deleted = true)); return@launch
            }
            val repair = row != null && row.status in setOf("UPCOMING", "POSTPONED") && row.processingState in setOf("NEEDS_REPAIR", "NEEDS_CLASSIFICATION")
            val editing = row != null && row.status in setOf("UPCOMING", "POSTPONED") && row.processingState == "NONE"
            val repaired = row != null && saved.get<String>("repair_key")?.let { graph.db.operationLogDao().find(it) } != null
            val edited = row != null && saved.get<String>("full_edit_key")?.let { graph.db.operationLogDao().find(it) } != null
            val activated = row != null && row.status != "DRAFT" && saved.get<String>("activate_key")?.let { graph.db.operationLogDao().find(it) } != null
            if (row != null && (activated || repaired || edited || saved.contains("finished_active"))) {
                _state.update { it.copy(loaded = true, busy = false, finished = true, checkId = row.id) }
                events.send(CheckSaved(row.id, activated || repaired || edited || saved.get<Boolean>("finished_active") == true)); return@launch
            }
            if ((checkId != null && row == null) || (row != null && row.status != "DRAFT" && !repair && !editing)) {
                _state.update { it.copy(busy = false, message = CheckMessage.TRANSITION) }; return@launch
            }
            val all = graph.db.currencyDao().all()
            val default = all.firstOrNull { it.isDefault }?.code ?: all.firstOrNull()?.code
            val f = row?.fields()
            val precise = row == null || graph.db.checkDao().amountStorageType(row.id) == "integer"
            val editVersion = if (editing) saved.get<Int>("edit_version") ?: requireNotNull(row).version.also { saved["edit_version"] = it } else row?.version ?: 1
            val base = CheckFormState(repair = repair, editing = editing, purposeReviewed = !repair || (f?.purpose != null && f.classification == f.purpose?.classification), loaded = true, checkId = row?.id, version = editVersion,
                amount = if (precise) f?.amount?.toMajor()?.toPlainString().orEmpty() else "",
                currency = if (repair) row?.currency?.let(Currency::fromCode)?.takeIf { it.code in all.map { c -> c.code } } else row?.currency?.let(Currency::fromCode) ?: Currency.fromCode(default.orEmpty()),
                currencies = all.mapNotNull { Currency.fromCode(it.code) }, due = f?.dueDate, today = graph.clock.today(),
                number = f?.number.orEmpty(), bank = f?.bankName.orEmpty(), payee = f?.payee.orEmpty(), note = f?.note.orEmpty(),
                purpose = f?.purpose ?: CheckPurpose.OTHER_PAYMENT, categoryId = f?.categoryId?.takeIf { id -> graph.db.categoryDao().active("EXPENSE").any { it.id == id } },
                categories = graph.db.categoryDao().active("EXPENSE"),
                reminders = row?.let { ReminderPlanner.offsetsOf(it.reminderOffsets).toSet() } ?: settings.current().defaultOffsets)
            val selectedCurrency = saved.get<String>("currency")?.let(Currency::fromCode) ?: base.currency
            val suggestions = if (repair || editing || row == null) emptyList() else graph.db.checkDao().suggestions(row.id)
                .filter { it.field != "AMOUNT" || CheckFieldParser.isPlausibleAmountToken(it.suggestedValue) }
            _state.value = base.copy(imageDocumentId = if (editing) saved.get<String>("replacement_image") ?: row?.imageDocumentId else row?.imageDocumentId, suggestions = suggestions,
                reviewedFields = saved.get<ArrayList<String>>("reviewed_fields")?.toSet() ?: emptySet(), amount = saved["amount"] ?: base.amount, number = saved["number"] ?: base.number,
                bank = saved["bank"] ?: base.bank, payee = saved["payee"] ?: base.payee, note = saved["note"] ?: base.note,
                currency = selectedCurrency,
                due = if (saved.contains("due")) saved.get<String>("due")?.takeIf { it.isNotEmpty() }?.let(LocalDate::parse) else base.due,
                purpose = saved.get<String>("purpose")?.let(CheckPurpose::valueOf) ?: base.purpose,
                purposeReviewed = saved.get<String>("purpose") != null || base.purposeReviewed,
                categoryId = if (saved.contains("category")) saved.get<String>("category")?.takeIf { it.isNotEmpty() } else base.categoryId,
                reminders = saved.get<Int>("reminders")?.let { ReminderPlanner.offsetsOf(it).toSet() } ?: base.reminders)
            if (row != null && _state.value.imageDocumentId != null) refreshImage(row.id)
            saved.get<String>("pending_import_job")?.let { jobId ->
                val job = graph.db.importJobDao().find(jobId)
                val media = DocumentMediaType.entries.firstOrNull { it.mime == job?.detectedMediaType }
                val size = job?.sizeBytes; val sha = job?.sha256; val fileId = job?.privateFileId
                val duplicate = saved.get<String>("pending_duplicate_doc")
                if (job != null && media != null && size != null && sha != null && duplicate != null &&
                    job.state in setOf(ImportState.VERIFIED.name, ImportState.COMMITTED.name)) {
                    _state.update { it.copy(duplicateImport = StagedImport(jobId, media, size, sha, job.pageCount, duplicate)) }
                } else if (job?.state == ImportState.COMMITTED.name && fileId != null && (row == null || editing)) {
                    attachImported(graph.db.documentDao().findByPrivateFileId(fileId)?.id)
                    saved.remove<String>("pending_import_job")
                }

            }
        }
    }
    private fun edit(name: String, value: String, transform: (CheckFormState) -> CheckFormState) {
        if (_state.value.busy || _state.value.finished || _state.value.importing) return
        saved.remove<String>("save_key")
        val field = mapOf("amount" to "AMOUNT", "number" to "CHECK_NUMBER", "due" to "DUE_DATE", "bank" to "BANK_NAME", "currency" to "CURRENCY")[name]
        val reviewed = _state.value.reviewedFields + listOfNotNull(field)
        saved["reviewed_fields"] = ArrayList(reviewed)
        saved[name] = value; _state.update { transform(it).copy(message = null, duplicates = emptyList(), reviewedFields = reviewed) }
    }
    fun setAmount(v: String) = edit("amount", v) { it.copy(amount = v) }
    fun setNumber(v: String) = edit("number", v) { it.copy(number = v) }
    fun setBank(v: String) = edit("bank", v) { it.copy(bank = v) }
    fun setPayee(v: String) = edit("payee", v) { it.copy(payee = v) }
    fun setNote(v: String) = edit("note", v) { it.copy(note = v) }
    fun setCurrency(v: Currency) = edit("currency", v.code) { it.copy(currency = v) }
    fun setDue(v: LocalDate) = edit("due", v.toString()) { it.copy(due = v) }
    fun setCategory(v: String) = edit("category", v) { it.copy(categoryId = v) }
    fun setPurpose(v: CheckPurpose) {
        saved["category"] = ""
        edit("purpose", v.name) { it.copy(purpose = v, purposeReviewed = true, categoryId = null) }
    }
    fun toggleReminder(v: Int) {
        if (_state.value.busy) return
        saved.remove<String>("save_key")
        _state.update { it.copy(reminders = if (v in it.reminders) it.reminders - v else it.reminders + v) }
        saved["reminders"] = ReminderPlanner.maskOf(_state.value.reminders)
    }
    fun dismissDuplicates() = _state.update { it.copy(duplicates = emptyList()) }
    private fun fail(m: CheckMessage) { _state.update { it.copy(message = m, focusRequest = it.focusRequest + 1) } }
    private fun fields(strict: Boolean): CheckFields? {
        val s = _state.value
        val amount = if (s.amount.isBlank() && !strict) null else {
            val c = s.currency ?: return null.also { fail(CheckMessage.CURRENCY) }
            when (val r = AmountParser.parse(s.amount, c)) {
                is Outcome.Err -> return null.also { fail(CheckMessage.AMOUNT) }
                is Outcome.Ok -> r.value
            }
        }
        if (strict) {
            if (!s.purposeReviewed) return null.also { fail(CheckMessage.PURPOSE) }
            if (s.currency == null) return null.also { fail(CheckMessage.CURRENCY) }
            if (s.due == null) return null.also { fail(CheckMessage.DATE) }
            if (s.purpose == CheckPurpose.EXPENSE && s.categoryId == null) return null.also { fail(CheckMessage.CATEGORY) }
            if (!CheckFeatures.immediatePayment && requiresImmediatePayment(s.due, s.today)) return null.also { fail(CheckMessage.FUTURE_ONLY) }
        }
        return CheckFields(s.number.trim().ifEmpty { null }, amount, s.due, s.purpose, s.purpose.classification,
            s.categoryId, s.bank.trim().ifEmpty { null }, s.payee.trim().ifEmpty { null }, s.note.trim().ifEmpty { null })
    }
    private suspend fun ensureDraft(f: CheckFields): CheckEntity? {
        val id = _state.value.checkId ?: when (val r = graph.ops.createCheckDraft(key("create_key"), f,
            reminderOffsets = ReminderPlanner.maskOf(_state.value.reminders), draftCurrency = _state.value.currency)) {
            is Outcome.Err -> return null.also { fail(r.error.checkMessage()) }
            is Outcome.Ok -> r.value.value.also { saved["draft_id"] = it; _state.update { s -> s.copy(checkId = it) } }
        }
        return graph.db.checkDao().find(id)
    }
    fun deleteDraft() {
        val s = _state.value; val id = s.checkId ?: return
        if (!s.loaded || s.busy || s.finished || s.importing || s.editing) return
        _state.update { it.copy(busy = true, message = null) }
        viewModelScope.launch { try {
            when (val r = graph.ops.deleteCheckDraft(key("delete_key"), id, s.version)) {
                is Outcome.Err -> fail(r.error.checkMessage())
                is Outcome.Ok -> { withContext(Dispatchers.IO) { graph.attachments()?.cleanupDeletedCopies() }; saved["draft_id"] = id; _state.update { it.copy(finished = true) }; events.send(CheckSaved(id, false, deleted = true)) }
            }
        } finally { _state.update { it.copy(busy = false) } } }
    }
    fun importImage(open: () -> InputStream?, size: Long?, type: String?, source: ImportSource, cleanup: () -> Unit = {}) {
        if ((_state.value.checkId != null && !_state.value.editing) || _state.value.importing || _state.value.busy ||
            _state.value.ocrStatus == "RUNNING") { cleanup(); return }
        _state.update { it.copy(importing = true, message = null) }
        viewModelScope.launch { try {
            val service = graph.attachments() ?: throw java.io.IOException()
            val outcome = withContext(Dispatchers.IO) { try { service.stage(open, size, type, "CHECK_IMAGE", source) } finally { cleanup() } }
            when (outcome) {
                is ImportOutcome.Failed -> fail(CheckMessage.FAILED)
                is ImportOutcome.Staged -> {
                    saved["pending_import_job"] = outcome.staged.jobId
                    if (outcome.staged.mediaType == DocumentMediaType.PDF) { service.discard(outcome.staged.jobId); fail(CheckMessage.FAILED) }
                    else if (outcome.staged.duplicateOfDocumentId != null) {
                        saved["pending_duplicate_doc"] = outcome.staged.duplicateOfDocumentId
                        _state.update { it.copy(duplicateImport = outcome.staged) }
                    } else {
                        attachImported(service.commit(outcome.staged.jobId, "", "CHECK_IMAGE"))
                        saved.remove<String>("pending_import_job")
                    }
                }
            }
        } catch (e: CancellationException) { throw e } catch (_: Exception) { cleanup(); fail(CheckMessage.FAILED) }
        finally { _state.update { it.copy(importing = false) } } }
    }
    fun resolveImportDuplicate(reuse: Boolean) {
        val staged = _state.value.duplicateImport ?: return
        if (_state.value.importing || _state.value.finished || (_state.value.checkId != null && !_state.value.editing)) return
        _state.update { it.copy(importing = true) }
        viewModelScope.launch { try {
            val service = graph.attachments() ?: throw java.io.IOException()
            val doc = if (reuse) { service.discard(staged.jobId); staged.duplicateOfDocumentId } else service.commit(staged.jobId, "", "CHECK_IMAGE")
            attachImported(doc)
            saved.remove<String>("pending_import_job"); saved.remove<String>("pending_duplicate_doc"); _state.update { it.copy(duplicateImport = null) }
        } catch (e: CancellationException) { throw e } catch (_: Exception) { fail(CheckMessage.FAILED) }
        finally { _state.update { it.copy(importing = false) } } }
    }
    fun cancelImportDuplicate() {
        val staged = _state.value.duplicateImport ?: return
        if (_state.value.importing) return
        _state.update { it.copy(importing = true) }
        viewModelScope.launch {
            try { graph.attachments()?.discard(staged.jobId); saved.remove<String>("pending_import_job"); saved.remove<String>("pending_duplicate_doc")
                _state.update { it.copy(duplicateImport = null) }
            } finally { _state.update { it.copy(importing = false) } }
        }
    }
    private suspend fun attachImported(doc: String?) {
        if (doc == null) { fail(CheckMessage.FAILED); return }
        if (_state.value.editing) {
            val id = _state.value.checkId ?: return
            saved["replacement_image"] = doc
            saved.remove<Int>("image_rotation")
            _state.update { it.copy(imageDocumentId = doc, image = null, suggestions = emptyList(), ocrStatus = "NONE") }
            refreshImage(id)
            runOcr()
            return
        }
        saved["import_doc"] = doc // No source URI or plaintext path.
        when (val r = graph.ops.createCheckDraft(key("create_key"), imageDocumentId = doc, draftCurrency = _state.value.currency,
            reminderOffsets = ReminderPlanner.maskOf(_state.value.reminders))) {
            is Outcome.Err -> fail(r.error.checkMessage())
            is Outcome.Ok -> {
                saved["draft_id"] = r.value.value
                _state.update { it.copy(checkId = r.value.value, imageDocumentId = doc, version = 1) }
                refreshImage(r.value.value)
                runOcr()
            }
        }
    }
    private suspend fun refreshImage(id: String) {
        try {
            val service = graph.checkOcr()
            val rotation = saved.get<Int>("image_rotation") ?: 0
            val replacement = saved.get<String>("replacement_image")
            val image = if (replacement == null) service?.preview(id, rotation) else service?.previewDocument(replacement, rotation)
            _state.update { it.copy(image = image, ocrStatus = if (image == null) "FAILED" else it.ocrStatus) }
        } catch (e: CancellationException) { throw e } catch (_: OutOfMemoryError) { _state.update { it.copy(ocrStatus = "FAILED") } } catch (_: Exception) { _state.update { it.copy(ocrStatus = "FAILED") } }
    }
    fun runOcr(rotate: Boolean = false) {
        val form = _state.value
        val id = form.checkId ?: return; val currency = form.currency ?: return
        if (form.repair || form.ocrStatus == "RUNNING" || form.finished) return
        if (rotate) saved["image_rotation"] = ((saved.get<Int>("image_rotation") ?: 0) + 90) % 360
        _state.update { it.copy(ocrStatus = "RUNNING", ocrSourceKnown = false,
            ocrRemoteAmountAttempted = false, ocrRemoteDateAttempted = false,
            ocrRemoteAmountSuggested = false, ocrRemoteDateSuggested = false) }
        viewModelScope.launch { try {
            val result = graph.checkOcr()?.run(id, currency, saved["image_rotation"] ?: 0, saved["replacement_image"], form.editing)
            if (result == null) _state.update { it.copy(ocrStatus = "FAILED") }
            else _state.update { it.copy(image = result.bitmap, ocrLines = result.lines, suggestions = result.suggestions,
                ocrSourceKnown = true, ocrRemoteAmountAttempted = result.remoteAmountAttempted,
                ocrRemoteDateAttempted = result.remoteDateAttempted,
                ocrRemoteAmountSuggested = result.remoteAmountSuggested,
                ocrRemoteDateSuggested = result.remoteDateSuggested,
                ocrStatus = if (result.suggestions.isEmpty()) "EMPTY" else "READY") }
        } catch (e: CancellationException) { throw e } catch (_: OutOfMemoryError) { _state.update { it.copy(ocrStatus = "FAILED") } }
        catch (_: Exception) { _state.update { it.copy(ocrStatus = "FAILED") } } }
    }
    fun useSuggestion(s: CheckOcrSuggestionEntity) {
        when (s.field) {
            "AMOUNT" -> setAmount(s.suggestedValue)
            "DUE_DATE" -> runCatching { LocalDate.parse(s.suggestedValue) }.getOrNull()?.let(::setDue)
            "CHECK_NUMBER" -> setNumber(s.suggestedValue)
            "BANK_NAME" -> setBank(s.suggestedValue)
        }
    }

    fun saveDraft() { if (!_state.value.repair && !_state.value.editing) persist(false, false) }
    fun confirm(acknowledgeDuplicate: Boolean = false) = persist(true, acknowledgeDuplicate)
    private fun persist(active: Boolean, acknowledge: Boolean) {
        val s = _state.value
        if (!s.loaded || s.busy || s.finished || s.importing || s.duplicateImport != null) return
        _state.update { it.copy(today = graph.clock.today()) }
        val f = fields(active) ?: return
        _state.update { it.copy(busy = true, message = null) }
        viewModelScope.launch {
            try {
                if (s.repair) {
                    val id = s.checkId ?: return@launch
                    when (val r = graph.ops.repairCheck(key("repair_key"), id, s.version, f)) {
                        is Outcome.Err -> { fail(r.error.checkMessage()); return@launch }
                        is Outcome.Ok -> { saved["finished_active"] = true; _state.update { it.copy(finished = true) }; events.send(CheckSaved(id, true)) }
                    }
                    return@launch
                }
                if (s.editing) {
                    val id = s.checkId ?: return@launch
                    val result = graph.ops.editOpenCheck(key("full_edit_key"), id, s.version, f,
                        ReminderPlanner.maskOf(s.reminders), saved["replacement_image"], acknowledge)
                    when (result) {
                        is Outcome.Ok -> {
                            saved["finished_active"] = true
                            _state.update { it.copy(finished = true) }
                            events.send(CheckSaved(id, true))
                        }
                        is Outcome.Err -> if (result.error.checkMessage() == CheckMessage.DUPLICATE) {
                            _state.update { it.copy(duplicates = emptyList()) }
                            val matches = f.number?.let { graph.db.checkDao().duplicates(id, it, f.bankName.orEmpty()) }.orEmpty()
                            if (matches.isEmpty()) fail(CheckMessage.DUPLICATE) else _state.update { it.copy(duplicates = matches) }
                        } else fail(result.error.checkMessage())
                    }
                    return@launch
                }
                val row = ensureDraft(f) ?: return@launch
                val number = f.number?.trim()?.takeIf { it.isNotEmpty() }
                if (active && !acknowledge && number != null) {
                    val duplicates = graph.db.checkDao().duplicates(row.id, number, f.bankName.orEmpty())
                    if (duplicates.isNotEmpty()) { _state.update { it.copy(duplicates = duplicates) }; return@launch }
                }
                // Persist reminder choices and edits before the activation transaction revalidates them.
                when (val r = graph.ops.saveCheckDraft(key("save_key"), row.id, _state.value.version, f, ReminderPlanner.maskOf(s.reminders), s.currency)) {
                    is Outcome.Err -> { fail(r.error.checkMessage()); return@launch }
                    is Outcome.Ok -> Unit
                }
                val current = requireNotNull(graph.db.checkDao().find(row.id))
                _state.update { it.copy(version = current.version) }
                if (active) when (val r = graph.ops.activateCheck(key("activate_key"), current.id, current.version, f, acknowledge)) {
                    is Outcome.Err -> {
                        if (((r.error as? OpError.Rule)?.error as? DomainError.CheckRule)?.reason == CheckFailure.DUPLICATE_NUMBER) {
                            val matches = f.number?.trim()?.takeIf { it.isNotEmpty() }
                                ?.let { graph.db.checkDao().duplicates(current.id, it, f.bankName.orEmpty()) }.orEmpty()
                            _state.update { it.copy(duplicates = matches) }
                        } else fail(r.error.checkMessage())
                        return@launch
                    }
                    is Outcome.Ok -> Unit
                }
                saved["finished_active"] = active
                _state.update { it.copy(finished = true) }
                events.send(CheckSaved(current.id, active))
            } finally { _state.update { it.copy(busy = false) } }
        }
    }
}

private val OWED_STATUSES = setOf("UPCOMING", "POSTPONED", "RETURNED")

data class CheckListState(val loading: Boolean = true, val drafts: Boolean = false, val checks: List<CheckEntity> = emptyList(), val busy: Boolean = false, val message: CheckMessage? = null)
@HiltViewModel
class ChecksViewModel @Inject constructor(private val graph: LedgerGraph, private val saved: SavedStateHandle) : ViewModel() {
    private val drafts = MutableStateFlow(false)
    private val busy = MutableStateFlow(false)
    private val message = MutableStateFlow<CheckMessage?>(null)
    val state = combine(graph.db.checkDao().observeAll(), drafts, busy, message) { all, d, b, m ->
        CheckListState(false, d, all.filter { (it.status == "DRAFT") == d }
            .filter { d || it.status in OWED_STATUSES }
            .sortedWith(compareBy<CheckEntity>({ it.dueDate == null }, { it.dueDate })), b, m)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CheckListState())
    fun showDrafts(on: Boolean) { drafts.value = on }
    fun delete(row: CheckEntity) {
        if (busy.value) return; busy.value = true
        val key = saved.get<String>("delete_${row.id}") ?: "UI:${UUID.randomUUID()}".also { saved["delete_${row.id}"] = it }
        viewModelScope.launch {
            try { when (val r = graph.ops.deleteCheckDraft(key, row.id, row.version)) {
                is Outcome.Err -> message.value = r.error.checkMessage()
                is Outcome.Ok -> { withContext(Dispatchers.IO) { graph.attachments()?.cleanupDeletedCopies() }; message.value = null }
            } } finally { busy.value = false }
        }
    }
}

data class LinkedDebt(val link: DebtCheckLinkEntity, val debt: DebtEntity, val applied: Boolean = false)
data class CheckDetailState(val check: CheckEntity? = null, val links: List<LinkedDebt> = emptyList(),
    val settlement: CheckSettlementEntity? = null, val movement: MovementWithState? = null, val documentCount: Int = 0, val busy: Boolean = false, val message: CheckMessage? = null,
    val canDelete: Boolean = false)
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class CheckDetailViewModel @Inject constructor(private val graph: LedgerGraph, private val saved: SavedStateHandle) : ViewModel() {
    fun documents(id:String)=graph.db.documentDao().forTarget("CHECK",id)

    private val id = MutableStateFlow<String?>(null)
    private val extra = MutableStateFlow(false to null as CheckMessage?)
    val state = combine(id.filterNotNull().flatMapLatest { graph.db.checkDao().observe(it) },
        graph.db.checkDao().observeLinks(), graph.db.debtDao().observeAll(), graph.db.movementDao().observeAll(), extra) { c, links, debts, movements, x ->
        val history = c?.let { graph.db.checkDao().settlements(it.id) }.orEmpty()
        val settlement = history.find { it.reversedAt == null }
        val linked = links.filter { it.checkId == c?.id }.mapNotNull { l -> debts.find { it.id == l.debtId }?.let { d ->
            val applied = settlement != null && graph.db.debtDao().settlements(d.id).any { it.movementId == settlement.movementId && it.reversedAt == null }
            LinkedDebt(l, d, applied)
        } }
        CheckDetailState(c, linked, settlement, movements.find { it.id == settlement?.movementId }, c?.let { graph.db.checkDao().documentIds(it.id).size } ?: 0, x.first, x.second,
            canDelete = c != null && c.status != "DRAFT" && history.isEmpty() && graph.db.checkDao().linkHistoryCount(c.id) == 0)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CheckDetailState())
    fun load(checkId: String) { id.value = checkId }
    fun openAction() { saved["action_key"] = "UI:${UUID.randomUUID()}"; extra.value = false to null }
    fun change(event: CheckEvent, due: LocalDate?, onDone: () -> Unit) {
        val c = state.value.check ?: return
        if (extra.value.first) return
        if (event == CheckEvent.POSTPONE && (due == null || !due.isAfter(graph.clock.today()))) {
            extra.value = false to CheckMessage.FUTURE_ONLY; return
        }
        act("action_key", { k -> graph.ops.changeCheckStatus(k, c.id, c.version, event, due) }, onDone)
    }
    fun confirmPayment() {
        val c = state.value.check ?: return
        act("confirm_${c.id}_${c.version}", { k -> graph.ops.confirmAssumedPayment(k, c.id, c.version) }, {})
    }
    fun deleteCheck(expectedVersion: Int, onDone: () -> Unit) {
        val c = state.value.check ?: return
        act("delete_${c.id}_$expectedVersion", { key ->
            val result = graph.ops.deleteRecordedCheck(key, c.id, expectedVersion)
            if (result is Outcome.Ok) withContext(Dispatchers.IO) { graph.attachments()?.cleanupDeletedCopies() }
            result
        }, onDone)
    }
    fun unlink(linkId: String) = act("unlink_$linkId", { k -> graph.ops.unlinkDebtCheck(k, linkId) }, {})
    private fun act(name: String, block: suspend (String) -> Outcome<OpResult<String>, OpError>, done: () -> Unit) {
        if (extra.value.first) return; extra.value = true to null
        val k = saved.get<String>(name) ?: "UI:${UUID.randomUUID()}".also { saved[name] = it }
        viewModelScope.launch { try {
            when (val r = block(k)) { is Outcome.Ok -> { extra.value = true to null; done() }; is Outcome.Err -> extra.value = true to r.error.checkMessage() }
        } finally { extra.update { false to it.second } } }
    }
}

data class LinkState(val loaded: Boolean = false, val debts: List<DebtEntity> = emptyList(), val checks: List<CheckEntity> = emptyList(),
    val debtId: String? = null, val checkId: String? = null, val covers: Boolean = false, val amount: String = "", val busy: Boolean = false, val message: CheckMessage? = null)
@HiltViewModel
class DebtCheckLinkViewModel @Inject constructor(private val graph: LedgerGraph, private val saved: SavedStateHandle) : ViewModel() {
    private val _state = MutableStateFlow(LinkState()); val state = _state.asStateFlow()
    private val events = Channel<Unit>(Channel.BUFFERED); val done = events.receiveAsFlow()
    fun load(debtId: String?, checkId: String?) {
        if (_state.value.loaded) return
        viewModelScope.launch {
            _state.value = LinkState(true, graph.db.debtDao().all(), graph.db.checkDao().all().filter { it.status != "DRAFT" },
                saved["debt"] ?: debtId, saved["check"] ?: checkId, saved["covers"] ?: false, saved["amount"] ?: "")
        }
    }
    fun selectDebt(id: String) { saved["debt"] = id; _state.update { it.copy(debtId = id, message = null) } }
    fun selectCheck(id: String) { saved["check"] = id; _state.update { it.copy(checkId = id, message = null) } }
    fun setCovers(on: Boolean) { saved["covers"] = on; _state.update { it.copy(covers = on, message = null) } }
    fun setAmount(v: String) { saved["amount"] = v; _state.update { it.copy(amount = v, message = null) } }
    fun link() {
        val s = state.value
        if (s.busy || !s.loaded) return
        val d = s.debts.find { it.id == s.debtId } ?: return
        val c = s.checks.find { it.id == s.checkId } ?: return
        val amount = if (s.covers) when (val r = AmountParser.parse(s.amount, requireNotNull(Currency.fromCode(d.currency)))) {
            is Outcome.Err -> { _state.update { it.copy(message = CheckMessage.AMOUNT) }; return }
            is Outcome.Ok -> r.value
        } else null
        _state.update { it.copy(busy = true, message = null) }
        val k = saved.get<String>("link_key") ?: "UI:${UUID.randomUUID()}".also { saved["link_key"] = it }
        viewModelScope.launch { try {
            when (val r = graph.ops.linkDebtCheck(k, d.id, c.id, if (s.covers) CheckLinkType.COVERS else CheckLinkType.CONTEXT, amount)) {
                is Outcome.Ok -> events.send(Unit)
                is Outcome.Err -> _state.update { it.copy(message = r.error.checkMessage()) }
            }
        } finally { _state.update { it.copy(busy = false) } } }
    }
}
