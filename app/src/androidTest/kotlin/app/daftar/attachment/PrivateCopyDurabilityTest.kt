package app.daftar.attachment

import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.daftar.data.attachment.AttachmentStack
import app.daftar.data.attachment.AttachmentStackFactory
import app.daftar.data.attachment.DocumentMediaType
import app.daftar.data.attachment.ImportError
import app.daftar.data.attachment.ImportOutcome
import app.daftar.data.attachment.ImportSource
import app.daftar.data.attachment.StoreResult
import app.daftar.data.db.AppDatabase
import app.daftar.data.db.DatabaseOpener
import app.daftar.data.db.DatabaseState
import app.daftar.data.db.DbKeyProvider
import app.daftar.data.db.ImportJobEntity
import app.daftar.data.db.ImportState
import app.daftar.data.security.KeystoreWrapper
import app.daftar.data.security.SecureResult
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.util.UUID
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.flow.first
import app.daftar.data.ops.*
import app.daftar.data.attachment.DocumentFiles
import app.daftar.domain.Outcome
import app.daftar.domain.money.Currency
import app.daftar.domain.money.Money
import app.daftar.domain.movement.*
import app.daftar.domain.check.*
import app.daftar.domain.time.SystemAppClock
import java.time.LocalDate

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** M01-P03-T04: TC-DOC-01..03, 06 plus duplicates, PDF and camera capture, on a real device. */
@RunWith(AndroidJUnit4::class)
class PrivateCopyDurabilityTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val keystore = KeystoreWrapper()
    // Application workers may open/recover the real ledger while instrumentation is starting.
    // Keep the durability fixture private, while restart() still reopens its persisted state.
    private val fixtureRoot = File(context.cacheDir, "private-copy-test-${UUID.randomUUID()}")
    private val fixtureContext = object : ContextWrapper(context) {
        override fun getApplicationContext(): Context = this
        override fun getDatabasePath(name: String): File =
            File(fixtureRoot, "databases/$name").also { it.parentFile!!.mkdirs() }
    }
    private val attachmentsRoot get() = File(fixtureRoot, "attachments")
    private lateinit var db: AppDatabase
    private lateinit var stack: AttachmentStack

    /** Builds the whole stack from persisted state only — what a fresh process would do. */
    private fun openStack() {
        val dbFile = fixtureContext.getDatabasePath(AppDatabase.FILE_NAME)
        val state = DatabaseOpener(fixtureContext, DbKeyProvider(keystore, File(fixtureRoot, "db.wrapped"), dbFile)).open()
        db = (state as DatabaseState.Ready).database
        stack = (AttachmentStackFactory.build(db, keystore, File(fixtureRoot, "attachments.wrapped"), attachmentsRoot,
            File(context.cacheDir, "render")) as SecureResult.Success).value
    }

    private fun restart() {
        db.close()
        openStack()
    }

    @Before fun setUp() = openStack()
    @After fun tearDown() {
        db.close()
        fixtureRoot.deleteRecursively()
    }

    private fun jpegBytes(color: Int = Color.rgb(20, 120, 200)): ByteArray {
        val bmp = Bitmap.createBitmap(120, 80, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
        return ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
    }

    private fun pdfBytes(): ByteArray {
        val doc = PdfDocument()
        repeat(2) { i ->
            val page = doc.startPage(PdfDocument.PageInfo.Builder(300, 400, i + 1).create())
            page.canvas.drawText("Daftar test ${i + 1}", 40f, 60f, Paint())
            doc.finishPage(page)
        }
        return ByteArrayOutputStream().also { doc.writeTo(it); doc.close() }.toByteArray()
    }

    /** A content:// "gallery original" that can be deleted after import. */
    private fun createGalleryOriginal(bytes: ByteArray): Pair<Uri, () -> Unit> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "daftar_test_${UUID.randomUUID()}.jpg")
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/DaftarTest")
            }
            val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)!!
            context.contentResolver.openOutputStream(uri)!!.use { it.write(bytes) }
            return uri to { context.contentResolver.delete(uri, null, null) }
        }
        // API 26–28: inserting into MediaStore needs a storage permission the app does not hold,
        // so a content:// URI from a separate shared file stands in for the gallery original.
        val shareDir = File(context.cacheDir, "share").also { it.mkdirs() }
        val file = File(shareDir, "original_${UUID.randomUUID()}.jpg").apply { writeBytes(bytes) }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
        return uri to { file.delete() }
    }

    private suspend fun importFrom(source: ContentSource, kind: String = "IMAGE"): String {
        val outcome = stack.importService.stage(source::open, source.declaredSize, source.declaredMediaType, kind, ImportSource.PHOTO_PICKER)
        assertTrue("expected Staged, got $outcome", outcome is ImportOutcome.Staged)
        val staged = (outcome as ImportOutcome.Staged).staged
        return stack.importService.commit(staged.jobId, title = "receipt")!!
    }

    // TC-DOC-01: delete the gallery original, lose access, restart -> the stored copy still opens.
    @Test
    fun galleryOriginalDeletionDoesNotAffectStoredCopy() = runTest {
        val original = jpegBytes()
        val (uri, deleteOriginal) = createGalleryOriginal(original)
        val documentId = importFrom(ContentSource(context.contentResolver, uri))

        deleteOriginal()
        val sourceGone = runCatching { context.contentResolver.openInputStream(uri)?.use { it.read() } }
        assertTrue("original must be unreadable now", sourceGone.isFailure || sourceGone.getOrNull() == null)

        restart()
        val doc = db.documentDao().find(documentId)!!
        assertEquals(StoreResult.Ok(Unit), stack.store.verifyStored(doc.privateFileId, doc.sizeBytes, doc.sha256))
        val decoded = (stack.store.openForRead(doc.privateFileId) as StoreResult.Ok).value.use { BitmapFactory.decodeStream(it) }
        assertNotNull(decoded)
        assertEquals(120, decoded.width)
    }

    // TC-DOC-06: no source URI or external path is persisted anywhere in the database.
    @Test
    fun noSourceUriIsPersisted() = runTest {
        val (uri, deleteOriginal) = createGalleryOriginal(jpegBytes())
        importFrom(ContentSource(context.contentResolver, uri))
        deleteOriginal()
        // Full URI and path markers only: a bare MediaStore id (e.g. "31") also occurs by chance in UUIDs/hashes.
        val needles = listOf("content://", "/storage/", "/sdcard", uri.toString())
        for (table in listOf("document", "import_job", "audit_event", "operation_log")) {
            db.openHelper.readableDatabase.query("SELECT * FROM $table").use { c ->
                while (c.moveToNext()) for (i in 0 until c.columnCount) {
                    val v = if (c.getType(i) == android.database.Cursor.FIELD_TYPE_STRING) c.getString(i) else continue
                    needles.forEach { n -> assertFalse("$table contains a source reference", v.contains(n)) }
                }
            }
        }
    }

    // TC-DOC-03: corrupt / unsupported files fail clearly and leave no document or staging file.
    @Test
    fun corruptAndUnsupportedFilesAreRejected() = runTest {
        val truncatedJpeg = jpegBytes().copyOf(40) // valid header, undecodable body
        val notADocument = "hello, this is text".toByteArray()
        val r1 = stack.importService.stage({ ByteArrayInputStream(truncatedJpeg) }, null, "image/jpeg", "IMAGE", ImportSource.PHOTO_PICKER)
        val r2 = stack.importService.stage({ ByteArrayInputStream(notADocument) }, null, "image/jpeg", "IMAGE", ImportSource.PHOTO_PICKER)
        assertEquals(ImportOutcome.Failed(ImportError.CORRUPT), r1)
        assertEquals(ImportOutcome.Failed(ImportError.UNSUPPORTED_TYPE), r2)
        assertEquals(0, db.documentDao().count())
        assertTrue(stack.store.stagingDir.listFiles()!!.isEmpty())
    }

    @Test
    fun unreadableSourceFailsWithoutDocument() = runTest {
        val r = stack.importService.stage({ throw FileNotFoundException("revoked") }, null, null, "IMAGE", ImportSource.PHOTO_PICKER)
        assertEquals(ImportOutcome.Failed(ImportError.SOURCE_UNREADABLE), r)
        assertEquals(0, db.documentDao().count())
    }

    // TC-DOC-02: interruption at every protocol state is recovered on the next start.
    @Test
    fun interruptedImportsAreRecoveredAtStartup() = runTest {
        val jobs = db.importJobDao()
        val now = System.currentTimeMillis()
        fun job(id: String, state: ImportState) = ImportJobEntity(id, state.name, null, null, null, null, null, null, null,
            "IMAGE", ImportSource.PHOTO_PICKER.name, null, null, null, now, now)

        // PENDING with a stray staging file
        jobs.insert(job("pending", ImportState.PENDING))
        // STAGED: copy written, crash before verification
        val s1 = (stack.store.stage(ByteArrayInputStream(jpegBytes()), null) as StoreResult.Ok).value
        jobs.insert(job("staged", ImportState.PENDING))
        jobs.setStaged("staged", ImportState.STAGED.name, s1.stagingFile.name, s1.privateFileId, s1.sizeBytes, s1.sha256Hex, null, null, now)
        // VERIFIED: crash before promotion
        val s2 = (stack.store.stage(ByteArrayInputStream(jpegBytes(Color.RED)), null) as StoreResult.Ok).value
        jobs.insert(job("verified", ImportState.PENDING))
        jobs.setStaged("verified", ImportState.VERIFIED.name, s2.stagingFile.name, s2.privateFileId, s2.sizeBytes, s2.sha256Hex, DocumentMediaType.JPEG.mime, null, now)
        // PROMOTED: crash after rename, before the document row
        val s3 = (stack.store.stage(ByteArrayInputStream(jpegBytes(Color.GREEN)), null) as StoreResult.Ok).value
        stack.store.promote(s3)
        jobs.insert(job("promoted", ImportState.PENDING))
        jobs.setStaged("promoted", ImportState.PROMOTED.name, s3.stagingFile.name, s3.privateFileId, s3.sizeBytes, s3.sha256Hex, DocumentMediaType.JPEG.mime, null, now)
        // PROMOTED but the stored file is damaged
        val s4 = (stack.store.stage(ByteArrayInputStream(jpegBytes(Color.BLACK)), null) as StoreResult.Ok).value
        stack.store.promote(s4)
        stack.store.storeFile(s4.privateFileId).writeBytes(ByteArray(64))
        jobs.insert(job("promoted_bad", ImportState.PENDING))
        jobs.setStaged("promoted_bad", ImportState.PROMOTED.name, s4.stagingFile.name, s4.privateFileId, s4.sizeBytes, s4.sha256Hex, DocumentMediaType.JPEG.mime, null, now)

        restart() // new process
        stack.importService.recover()
        val jobsAfter = db.importJobDao() // the old DAO belongs to the closed database

        assertEquals(ImportState.FAILED.name, jobsAfter.find("pending")!!.state)
        assertEquals(ImportState.FAILED.name, jobsAfter.find("staged")!!.state)
        assertFalse(s1.stagingFile.exists())
        assertEquals(ImportState.COMMITTED.name, jobsAfter.find("verified")!!.state)
        assertEquals(ImportState.COMMITTED.name, jobsAfter.find("promoted")!!.state)
        assertEquals(ImportState.FAILED.name, jobsAfter.find("promoted_bad")!!.state)
        assertFalse(stack.store.exists(s4.privateFileId))
        // Every committed document points to an intact private copy; nothing dangles.
        assertEquals(2, db.documentDao().count())
        for (id in db.documentDao().allPrivateFileIds()) assertTrue(stack.store.exists(id))
        assertTrue(stack.store.stagingDir.listFiles()!!.isEmpty())
        assertTrue(jobsAfter.unfinished().isEmpty())
    }

    // FR-DOC-06: the same content imported twice is reported as a duplicate of the first document.
    @Test
    fun duplicateImportIsDetected() = runTest {
        val bytes = jpegBytes()
        val first = importFrom(ContentSource(context.contentResolver, createGalleryOriginal(bytes).first))
        val second = stack.importService.stage({ ByteArrayInputStream(bytes) }, null, null, "IMAGE", ImportSource.PHOTO_PICKER)
        val staged = (second as ImportOutcome.Staged).staged
        assertEquals(first, staged.duplicateOfDocumentId)
        stack.importService.discard(staged.jobId) // user chose "link existing"
        assertEquals(1, db.documentDao().count())
        assertTrue(stack.store.stagingDir.listFiles()!!.isEmpty())
    }

    @Test
    fun pdfImportRecordsPageCount() = runTest {
        val outcome = stack.importService.stage({ ByteArrayInputStream(pdfBytes()) }, null, "application/pdf", "PDF", ImportSource.DOCUMENT_PICKER)
        val staged = (outcome as ImportOutcome.Staged).staged
        assertEquals(DocumentMediaType.PDF, staged.mediaType)
        assertEquals(2, staged.pageCount)
        val id = stack.importService.commit(staged.jobId, "contract")!!
        assertEquals(2, db.documentDao().find(id)!!.pageCount)
        assertTrue(File(context.cacheDir, "render").listFiles().orEmpty().isEmpty()) // no plaintext left behind
    }

    // ADR-017: the camera writes to a private capture file; it is deleted right after import.
    @Test
    fun cameraCaptureIsImportedAndPlaintextRemoved() = runTest {
        val target = CaptureTarget.create(context)
        assertTrue(target.uri.toString().startsWith("content://${context.packageName}.files/"))
        target.file.writeBytes(jpegBytes()) // stands in for the camera app writing via the URI
        val outcome = stack.importService.stage({ target.file.inputStream() }, target.file.length(), "image/jpeg", "CHECK_IMAGE", ImportSource.CAMERA)
        target.delete()
        val id = stack.importService.commit((outcome as ImportOutcome.Staged).staged.jobId, "check")!!
        assertFalse(target.file.exists())
        assertNotNull(db.documentDao().find(id))
        assertNull(File(attachmentsRoot, "capture").listFiles()?.firstOrNull())
    }
    private fun key()="UI:${UUID.randomUUID()}"
    private fun ops()=FinancialOps(db,SystemAppClock)
    private fun <T> Outcome<OpResult<T>,OpError>.ok():T {
        assertTrue("Expected successful operation: $this",this is Outcome.Ok)
        return (this as Outcome.Ok).value.value
    }
    private suspend fun movement():String {
        val ops=ops();ops.enableCurrency(Currency.JOD,true)
        return ops.recordMovement(key(),NewMovement(Direction.OUT,Classification.EXPENSE,"sys.expense.food",Money(1000,Currency.JOD),LocalDate.now())).ok()
    }
    private suspend fun image():String {
        val result=stack.importService.stage({ByteArrayInputStream(jpegBytes())},null,"image/jpeg","IMAGE",ImportSource.PHOTO_PICKER) as ImportOutcome.Staged
        return stack.importService.commit(result.staged.jobId,"receipt")!!
    }
    @Test fun duplicateChoicesAndManyToManyKeepOnlyExplicitCopies()=runTest {
        val first=image();val a=movement();val b=movement();val op=key()
        ops().linkDocument(op,first,"MOVEMENT",a,true).ok()
        assertTrue((ops().linkDocument(op,first,"MOVEMENT",a,true) as Outcome.Ok).value.replayed)
        val duplicate=stack.importService.stage({ByteArrayInputStream(jpegBytes())},null,null,"IMAGE",ImportSource.PHOTO_PICKER) as ImportOutcome.Staged
        assertEquals(first,duplicate.staged.duplicateOfDocumentId)
        stack.importService.discard(duplicate.staged.jobId)
        ops().linkDocument(key(),first,"MOVEMENT",b,true).ok()
        assertEquals(2,db.documentDao().links(first).size)
        assertEquals(1,stack.store.storeDir.listFiles()!!.size)
        val separate=stack.importService.stage({ByteArrayInputStream(jpegBytes())},null,null,"IMAGE",ImportSource.PHOTO_PICKER) as ImportOutcome.Staged
        val second=stack.importService.commit(separate.staged.jobId,"separate")!!
        assertTrue(first!=second);assertEquals(2,stack.store.storeDir.listFiles()!!.size)
        ops().linkDocument(key(),first,"MOVEMENT",b,false).ok()
        assertNull(db.documentDao().find(first)!!.deletedAt)
    }
    @Test fun archiveSearchFiltersAndUnlinkedReactToLinks()=runTest {
        val id=image();val other=image();val m=movement()
        ops().updateDocument(key(),id,"RECEIPT","إيصال","2026-10-14","unique needle").ok()
        val dao=db.documentDao()
        dao.ocrText(other,"searchable OCR")
        assertEquals(listOf(other),dao.search("%searchable%","","","").first().map {it.id})
        assertEquals(listOf(id),dao.search("%needle%","RECEIPT","2026-10-01","2026-10-31").first().map {it.id})
        assertTrue(dao.search("%needle%","PDF","","").first().isEmpty())
        assertTrue(dao.search("%needle%","","2026-11-01","").first().isEmpty())
        ops().linkDocument(key(),id,"MOVEMENT",m,true).ok()
        assertFalse(dao.search("%","","","",true).first().any {it.id==id})
        assertTrue(dao.search("%","","","",true).first().any {it.id==other})
        ops().linkDocument(key(),id,"MOVEMENT",m,false).ok()
        assertTrue(dao.search("%","","","",true).first().any {it.id==id})
    }
    @Test fun tamperingShowsReadFailureWithoutChangingFinancialRecord()=runTest {
        val id=image();val m=movement();ops().linkDocument(key(),id,"MOVEMENT",m,true).ok()
        val row=db.documentDao().find(id)!!;val before=db.movementDao().find(m)
        java.io.RandomAccessFile(stack.store.storeFile(row.privateFileId),"rw").use {f->f.seek(f.length()/2);val x=f.read();f.seek(f.filePointer-1);f.write(x xor 1)}
        assertTrue(runCatching {DocumentFiles(stack.store,context.cacheDir).image(row)}.isFailure)
        assertEquals(before,db.movementDao().find(m));assertNull(db.documentDao().find(id)!!.deletedAt)
    }
    @Test fun pdfPagesHaveNoPlaintextAfterRenderingAndSharingExpires()=runTest {
        val staged=(stack.importService.stage({ByteArrayInputStream(pdfBytes())},null,null,"PDF",ImportSource.DOCUMENT_PICKER) as ImportOutcome.Staged).staged
        val row=db.documentDao().find(stack.importService.commit(staged.jobId,"contract")!!)!!
        val files=DocumentFiles(stack.store,context.cacheDir)
        for(page in 0..1) {val bitmap=files.image(row,page);assertTrue(bitmap.width>0);bitmap.recycle()}
        assertTrue(File(context.cacheDir,"render").listFiles().orEmpty().isEmpty())
        val share=File(context.cacheDir,"share/test-${UUID.randomUUID()}.pdf").also {it.parentFile!!.mkdirs()}
        files.copyVerified(row,share);assertTrue(share.length()>0)
        val uri=FileProvider.getUriForFile(context,"${context.packageName}.files",share)
        assertEquals("content",uri.scheme)
        files.maintain(db,System.currentTimeMillis()+3_600_001L)
        assertFalse(share.exists());assertTrue(stack.store.exists(row.privateFileId))
    }
    @Test fun deleteShowsAllLinksProtectsActiveImageAndPreservesReversedDocument()=runTest {
        val id=image();val a=movement();val b=movement();val ops=ops()
        ops.linkDocument(key(),id,"MOVEMENT",a,true).ok();ops.linkDocument(key(),id,"MOVEMENT",b,true).ok()
        ops.reverseMovement(key(),a,db.movementDao().find(a)!!.version).ok()
        assertEquals(2,db.documentDao().links(id).size);assertNull(db.documentDao().find(id)!!.deletedAt)
        val check=ops.createCheckDraft(key(),imageDocumentId=id).ok()
        val purpose=CheckPurpose.OTHER_PAYMENT
        ops.activateCheck(key(),check,1,CheckFields("001",Money(1000,Currency.JOD),LocalDate.now().plusDays(1),purpose,purpose.classification)).ok()
        assertTrue(ops.deleteDocument(key(),id) is Outcome.Err)
        assertTrue(runCatching {db.documentDao().markDeleted(id,System.currentTimeMillis())}.isFailure)
        ops.changeCheckStatus(key(),check,db.checkDao().find(check)!!.version,CheckEvent.CANCEL).ok()
        val before=db.movementDao().all()
        ops.deleteDocument(key(),id).ok();assertTrue(db.documentDao().links(id).isEmpty());assertNotNull(db.documentDao().find(id)!!.deletedAt)
        stack.importService.cleanupDeletedCopies();assertFalse(stack.store.exists(db.documentDao().find(id)!!.privateFileId))
        assertEquals(before,db.movementDao().all())
    }
    @Test fun deletionFaultsRollBackAndMaintenanceKeepsCommittedUnlinkedFiles()=runTest {
        val id=image();val m=movement();ops().linkDocument(key(),id,"MOVEMENT",m,true).ok()
        val points=listOf("document-image-detach","document-detach-movement_document","document-detach-obligation_document","document-detach-debt_document","document-detach-check_document","document-deleted","document-audit","operation-log")
        for(point in points) {
            val key=key();val faulty=FinancialOps(db,SystemAppClock){if(it==point)throw IllegalStateException("TEST")}
            assertTrue(runCatching {faulty.deleteDocument(key,id)}.isFailure)
            assertNull(db.documentDao().find(id)!!.deletedAt);assertEquals(1,db.documentDao().links(id).size)
            assertNull(db.operationLogDao().find(key))
        }
        val old=System.currentTimeMillis()-86_400_001L
        val orphan=File(stack.store.storeDir,UUID.randomUUID().toString()).apply {writeText("orphan");setLastModified(old)}
        val recent=File(stack.store.storeDir,UUID.randomUUID().toString()).apply {writeText("recent")}
        val committed=db.documentDao().find(id)!!
        stack.store.storeFile(committed.privateFileId).setLastModified(old)
        DocumentFiles(stack.store,context.cacheDir).maintain(db,System.currentTimeMillis())
        assertFalse(orphan.exists());assertTrue(recent.exists());assertTrue(stack.store.exists(committed.privateFileId))
    }

}
