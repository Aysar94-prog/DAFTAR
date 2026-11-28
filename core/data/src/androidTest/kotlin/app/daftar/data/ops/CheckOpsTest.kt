package app.daftar.data.ops

import app.daftar.domain.check.*
import app.daftar.data.db.*
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.daftar.data.db.AppDatabase
import app.daftar.data.db.DatabaseOpener
import app.daftar.data.db.DatabaseState
import app.daftar.data.db.DbKeyProvider
import app.daftar.data.repository.LedgerRepository
import app.daftar.data.security.KeystoreWrapper
import app.daftar.domain.DomainError
import app.daftar.domain.Outcome
import app.daftar.domain.debt.DebtRules
import app.daftar.domain.debt.DebtStatus
import app.daftar.domain.debt.OriginationType
import app.daftar.domain.metrics.FlowMetrics
import app.daftar.domain.metrics.FlowTotals
import app.daftar.domain.metrics.Period
import app.daftar.domain.money.Currency
import app.daftar.domain.money.Money
import app.daftar.domain.movement.Classification
import app.daftar.domain.movement.Direction
import app.daftar.domain.time.AppClock
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.util.UUID
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** M04-P03: real SQLCipher, confirmation, explicit links, payments, rollback and constraints. */
@RunWith(AndroidJUnit4::class)
class CheckOpsTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val keystore = KeystoreWrapper()
    private val keyFile get() = File(context.noBackupFilesDir, "test-ledger/db.wrapped")
    private lateinit var db: AppDatabase
    private lateinit var ops: FinancialOps
    private lateinit var repo: LedgerRepository
    private var faultAt: String? = null

    private val clock = object : AppClock {
        override fun now(): Instant = LocalDate.of(2026, 10, 13).atTime(10, 0).atZone(zone()).toInstant()
        override fun zone(): ZoneId = ZoneId.of("Asia/Amman")
    }
    private val today = LocalDate.of(2026, 10, 13)
    private val october = Period.month(YearMonth.of(2026, 10))
    private val food = "sys.expense.food"
    private val sales = "sys.income.sales"

    private class InjectedCrash(point: String) : RuntimeException(point)

    private fun reset() {
        context.deleteDatabase(AppDatabase.FILE_NAME)
        keyFile.parentFile?.deleteRecursively()
        keystore.deleteKey(KeystoreWrapper.ALIAS_DB_PASSPHRASE)
    }

    @Before
    fun setUp() = runBlocking {
        reset()
        val dbFile = context.getDatabasePath(AppDatabase.FILE_NAME)
        db = (DatabaseOpener(context, DbKeyProvider(keystore, keyFile, dbFile)).open() as DatabaseState.Ready).database
        ops = FinancialOps(db, clock) { point -> if (point == faultAt) throw InjectedCrash(point) }
        repo = LedgerRepository(db)
        ops.enableCurrency(Currency.JOD, makeDefault = true)
        ops.enableCurrency(Currency.USD, makeDefault = false)
        assertTrue(db.categoryDao().find(sales) != null)
    }

    @After
    fun tearDown() {
        db.close()
        reset()
    }

    private fun key() = "UI:${UUID.randomUUID()}"
    private fun jod(minor: Long) = Money(minor, Currency.JOD)
    private val dao get() = db.checkDao()

    private fun <T> Outcome<OpResult<T>, OpError>.ok(): OpResult<T> {
        assertTrue("expected Ok: $this", this is Outcome.Ok)
        return (this as Outcome.Ok).value
    }
    private fun fields(number: String = "00012", minor: Long = 60000, expense: Boolean = false) = CheckFields(number, jod(minor), today.plusDays(10),
        if (expense) CheckPurpose.EXPENSE else CheckPurpose.OTHER_PAYMENT,
        if (expense) Classification.EXPENSE else Classification.OTHER_OUTFLOW, if (expense) food else null, bankName = "bank")
    private suspend fun draft() = ops.createCheckDraft(key()).ok().value
    private suspend fun active(number: String = UUID.randomUUID().toString(), minor: Long = 60000, expense: Boolean = false): String {
        val id = draft(); ops.activateCheck(key(), id, 1, fields(number, minor, expense)).ok(); return id
    }
    private suspend fun debt(type: OriginationType = OriginationType.CREDIT_PURCHASE) = ops.createDebt(key(), NewDebt(type, "person", jod(100000), today,
        categoryId = if (type.needsCategory) food else null)).ok().value
    private suspend fun five(): List<Long> {
        val t = repo.totals(october)[Currency.JOD]
        return listOf(repo.recordedBalances(today)[Currency.JOD]!!.minor, t?.income?.minor ?: 0,
            t?.principalIn?.minor ?: 0, t?.expense?.minor ?: 0, t?.principalOut?.minor ?: 0)
    }

    @Test fun draftsConfirmationDuplicatesAndOcrIsolation() = runBlocking {
        val id = draft(); assertEquals(emptyList<Long>() + listOf(0L,0L,0L,0L,0L), five())
        dao.insertSuggestion(CheckOcrSuggestionEntity(key(), id, "AMOUNT", "60000", 0.9, key(), 1))
        for (f in listOf(CheckFields(), fields().copy(amount = null), fields().copy(dueDate = null),
            fields().copy(purpose = null), fields().copy(classification = null), fields(expense = true).copy(categoryId = null))) {
            assertTrue(ops.activateCheck(key(), id, 1, f) is Outcome.Err)
            assertEquals("DRAFT", dao.find(id)!!.status)
        }
        val op = key(); ops.activateCheck(op, id, 1, fields()).ok()
        assertTrue(ops.activateCheck(op, id, 1, fields()).ok().replayed)
        assertEquals("00012", dao.find(id)!!.checkNumber)
        assertEquals(1, dao.suggestions(id).size)
        val other = draft(); val duplicateKey = key()
        assertEquals(Outcome.Err(OpError.Rule(DomainError.CheckRule(CheckFailure.DUPLICATE_NUMBER))), ops.activateCheck(duplicateKey, other, 1, fields()))
        assertNull(db.operationLogDao().find(duplicateKey))
        ops.activateCheck(duplicateKey, other, 1, fields(), acknowledgeDuplicate = true).ok()
        assertTrue(ops.activateCheck(key(), id, 1, fields()) is Outcome.Err)
        val unnumbered = draft()
        ops.activateCheck(key(), unnumbered, 1, fields().copy(number = null)).ok()
        val beforeEdit = dao.find(unnumbered)!!
        assertNull(beforeEdit.checkNumber)
        assertEquals(Outcome.Err(OpError.Rule(DomainError.CheckRule(CheckFailure.DUPLICATE_NUMBER))),
            ops.editOpenCheck(key(), unnumbered, beforeEdit.version, fields(), 0))
        val editKey = key()
        val edited = fields("00013", minor = 75_000).copy(bankName = "Bank", payee = "Payee", note = "Note", dueDate = today.plusDays(12))
        ops.editOpenCheck(editKey, unnumbered, beforeEdit.version, edited, reminderOffsets = 1).ok()
        assertTrue(ops.editOpenCheck(editKey, unnumbered, beforeEdit.version, edited, reminderOffsets = 1).ok().replayed)
        assertEquals(beforeEdit.copy(checkNumber = "00013", bankName = "Bank", payee = "Payee", note = "Note",
            version = beforeEdit.version + 1, amountMinor = 75_000, dueDate = today.plusDays(12).toString(),
            dueRevision = beforeEdit.dueRevision + 1, reminderOffsets = 1),
            dao.find(unnumbered))
        assertEquals(today.plusDays(12).toString(), dao.dueDateChanges(unnumbered).single().newDate)
        assertEquals(Outcome.Err(OpError.StaleVersion),
            ops.editOpenCheck(key(), unnumbered, beforeEdit.version, fields("00014"), 0))
        ops.deleteRecordedCheck(key(), unnumbered, beforeEdit.version + 1).ok()
        assertNull(dao.find(unnumbered))
        val replacement = draft()
        ops.activateCheck(key(), replacement, 1, edited).ok()
        assertEquals("00013", dao.find(replacement)?.checkNumber)
        assertEquals(listOf(0L,0L,0L,0L,0L), five())
        ops.payCheckManually(key(), replacement, requireNotNull(dao.find(replacement)).version, today).ok()
        val paid = requireNotNull(dao.find(replacement))
        assertEquals(Outcome.Err(OpError.Rule(DomainError.InconsistentLink)),
            ops.deleteRecordedCheck(key(), replacement, paid.version))
        assertEquals("PAID", dao.find(replacement)?.status)
    }

    @Test fun ae04ae05ae14ae15LinksNeverChangeDebtOrMoney() = runBlocking {
        val borrowed = debt(OriginationType.CASH_BORROWED)
        val c1 = active(minor = 100000)
        ops.linkDebtCheck(key(), borrowed, c1, CheckLinkType.CONTEXT).ok()
        assertEquals(listOf(100000L,0L,100000L,0L,0L), five()) // AE-04
        val credit = debt(); val c2 = active()
        val before = db.debtDao().find(credit)!!
        val linkKey = key(); val link = ops.linkDebtCheck(linkKey, credit, c2, CheckLinkType.COVERS, jod(60000)).ok().value
        assertTrue(ops.linkDebtCheck(linkKey, credit, c2, CheckLinkType.COVERS, jod(60000)).ok().replayed)
        assertEquals(before, db.debtDao().find(credit)) // AE-05
        assertTrue(ops.linkDebtCheck(key(), credit, c2, CheckLinkType.CONTEXT) is Outcome.Err)
        val row = dao.find(c2)!!
        ops.changeCheckStatus(key(), c2, row.version, CheckEvent.POSTPONE, today.plusDays(20), "later").ok()
        assertEquals(1, dao.find(c2)!!.dueRevision); assertEquals(row.originalDueDate, dao.find(c2)!!.originalDueDate)
        assertEquals(before, db.debtDao().find(credit)) // AE-14
        ops.changeCheckStatus(key(), c2, dao.find(c2)!!.version, CheckEvent.CANCEL).ok()
        assertEquals(jod(0), CheckRules.outstanding(CheckStatus.CANCELLED, jod(60000)))
        assertEquals(before, db.debtDao().find(credit)); assertEquals(listOf(100000L,0L,100000L,0L,0L), five()) // AE-15
        ops.unlinkDebtCheck(key(), link).ok(); assertTrue(dao.linksForDebt(credit).isEmpty())
        assertTrue(ops.payCheckManually(key(), c2, dao.find(c2)!!.version, today) is Outcome.Err)
        val c3 = active(); ops.changeCheckStatus(key(), c3, 2, CheckEvent.RETURN).ok()
        assertTrue(ops.changeCheckStatus(key(), c3, 3, CheckEvent.POSTPONE, today) is Outcome.Err)
        val c4 = active()
        assertTrue(ops.linkDebtCheck(key(), credit, c4, CheckLinkType.COVERS, jod(100001)) is Outcome.Err)
        assertTrue(ops.linkDebtCheck(key(), credit, c4, CheckLinkType.COVERS, Money(1, Currency.USD)) is Outcome.Err)
    }

    @Test fun contextLinksAreNavigationEvenForIncompleteDraftAndDifferentCurrency() = runBlocking {
        val d = ops.createDebt(key(), NewDebt(OriginationType.CREDIT_SALE, "person", Money(10000, Currency.USD), today,
            categoryId = sales)).ok().value
        ops.closeDebtManually(key(), d, 1, "closed").ok()
        val before = db.debtDao().find(d)
        val incomplete = draft()
        val link = ops.linkDebtCheck(key(), d, incomplete, CheckLinkType.CONTEXT).ok().value
        assertEquals(before, db.debtDao().find(d)); assertEquals("DRAFT", dao.find(incomplete)!!.status)
        ops.unlinkDebtCheck(key(), link).ok()
        assertTrue(ops.linkDebtCheck(key(), d, incomplete, CheckLinkType.COVERS, Money(1, Currency.USD)) is Outcome.Err)
        val c = active()
        ops.linkDebtCheck(key(), d, c, CheckLinkType.CONTEXT).ok()
        assertTrue(ops.linkDebtCheck(key(), d, c, CheckLinkType.COVERS, Money(1, Currency.USD)) is Outcome.Err)
        assertEquals(before, db.debtDao().find(d))
    }

    @Test fun manualPaymentAndExplicitApplyShareOneMovementAe12() = runBlocking {
        val d = debt(); val c = active(expense = true)
        ops.linkDebtCheck(key(), d, c, CheckLinkType.COVERS, jod(60000)).ok()
        val paymentKey = key(); val m = ops.payCheckManually(paymentKey, c, 2, today).ok().value
        assertTrue(ops.payCheckManually(paymentKey, c, 2, today).ok().replayed)
        assertEquals(100000L, db.debtDao().find(d)!!.remainingCachedMinor)
        assertEquals(listOf(-60000L,0L,0L,60000L,0L), five())
        val applyKey = key(); ops.applyMovementToDebt(applyKey, d, 1, m, jod(60000)).ok()
        assertTrue(ops.applyMovementToDebt(applyKey, d, 1, m, jod(60000)).ok().replayed)
        assertEquals(40000L, db.debtDao().find(d)!!.remainingCachedMinor)
        assertEquals(m, dao.settlements(c).single().movementId)
        assertEquals(m, db.debtDao().settlements(d).single().movementId)
        assertEquals(listOf(-60000L,0L,0L,60000L,0L), five()) // AE-12 incremental five columns = 0
        assertTrue(ops.payCheckManually(key(), c, 3, today) is Outcome.Err)
        assertTrue(ops.reverseMovement(key(), m, 1) is Outcome.Err)
        assertTrue(ops.correctMovement(key(), m, 1, NewMovement(Direction.OUT, Classification.EXPENSE, food, jod(1), today)) is Outcome.Err)
    }

    @Test fun applyNeutralCheckReclassifiesWithoutSecondMovement() = runBlocking {
        val d = debt(OriginationType.CASH_BORROWED); val c = active()
        val m = ops.payCheckManually(key(), c, 2, today).ok().value
        assertTrue(ops.applyMovementToDebt(key(), d, 1, m, jod(60000)) is Outcome.Err)
        ops.applyMovementToDebt(key(), d, 1, m, jod(60000), confirmReclassification = true).ok()
        assertEquals(listOf(40000L,0L,100000L,0L,60000L), five())
        assertEquals(40000L, db.debtDao().find(d)!!.remainingCachedMinor)
    }

    @Test fun crashAfterEveryWriteRollsBackAndSameKeyRetries() = runBlocking {
        suspend fun crash(point: String, op: suspend (String) -> Outcome<OpResult<String>, OpError>) {
            val k = key(); val checksBefore = dao.all(); val moneyBefore = five()
            faultAt = point
            try { op(k); fail("point not reached: $point") } catch (_: InjectedCrash) { } finally { faultAt = null }
            assertNull(db.operationLogDao().find(k)); assertEquals(checksBefore, dao.all()); assertEquals(moneyBefore, five())
            op(k).ok(); assertTrue(op(k).ok().replayed)
        }
        for (point in listOf("check-draft", "operation-log")) crash(point) { ops.createCheckDraft(it) }
        for (point in listOf("check-activated", "operation-log")) {
            val id = draft(); crash(point) { ops.activateCheck(it, id, 1, fields(key())) }
        }
        for (point in listOf("check-due-change", "check-status", "operation-log")) {
            val id = active(); crash(point) { ops.changeCheckStatus(it, id, 2, CheckEvent.POSTPONE, today.plusDays(20)) }
        }
        for (point in listOf("movement", "check-settlement", "check-paid", "operation-log")) {
            val id = active(); crash(point) { ops.payCheckManually(it, id, 2, today) }
        }
        for (point in listOf("check-link", "operation-log")) {
            val d = debt(); val id = active(); crash(point) { ops.linkDebtCheck(it, d, id, CheckLinkType.COVERS, jod(1)) }
        }
        for (point in listOf("check-unlink", "operation-log")) {
            val d = debt(); val id = active(); val l = ops.linkDebtCheck(key(), d, id, CheckLinkType.CONTEXT).ok().value
            crash(point) { ops.unlinkDebtCheck(it, l) }
        }
    }

    @Test fun manualDraftSaveDeleteAreAtomicAndPreserveCurrencyWithoutAmount() = runBlocking {
        for (point in listOf("check-draft-saved", "operation-log")) {
            val id = ops.createCheckDraft(key(), draftCurrency = Currency.USD).ok().value
            assertEquals("USD", dao.find(id)!!.currency)
            val before = dao.find(id); val k = key(); faultAt = point
            try { ops.saveCheckDraft(k, id, 1, CheckFields(number = "0007"), 3, Currency.USD); fail("expected crash") }
            catch (_: InjectedCrash) { } finally { faultAt = null }
            assertEquals(before, dao.find(id)); assertNull(db.operationLogDao().find(k))
            ops.saveCheckDraft(k, id, 1, CheckFields(number = "0007"), 3, Currency.USD).ok()
            assertTrue(ops.saveCheckDraft(k, id, 1, CheckFields(), 0).ok().replayed)
            assertEquals("0007", dao.find(id)!!.checkNumber); assertEquals("USD", dao.find(id)!!.currency)
            assertNull(dao.find(id)!!.amountMinor); assertEquals("DRAFT", dao.find(id)!!.status)
        }
        for (point in listOf("check-draft-suggestions-deleted", "check-draft-deleted", "operation-log")) {
            val id = draft(); dao.insertSuggestion(CheckOcrSuggestionEntity(key(), id, "AMOUNT", "1", 0.8, key(), 1))
            val k = key(); faultAt = point
            try { ops.deleteCheckDraft(k, id, 1); fail("expected crash") } catch (_: InjectedCrash) { } finally { faultAt = null }
            assertNotNull(dao.find(id)); assertEquals(1, dao.suggestions(id).size); assertNull(db.operationLogDao().find(k))
            ops.deleteCheckDraft(k, id, 1).ok(); assertNull(dao.find(id)); assertTrue(dao.suggestions(id).isEmpty())
            assertTrue(ops.deleteCheckDraft(k, id, 1).ok().replayed)
        }
        assertTrue(db.movementDao().all().isEmpty())
    }

    @Test fun draftEditingAndDeletionRejectStaleActiveAndLinkedRecords() = runBlocking {
        val id = ops.createCheckDraft(key(), fields()).ok().value
        ops.saveCheckDraft(key(), id, 1, fields().copy(dueDate = today.plusDays(20)), 0).ok()
        assertTrue(ops.deleteCheckDraft(key(), id, 1) is Outcome.Err)
        ops.activateCheck(key(), id, 2, fields().copy(dueDate = today.plusDays(30))).ok()
        assertEquals(today.plusDays(30).toString(), dao.find(id)!!.originalDueDate)
        assertTrue(ops.saveCheckDraft(key(), id, 3, fields(), 0) is Outcome.Err)
        assertTrue(ops.deleteCheckDraft(key(), id, 3) is Outcome.Err)
        val draft = draft(); val d = debt(); val link = ops.linkDebtCheck(key(), d, draft, CheckLinkType.CONTEXT).ok().value
        assertTrue(ops.deleteCheckDraft(key(), draft, 1) is Outcome.Err)
        ops.unlinkDebtCheck(key(), link).ok()
        assertTrue(ops.deleteCheckDraft(key(), draft, 1) is Outcome.Err) // retain link history
        assertNotNull(dao.find(draft))
    }

    @Test fun documentLinksAreAtomicAndPaymentCopiesThem() = runBlocking {
        val doc = key()
        db.documentDao().insert(DocumentEntity(doc, "CHECK", "image", "image/jpeg", key(), 1, "hash", "TINK", null,
            "IMPORT", null, null, null, 1, null))
        val k = key(); faultAt = "check-document"
        try { ops.createCheckDraft(k, imageDocumentId = doc); fail("expected document crash") }
        catch (_: InjectedCrash) { } finally { faultAt = null }
        assertTrue(dao.all().isEmpty()); assertNull(db.operationLogDao().find(k))
        val c = ops.createCheckDraft(k, imageDocumentId = doc, documentIds = listOf(doc)).ok().value
        assertEquals(listOf(doc), dao.documentIds(c)); assertEquals(doc, dao.find(c)!!.imageDocumentId)
        ops.activateCheck(key(), c, 1, fields()).ok()
        val pay = key(); faultAt = "documents"
        try { ops.payCheckManually(pay, c, 2, today); fail("expected payment document crash") }
        catch (_: InjectedCrash) { } finally { faultAt = null }
        assertEquals("UPCOMING", dao.find(c)!!.status); assertTrue(dao.settlements(c).isEmpty()); assertNull(db.operationLogDao().find(pay))
        val m = ops.payCheckManually(pay, c, 2, today).ok().value
        assertEquals(listOf(doc), db.movementDao().documentIds(m))
        // The archive must find old CHECK imports, canonical imports and reused linked images.
        val template = db.documentDao().find(doc)!!
        val canonical = key(); val reused = key(); val unrelated = key()
        for ((id, kind) in listOf(canonical to "CHECK_IMAGE", reused to "IMAGE", unrelated to "IMAGE")) {
            db.documentDao().insert(template.copy(id = id, kind = kind, privateFileId = key(), sha256 = key()))
        }
        ops.createCheckDraft(key(), imageDocumentId = reused).ok()
        val archive = db.documentDao().search("%", "CHECK_IMAGE", "", "").first().map { it.id }.toSet()
        assertEquals(setOf(doc, canonical, reused), archive)
        assertFalse(archive.contains(unrelated))
        assertEquals(listOf(canonical), db.documentDao().search("%", "CHECK_IMAGE", "", "", true).first().map { it.id })
    }

    private fun imageStack(): app.daftar.data.attachment.AttachmentStack =
        (app.daftar.data.attachment.AttachmentStackFactory.build(db, keystore,
            File(context.noBackupFilesDir, "ocr-test/key"), File(context.noBackupFilesDir, "ocr-test/files"),
            File(context.cacheDir, "ocr-test"), { Long.MAX_VALUE }) as app.daftar.data.security.SecureResult.Success).value

    private fun chequeImage(index: Int = 0): ByteArray {
        val bitmap = android.graphics.Bitmap.createBitmap(1400, 620, android.graphics.Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(bitmap); canvas.drawColor(android.graphics.Color.WHITE)
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.BLACK; textSize = 44f + index % 3 * 3
            typeface = android.graphics.Typeface.create(if (index % 2 == 0) "sans-serif" else "serif", android.graphics.Typeface.NORMAL)
        }
        canvas.drawText("FICTIONAL TEST CHEQUE", 55f, 80f, paint)
        canvas.drawText("Date: 23/11/2026", 55f, 180f, paint)
        canvas.drawText("Amount: USD ${100 + index}.25", 55f + index % 4 * 12, 310f, paint)
        canvas.drawText("Pay: TEST RECIPIENT", 55f, 410f, paint)
        canvas.drawText("Cheque No: 000${1000 + index}", 55f, 530f, paint)
        return java.io.ByteArrayOutputStream().also {
            bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85 + index % 10, it); bitmap.recycle()
        }.toByteArray()
    }

    private suspend fun importImage(stack: app.daftar.data.attachment.AttachmentStack, bytes: ByteArray): String {
        val staged = stack.importService.stage({ bytes.inputStream() }, bytes.size.toLong(), "image/jpeg", "CHECK",
            app.daftar.data.attachment.ImportSource.PHOTO_PICKER) as app.daftar.data.attachment.ImportOutcome.Staged
        return requireNotNull(stack.importService.commit(staged.staged.jobId, "", "CHECK"))
    }

    @Test fun privateChequeSurvivesLostSourceAndDeletionRecoversWithoutDeletingSharedImage() = runBlocking {
        val stack = imageStack(); val source = File(context.cacheDir, "fictional.jpg").apply { writeBytes(chequeImage()) }
        val staged = stack.importService.stage({ source.inputStream() }, source.length(), "image/jpeg", "CHECK",
            app.daftar.data.attachment.ImportSource.PHOTO_PICKER) as app.daftar.data.attachment.ImportOutcome.Staged
        val doc = requireNotNull(stack.importService.commit(staged.staged.jobId, "", "CHECK")); assertTrue(source.delete())
        val a = ops.createCheckDraft(key(), imageDocumentId = doc).ok().value
        val b = ops.createCheckDraft(key(), imageDocumentId = doc).ok().value
        val service = app.daftar.data.ocr.CheckOcrService(db, stack.store)
        service.preview(a)!!.also { assertEquals(1400, it.width); it.recycle() }
        ops.deleteCheckDraft(key(), a, 1).ok(); stack.importService.cleanupDeletedCopies()
        assertNull(db.documentDao().find(doc)!!.deletedAt); assertNotNull(service.preview(b)?.also { it.recycle() })
        for (point in listOf("check-draft-suggestions-deleted", "check-draft-links-deleted", "check-draft-deleted", "check-draft-document-deleted", "operation-log")) {
            val k = key(); faultAt = point
            try { ops.deleteCheckDraft(k, b, 1); fail("point not reached") } catch (_: InjectedCrash) { } finally { faultAt = null }
            assertNotNull(dao.find(b)); assertNull(db.documentDao().find(doc)!!.deletedAt); assertNull(db.operationLogDao().find(k))
        }
        ops.deleteCheckDraft(key(), b, 1).ok(); assertNotNull(db.documentDao().find(doc)!!.deletedAt)
        // Simulate interruption after database commit, before ciphertext cleanup.
        stack.importService.recover()
        assertTrue(stack.store.openForRead(db.documentDao().find(doc)!!.privateFileId) is app.daftar.data.attachment.StoreResult.Failed)
        assertTrue(ops.createCheckDraft(key(), imageDocumentId = doc) is Outcome.Err)
        val failed = stack.importService.stage({ "invalid image".byteInputStream() }, null, "image/jpeg", "CHECK",
            app.daftar.data.attachment.ImportSource.CAMERA)
        assertTrue(failed is app.daftar.data.attachment.ImportOutcome.Failed); assertTrue(dao.all().isEmpty())
    }

    @Test fun bundledOcrExtractsAmountsFromThirtyFictionalChequesWithFallbackDisabledAndNoConfirmedWrites() = runBlocking {
        app.daftar.data.ocr.OcrEngine.initialize(context)
        val apiSettings = app.daftar.data.ocr.OcrSpaceSettingsStore(context, keystore).read()
        assertFalse(apiSettings.enabled || apiSettings.configured)
        val stack = imageStack(); var matches = 0
        for (index in 0 until 30) {
            val doc = importImage(stack, chequeImage(index))
            val id = ops.createCheckDraft(key(), imageDocumentId = doc, draftCurrency = Currency.USD).ok().value
            val before = dao.find(id)
            val review = requireNotNull(app.daftar.data.ocr.CheckOcrService(db, stack.store).run(id, Currency.USD))
            if (review.suggestions.any { it.field == "AMOUNT" && it.suggestedValue == "${100 + index}.25" }) matches++
            assertTrue("Date missing for fictional cheque $index: ${review.suggestions}",
                review.suggestions.any { it.field == "DUE_DATE" && it.suggestedValue == "2026-11-23" })
            assertEquals(before, dao.find(id)); assertTrue(db.movementDao().all().isEmpty())
            assertEquals(review.suggestions, dao.suggestions(id)); review.bitmap.recycle()
        }
        assertTrue("Amount matches $matches/30; requires >=24", matches >= 24)
        val id = dao.all().first().id
        ops.activateCheck(key(), id, 1, fields()).ok()
        val before = dao.find(id); val suggestions = dao.suggestions(id)
        assertNull(app.daftar.data.ocr.CheckOcrService(db, stack.store).run(id, Currency.USD))
        assertEquals(before, dao.find(id)); assertEquals(suggestions, dao.suggestions(id))
    }

    @Test fun remoteOcrFallbackReceivesOnlyDetectedAmountRegionAfterLocalReadsFail() = runBlocking {
        app.daftar.data.ocr.OcrEngine.initialize(context)
        assertEquals("3570", app.daftar.data.ocr.OcrSpaceFallback.parseAmount(
            "{\"ParsedResults\":[{\"ParsedText\":\"NIS-3570-\"}],\"IsErroredOnProcessing\":false}"))
        assertNull(app.daftar.data.ocr.OcrSpaceFallback.parseAmount(
            "{\"ParsedResults\":[{\"ParsedText\":\"3570\"}],\"IsErroredOnProcessing\":true}"))
        val apiSettings = app.daftar.data.ocr.OcrSpaceSettingsStore(context, keystore)
        apiSettings.clearApiKey()
        assertFalse(apiSettings.read().enabled || apiSettings.read().configured)
        assertTrue(apiSettings.saveApiKey("local-test-api-key"))
        assertTrue(apiSettings.read().configured)
        assertFalse(apiSettings.read().enabled)
        assertTrue(apiSettings.setEnabled(true))
        assertTrue(apiSettings.read().enabled)
        val encryptedSettings = File(context.noBackupFilesDir, "ocr_space_settings.bin").readBytes()
        assertFalse(encryptedSettings.toString(Charsets.ISO_8859_1).contains("local-test-api-key"))
        assertTrue(apiSettings.clearApiKey())
        val image = android.graphics.Bitmap.createBitmap(800, 400, android.graphics.Bitmap.Config.ARGB_8888)
        val pixels = IntArray(800 * 400) { android.graphics.Color.WHITE }
        for (y in 170 until 240) for (x in 250 until 530) {
            pixels[y * 800 + x] = android.graphics.Color.rgb(130, 210, 225)
        }
        image.setPixels(pixels, 0, 800, 0, 0, 800, 400)
        var uploadedSize: Pair<Int, Int>? = null
        try {
            val lines = app.daftar.data.ocr.OcrEngine.recognizeCheck(image) { crop ->
                uploadedSize = crop.width to crop.height
                "1234"
            }
            assertTrue(lines.any { it.amountRegion && it.text == "1234" })
            assertNotNull(uploadedSize)
            assertTrue(uploadedSize!!.first < image.width && uploadedSize!!.second < image.height)
            assertTrue("Expected the detected cyan field crop, got $uploadedSize", uploadedSize!!.first in 280..300 && uploadedSize!!.second in 70..90)
        } finally { image.recycle() }
    }

    @Test fun decodeDownsamplesAndHonorsExifAndManualRotation() {
        val bitmap = android.graphics.Bitmap.createBitmap(4200, 2400, android.graphics.Bitmap.Config.ARGB_8888)
        val file = File(context.cacheDir, "exif-test.jpg")
        file.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, it) }; bitmap.recycle()
        android.media.ExifInterface(file.path).apply {
            setAttribute(android.media.ExifInterface.TAG_ORIENTATION, "6"); saveAttributes()
        }
        val decoded = app.daftar.data.ocr.OcrEngine.decode(file.readBytes())
        assertTrue(maxOf(decoded.width, decoded.height) <= 2048); assertTrue(decoded.height > decoded.width); decoded.recycle()
        val rotated = app.daftar.data.ocr.OcrEngine.decode(file.readBytes(), 90)
        assertTrue(rotated.width > rotated.height); rotated.recycle(); file.delete()
        try { app.daftar.data.ocr.OcrEngine.decode(byteArrayOf(1, 2)); fail("invalid image accepted") } catch (_: IllegalArgumentException) { }
    }

    @Test fun sqliteRefusesIncompleteActivationAndInvalidSettlementsAndLinks() = runBlocking {
        fun refuses(sql: String) { try { db.openHelper.writableDatabase.execSQL(sql); fail("trigger accepted $sql") } catch (_: Exception) { } }
        val draft = draft()
        refuses("UPDATE check_instrument SET status='UPCOMING' WHERE id='$draft'")
        val c = active(); val d = debt()
        val sql = db.openHelper.writableDatabase
        for (event in listOf("INSERT", "UPDATE")) {
            val name = "check_fields_${event.lowercase()}"
            sql.execSQL("DROP TRIGGER IF EXISTS $name")
            sql.execSQL("CREATE TRIGGER $name BEFORE $event ON check_instrument WHEN NEW.status <> 'DRAFT' AND NEW.check_number IS NULL BEGIN SELECT RAISE(ABORT, 'legacy required number'); END")
        }
        Triggers.apply(sql)
        sql.execSQL("UPDATE check_instrument SET check_number=NULL WHERE id='$c'")
        assertNull(dao.find(c)!!.checkNumber)
        for (assignment in listOf("check_number=' '", "amount_minor=NULL", "amount_minor=0", "currency=NULL",
            "due_date=NULL", "due_date='bad'", "purpose=NULL", "classification=NULL", "confirmed_at=NULL", "classification='INCOME'")) {
            refuses("UPDATE check_instrument SET $assignment WHERE id='$c'")
        }
        refuses("UPDATE check_instrument SET status='PAID' WHERE id='$c'")
        val l = ops.linkDebtCheck(key(), d, c, CheckLinkType.COVERS, jod(60000)).ok().value
        refuses("UPDATE debt_check_link SET overlap_amount_minor=1 WHERE id='$l'")
        refuses("DELETE FROM debt_check_link WHERE id='$l'")
        refuses("INSERT INTO debt_check_link VALUES ('bad','$d','$c','COVERS',60001,1,NULL,'bad')")
        val invalidC = active()
        val manual = ops.recordMovement(key(), NewMovement(Direction.OUT, Classification.OTHER_OUTFLOW, null, jod(60000), today)).ok().value
        refuses("INSERT INTO check_settlement VALUES ('wrong-source','$invalidC','$manual',60000,0,1,NULL,'wrong-source')")
        val m = ops.payCheckManually(key(), c, 2, today).ok().value
        val s = dao.settlements(c).single()
        refuses("UPDATE check_settlement SET amount_minor=1 WHERE id='${s.id}'")
        refuses("DELETE FROM check_settlement WHERE id='${s.id}'")
        refuses("UPDATE check_instrument SET amount_minor=1 WHERE id='$c'")
        val obl = ops.createObligation(key(), NewObligation(app.daftar.domain.obligation.ObligationType.BILL, "bill", jod(60000), food, today)).ok().value
        refuses("INSERT INTO obligation_settlement VALUES ('bad','$obl','$m',60000,1,NULL,'bad')")
        val c2 = active(expense = true)
        val paid = ops.payObligation(obl, 0, 1, jod(60000), today).ok().value
        refuses("INSERT INTO check_settlement VALUES ('bad','$c2','$paid',60000,0,1,NULL,'bad')")
        refuses("INSERT INTO check_ocr_suggestion VALUES ('bad','$c','AMOUNT','1',0.9,'run',1)")
    }
}
