package app.daftar.data.backup

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.daftar.data.attachment.PrivateFileStore
import app.daftar.data.db.AppDatabase
import app.daftar.data.ops.FinancialOps
import app.daftar.data.ops.NewMovement
import app.daftar.data.ops.NewDebt
import app.daftar.data.ops.NewObligation
import app.daftar.data.ops.OpResult
import app.daftar.data.ops.OpError
import app.daftar.domain.debt.OriginationType
import app.daftar.domain.check.CheckFields
import app.daftar.domain.check.CheckPurpose
import app.daftar.domain.check.CheckLinkType
import app.daftar.domain.obligation.ObligationType
import app.daftar.data.repository.LedgerRepository
import app.daftar.domain.Outcome
import app.daftar.domain.metrics.Period
import app.daftar.domain.money.Currency
import app.daftar.domain.money.Money
import app.daftar.domain.movement.Classification
import app.daftar.domain.movement.Direction
import app.daftar.domain.time.AppClock
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.StreamingAead
import com.google.crypto.tink.streamingaead.PredefinedStreamingAeadParameters
import com.google.crypto.tink.streamingaead.StreamingAeadConfig
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RestoreTableLoaderTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var root: File
    private lateinit var original: AppDatabase
    private lateinit var candidate: AppDatabase
    private lateinit var workspace: RestoreWorkspace
    private lateinit var store: PrivateFileStore
    private val phrase get() = "private restore test phrase".toCharArray()
    private var instant = Instant.parse("2026-10-14T10:00:00Z")
    private val clock = object : AppClock {
        override fun now() = instant
        override fun zone() = ZoneId.of("UTC")
    }
    @Before fun setup(): Unit = runBlocking {
        System.loadLibrary("sqlcipher")
        root = File(context.cacheDir, "restore-loader-${UUID.randomUUID()}").also { it.mkdirs() }
        original = Room.databaseBuilder(context, AppDatabase::class.java, File(root, "original.db").absolutePath)
            .openHelperFactory(SupportOpenHelperFactory(ByteArray(32) { 1 })).addCallback(AppDatabase.SchemaCallback).build()
        val ops = FinancialOps(original, clock)
        ops.enableCurrency(Currency.JOD, true)
        assertTrue(ops.recordMovement("UI:${UUID.randomUUID()}", NewMovement(Direction.IN, Classification.INCOME,
            "sys.income.salary", Money(123456, Currency.JOD), LocalDate.of(2026,10,14))) is Outcome.Ok)
        StreamingAeadConfig.register()
        val aead = KeysetHandle.generateNew(PredefinedStreamingAeadParameters.AES256_GCM_HKDF_4KB)
            .getPrimitive(RegistryConfiguration.get(), StreamingAead::class.java)
        store = PrivateFileStore(File(root, "files"), aead)
        workspace = RestoreWorkspace.create(context)
        candidate = Room.databaseBuilder(context, AppDatabase::class.java, workspace.databaseFile.absolutePath)
            .openHelperFactory(SupportOpenHelperFactory(ByteArray(32) { 7 })).build()
        candidate.openHelper.writableDatabase
    }
    @After fun cleanup() { candidate.close(); original.close(); workspace.close(); root.deleteRecursively() }
    private fun source() = DatabaseBackupSource(original, store, JsonValue.obj("example" to JsonValue.Bool(true)))
    private fun backup(source: BackupSource = source()): ByteArray {
        val output = ByteArrayOutputStream()
        ExportCoordinator(iterations = 1_000).export({ output }, { ByteArrayInputStream(output.toByteArray()) }, source, phrase, "test", 2)
        return output.toByteArray()
    }
    private fun counts(db: AppDatabase) = ExportSchema.TABLES.associateWith { table ->
        db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM \"$table\"").use { it.moveToFirst(); it.getLong(0) }
    }
    private fun load(bytes: ByteArray, password: CharArray = phrase) = RestoreTableLoader(workspace, candidate)
        .load(ByteArrayInputStream(bytes), password, { _, _ -> error("fixture has no attachments") })

    private fun <T> Outcome<OpResult<T>, OpError>.ok(): T {
        assertTrue(toString(), this is Outcome.Ok)
        return (this as Outcome.Ok).value.value
    }
    private fun key() = "UI:${UUID.randomUUID()}"
    private val today get() = LocalDate.of(2026, 10, 14)
    private fun restoreDirectories() = File(context.noBackupFilesDir,"restore").list()?.toSet() ?: emptySet()

    private fun alteredBackup(tableName: String, change: (Map<String, JsonValue>) -> Map<String, JsonValue>): ByteArray {
        val delegate = source()
        val changed = object : BackupSource by delegate {
            override fun tables() = delegate.tables().map { table ->
                if (table.name != tableName) table else TableSnapshot(table.name,table.columns,table.affinities,table.rows.map(change))
            }
        }
        return try { backup(changed) } finally { delegate.close() }
    }

    private suspend fun denseFixture() {
        val ops = FinancialOps(original,clock)
        ops.enableCurrency(Currency.USD,false)
        ops.recordMovement(key(),NewMovement(Direction.IN,Classification.INCOME,"sys.income.salary",Money(5000,Currency.USD),today)).ok()
        ops.setOpeningBalance(key(),Money(-123,Currency.USD),today).ok()
        val debt = ops.createDebt(key(),NewDebt(OriginationType.CASH_BORROWED,"test",Money(10000,Currency.JOD),today)).ok()
        val checkFields = CheckFields(number="restore-1",amount=Money(6000,Currency.JOD),dueDate=today.plusDays(2),
            purpose=CheckPurpose.LOAN_PRINCIPAL_REPAYMENT,classification=Classification.PRINCIPAL_OUT)
        val check = ops.createCheckDraft(key(),checkFields).ok()
        ops.activateCheck(key(),check,1,checkFields).ok()
        ops.linkDebtCheck(key(),debt,check,CheckLinkType.COVERS,Money(6000,Currency.JOD)).ok()
        ops.settleDebt(key(),debt,1,Money(8000,Currency.JOD),today).ok() // overlap now exceeds remaining: valid historical link
        val purchase = ops.createDebt(key(),NewDebt(OriginationType.CREDIT_PURCHASE,"supplier",Money(9000,Currency.JOD),today,
            categoryId="sys.expense.food")).ok()
        ops.settleDebt(key(),purchase,1,Money(3000,Currency.JOD),today).ok()
        val sale = ops.createDebt(key(),NewDebt(OriginationType.CREDIT_SALE,"customer",Money(7000,Currency.USD),today,
            categoryId="sys.income.salary")).ok()
        ops.settleDebt(key(),sale,1,Money(2000,Currency.USD),today).ok()
        val oldDebt = ops.createDebt(key(),NewDebt(OriginationType.CASH_LENT,"old",Money(3000,Currency.JOD),today,preExisting=true)).ok()
        ops.closeDebtManually(key(),oldDebt,1,"historical close").ok()
        val reversed = ops.recordMovement(key(),NewMovement(Direction.OUT,Classification.OTHER_OUTFLOW,null,Money(500,Currency.USD),today)).ok()
        ops.reverseMovement(key(),reversed,1).ok()
        val paidFields = CheckFields(number="restore-2",amount=Money(4000,Currency.JOD),dueDate=today,
            purpose=CheckPurpose.OTHER_PAYMENT,classification=Classification.OTHER_OUTFLOW)
        val paidCheck = ops.createCheckDraft(key(),paidFields).ok()
        ops.activateCheck(key(),paidCheck,1,paidFields).ok() // reconciles immediately, recording an assumed payment
        val obligation = ops.createObligation(key(),NewObligation(ObligationType.BILL,"bill",Money(2000,Currency.JOD),"sys.expense.food",today)).ok()
        ops.payObligation(obligation,0,1,Money(1500,Currency.JOD),today).ok() // paid differs from expected
        val staged = (store.stage(ByteArrayInputStream(byteArrayOf(1,2,3,4,5)),5) as app.daftar.data.attachment.StoreResult.Ok).value
        assertTrue(store.promote(staged) is app.daftar.data.attachment.StoreResult.Ok)
        val document = app.daftar.data.db.DocumentEntity(UUID.randomUUID().toString(),"GENERAL","test","application/pdf",
            staged.privateFileId,staged.sizeBytes,staged.sha256Hex,"TINK_STREAMING_AEAD_V1",null,"FILES",null,null,null,clock.now().toEpochMilli(),null)
        original.documentDao().insert(document)
        val movement = original.openHelper.readableDatabase.query("SELECT id FROM money_movement LIMIT 1").use {it.moveToFirst();it.getString(0)}
        ops.attachDocument(key(),movement,document.id).ok()
    }

    /** TC-BAK-05: read immutable bytes, never recreate them during a compatibility check.
     * Explicit capture mode is for the initial fixture only; review/hash any replacement.
     */
    @Test fun retainedV1FixtureRestoresWithFreshDeviceKeys(): Unit = runBlocking {
        val instrumentation = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
        val arguments = androidx.test.platform.app.InstrumentationRegistry.getArguments()
        if (arguments.getString("measureLargeRestore") == "true") {
            LargeRestoreMeasurement.run(context, original, store, clock, phrase)
            return@runBlocking
        }
        val capture = arguments.getString("captureV1Fixture") == "true"
        val input = if (capture) {
            denseFixture()
            val target = File(context.getExternalFilesDir(null), "retained-v1.daftar")
            ExportCoordinator(now = { 1_792_022_400_000L }).export(
                { target.outputStream() }, { target.inputStream() }, source(), phrase, "1.0-v1-fixture", 2,
            )
            target.inputStream()
        } else if (arguments.getString("importV1Fixture") == "true") {
            File(context.getExternalFilesDir(null), "incoming-v1.daftar").inputStream()
        } else {
            instrumentation.context.assets.open("backup/retained-v1.daftar")
        }
        val oldCounts = counts(original)
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        var restoredRoot: File? = null
        RestorePreparation(context).prepare(java.security.DigestInputStream(input, digest), phrase, today).use { prepared ->
            restoredRoot = prepared.workspace.root
            assertEquals(1, prepared.manifest.formatVersion)
            assertEquals(2, prepared.manifest.roomSchemaVersion)
            assertEquals(ExportSchema.TABLES.toSet(), prepared.manifest.tables.map { it.name }.toSet())
            val rows = prepared.manifest.tables.associate { it.name to it.rows }
            assertEquals(4L, rows["debt"])
            assertEquals(2L, rows["check_instrument"])
            assertEquals(1L, rows["document"])
            assertEquals(1, prepared.manifest.totalAttachments())
            assertEquals(5L, prepared.manifest.totalAttachmentBytes)
            assertEquals(setOf(Currency.JOD, Currency.USD), prepared.finances.currencies.keys)
            assertEquals(Money(116956, Currency.JOD), prepared.finances.currencies.getValue(Currency.JOD).recordedBalance)
            assertEquals(Money(6877, Currency.USD), prepared.finances.currencies.getValue(Currency.USD).recordedBalance)
            assertTrue(prepared.workspace.databaseKeyFile.isFile)
            assertTrue(prepared.workspace.attachmentKeyFile.isFile)
        }
        assertFalse(restoredRoot!!.exists())
        assertEquals(oldCounts, counts(original))
        if (!capture && arguments.getString("importV1Fixture") != "true") {
            val sha256 = digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
            assertEquals("Frozen v1 fixture must not be silently regenerated",
                "9378e3a246fc350891c88c4c5e21a854cc1859772d3c6a8f5b237e2d50dc5bf1", sha256)
        }
    }

    @Test fun preparationAuthenticatesValidatesAndClosesDenseCandidateWithoutChangingLiveData(): Unit = runBlocking {
        denseFixture()
        val before = counts(original)
        val period = Period(today.minusYears(10),today.plusYears(10))
        val expected = LedgerRepository(original).totals(period)
        val balances = LedgerRepository(original).recordedBalances(today)
        val roots = restoreDirectories()
        var path: File? = null
        // An old backup can contain an overdue active check. Preparation must not reconcile it.
        RestorePreparation(context).prepare(ByteArrayInputStream(backup()),phrase,today.plusDays(4)).use { prepared ->
            path = prepared.workspace.root
            assertTrue(path!!.isDirectory)
            assertEquals(expected,prepared.finances.currencies.mapValues { it.value.totals })
            assertEquals(balances,prepared.finances.currencies.mapValues { it.value.recordedBalance })
            assertEquals(before,prepared.manifest.tables.associate { it.name to it.rows })
            assertEquals(1,prepared.manifest.attachments.size)
            assertTrue(prepared.workspace.databaseKeyFile.isFile)
            assertTrue(prepared.workspace.attachmentKeyFile.isFile)
            assertFalse(File(prepared.workspace.root,"restored.db-wal").exists())
            assertEquals(before,counts(original))
        }
        assertFalse(path!!.exists())
        assertEquals(roots,restoreDirectories())
    }

    @Test fun authenticatedFinancialCorruptionIsRejectedAndEntireWorkspaceIsRemoved(): Unit = runBlocking {
        denseFixture()
        val mutations = listOf(
            "money_movement" to mapOf("direction" to JsonValue.Str("WRONG")),
            "money_movement" to mapOf("amount_minor" to JsonValue.Num(0)),
            "money_movement" to mapOf("effective_date" to JsonValue.Str("2026-02-30")),
            "money_movement" to mapOf("created_zone" to JsonValue.Str("not/a/zone")),
            "money_movement" to mapOf("provenance" to JsonValue.Str("AUTO_ASSUMED")),
            "debt" to mapOf("remaining_cached_minor" to JsonValue.Num(9999)),
            "debt" to mapOf("status_cached" to JsonValue.Str("CLOSED")),
            "debt_settlement" to mapOf("amount_minor" to JsonValue.Num(10001)),
            "obligation" to mapOf("status" to JsonValue.Str("PENDING")),
            "obligation" to mapOf("category_id" to JsonValue.Str("sys.income.salary")),
            "obligation_settlement" to mapOf("amount_minor" to JsonValue.Num(1501)),
            "check_settlement" to mapOf("amount_minor" to JsonValue.Num(1)),
            "check_instrument" to mapOf("status" to JsonValue.Str("PAID")),
            "debt_check_link" to mapOf("overlap_amount_minor" to JsonValue.Num(10001)),
            "document" to mapOf("sha256" to JsonValue.Str("0".repeat(64))),
            "user_currency" to mapOf("is_default" to JsonValue.Num(1)),
        )
        val before = counts(original)
        val roots = restoreDirectories()
        for ((table,change) in mutations) {
            val bytes = alteredBackup(table) { it + change }
            try { RestorePreparation(context).prepare(ByteArrayInputStream(bytes),phrase,today).use { }; fail("must reject $table/$change") }
            catch (_: RestoreValidationException) { }
            assertEquals(table,roots,restoreDirectories())
            assertEquals(table,before,counts(original))
        }
    }

    @Test fun preparationFaultsAndCancellationNeverLeaveCandidateOrAlterLiveData() {
        val bytes = backup()
        val before = counts(original)
        val roots = restoreDirectories()
        class SimulatedFailure : RuntimeException()
        for (point in listOf("restore.insert.money_movement","restore.financial.validated","restore.guards.installed","restore.prepared")) {
            try {
                RestorePreparation(context).prepare(ByteArrayInputStream(bytes),phrase,today,faultInjector={if(it==point)throw SimulatedFailure()}).use { }
                fail(point)
            } catch (_: SimulatedFailure) { }
            assertEquals(roots,restoreDirectories())
            assertEquals(before,counts(original))
        }
        var cancelled = false
        try {
            RestorePreparation(context).prepare(ByteArrayInputStream(bytes),phrase,today,{cancelled}) {
                if(it=="restore.financial.validated") cancelled=true
            }.use { }
            fail("cancel before committing loaded tables")
        } catch (_: BackupCancelledException) { }
        assertEquals(roots,restoreDirectories())
        assertEquals(before,counts(original))
    }

    @Test fun preparationRejectsFutureManualMoneyAndAuthenticationFailure() {
        val future = alteredBackup("money_movement") { it + ("effective_date" to JsonValue.Str(today.plusDays(1).toString())) }
        val roots = restoreDirectories()
        try { RestorePreparation(context).prepare(ByteArrayInputStream(future),phrase,today).use { }; fail("future manual money") }
        catch (_: RestoreValidationException) { }
        val tampered = backup().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() }
        try { RestorePreparation(context).prepare(ByteArrayInputStream(tampered),phrase,today).use { }; fail("tamper") }
        catch (e: BackupException) { assertEquals(BackupError.AUTH_FAILED,e.error) }
        assertEquals(roots,restoreDirectories())
    }

    @Test fun preparationPreservesVisibleRepairStatesArchivedCategoriesAndCleanedTombstones(): Unit = runBlocking {
        denseFixture()
        val ops = FinancialOps(original,clock)
        val document = original.openHelper.readableDatabase.query("SELECT id,private_file_id FROM document LIMIT 1").use {
            it.moveToFirst(); it.getString(0) to it.getString(1)
        }
        ops.deleteDocument(key(),document.first).ok()
        assertTrue(store.delete(document.second))
        original.categoryDao().archive("sys.expense.food",clock.now().toEpochMilli())
        val bytes = alteredBackup("check_instrument") { row ->
            if (row["status"] == JsonValue.Str("UPCOMING")) row + mapOf("processing_state" to JsonValue.Str("NEEDS_REPAIR"),
                "due_date" to JsonValue.Str("legacy-invalid-date")) else row
        }
        val roots = restoreDirectories()
        RestorePreparation(context).prepare(ByteArrayInputStream(bytes),phrase,today).use { prepared ->
            assertEquals(0,prepared.manifest.attachments.size)
            assertEquals(1L,prepared.manifest.table("document")!!.rows)
        }
        assertEquals(roots,restoreDirectories())
    }

    @Test fun restoredReconciliationPaysOnlyNewlyDueChecksAndNeverRepeatsSentReminders(): Unit = runBlocking {
        val ops=FinancialOps(original,clock)
        suspend fun active(number:String,date:LocalDate):String {
            val fields=CheckFields(number,Money(4000,Currency.JOD),date,CheckPurpose.OTHER_PAYMENT,Classification.OTHER_OUTFLOW)
            val id=ops.createCheckDraft(key(),fields).ok()
            ops.activateCheck(key(),id,1,fields).ok()
            return id
        }
        val paid=active("paid-before-export",today)
        val future=active("due-after-export",today.plusDays(1))
        val oldSettlement=original.checkDao().liveSettlement(paid)!!
        val beforeNotices=mutableListOf<String>()
        fun noticePoster(sent:MutableList<String>)=object:app.daftar.data.schedule.AssumedPaymentPoster {
            override fun post(check:app.daftar.data.db.CheckEntity){sent+=check.id}
            override fun cancel(checkId:String,revision:Int){}
        }
        app.daftar.data.schedule.DueCheckEngine(original,clock,noticePoster(beforeNotices)).run()
        assertEquals(listOf(paid),beforeNotices)
        ops.createObligation(key(),NewObligation(ObligationType.BILL,"reminder before export",Money(2000,Currency.JOD),
            "sys.expense.food",today.plusDays(7),reminderOffsets=app.daftar.domain.reminder.ReminderPlanner.maskOf(setOf(7)))).ok()
        var reminders=0
        val poster=object:app.daftar.data.schedule.ReminderPoster {
            override fun post(reminder:app.daftar.domain.reminder.DueReminder){reminders++}
            override fun postSummary(reminders:List<app.daftar.domain.reminder.DueReminder>){error("unexpected summary")}
            override fun cancel(notificationId:Int){}
        }
        app.daftar.data.schedule.ReminderEngine(original,clock,
            listOf(app.daftar.data.schedule.ObligationReminderSource(original,clock)),poster).run()
        assertEquals(1,reminders)
        val sentLog=original.reminderLogDao().all()
        val beforeCount=counts(original).getValue("money_movement")
        val bytes=backup()
        instant=instant.plusSeconds(2*24*60*60)
        RestorePreparation(context).prepare(ByteArrayInputStream(bytes),phrase,clock.today()).use {prepared ->
            val key=(app.daftar.data.db.DbKeyProvider(app.daftar.data.security.KeystoreWrapper(),
                prepared.workspace.databaseKeyFile,prepared.workspace.databaseFile).passphrase() as app.daftar.data.security.SecureResult.Success).value
            val reopened=Room.databaseBuilder(context,AppDatabase::class.java,prepared.workspace.databaseFile.path)
                .openHelperFactory(SupportOpenHelperFactory(app.daftar.data.db.SqlCipherKey.raw(key))).addCallback(AppDatabase.SchemaCallback).build()
            try {
                // Preparation must preserve the overdue snapshot; reconciliation belongs after activation.
                assertNull(reopened.checkDao().liveSettlement(future))
                val afterNotices=mutableListOf<String>()
                repeat(2) {app.daftar.data.schedule.DueCheckEngine(reopened,clock,noticePoster(afterNotices)).run()}
                assertEquals(listOf(future),afterNotices)
                assertEquals(oldSettlement,reopened.checkDao().liveSettlement(paid))
                val settlement=reopened.checkDao().liveSettlement(future)!!
                val movement=reopened.movementDao().find(settlement.movementId)!!
                assertEquals(today.plusDays(1).toString(),movement.effectiveDate)
                assertEquals("AUTO_ASSUMED",movement.provenance)
                assertEquals(beforeCount+1,counts(reopened).getValue("money_movement"))
                reminders=0
                repeat(2) {app.daftar.data.schedule.ReminderEngine(reopened,clock,
                    listOf(app.daftar.data.schedule.ObligationReminderSource(reopened,clock)),poster).run()}
                assertEquals(0,reminders)
                assertEquals(sentLog,reopened.reminderLogDao().all())
                assertEquals(2,reopened.checkAutoPayNoticeDao().all().size)
            } finally {reopened.close();key.fill(0)}
        }
    }

    @Test fun activationTransfersOwnershipAndReopensEncryptedDatabaseAndAttachments(): Unit = runBlocking {
        denseFixture()
        val before=counts(original)
        val prepared=RestorePreparation(context).prepare(ByteArrayInputStream(backup()),phrase,today)
        val liveDb=File(checkNotNull(original.openHelper.writableDatabase.path))
        val liveKey=File(root,"live-db-key").also {it.writeText("OLD_WRAPPED_KEY")}
        val liveAttachmentKey=File(root,"live-attachment-key").also {it.writeText("OLD_ATTACHMENT_KEY")}
        val targets=RestoreFileCommit.Targets(liveDb,liveKey,File(root,"files"),liveAttachmentKey)
        val restoreRoot=File(context.noBackupFilesDir,"restore")
        val request=RestoreFileCommit(restoreRoot,targets,owner="old-test-process")
        request.request(prepared)
        prepared.close() // ownership transferred: VM cleanup must not remove a marked candidate
        assertTrue(prepared.workspace.root.isDirectory)
        assertEquals(before,counts(original)) // marker creation has not renamed live files
        try {request.recover {fail("old process must not apply settings")};fail("must restart")}
        catch(_:RestoreRestartRequiredException) { }
        original.close()
        val recovery=RestoreFileCommit(restoreRoot,targets,owner="fresh-test-process")
        assertTrue(recovery.recover {assertEquals(prepared.settings,it)})
        assertFalse(recovery.pending)
        assertFalse(prepared.workspace.root.exists())
        val keystore=app.daftar.data.security.KeystoreWrapper()
        val key=(app.daftar.data.db.DbKeyProvider(keystore,liveKey,liveDb).passphrase() as app.daftar.data.security.SecureResult.Success).value
        val reopened=Room.databaseBuilder(context,AppDatabase::class.java,liveDb.path)
            .openHelperFactory(SupportOpenHelperFactory(app.daftar.data.db.SqlCipherKey.raw(key))).addCallback(AppDatabase.SchemaCallback).build()
        try {
            assertEquals(before,counts(reopened))
            val aead=(app.daftar.data.attachment.AttachmentKeyset(keystore,liveAttachmentKey){true}.streamingAead() as app.daftar.data.security.SecureResult.Success).value
            val files=PrivateFileStore(targets.attachments,aead)
            for(entry in prepared.manifest.attachments) assertTrue(files.verifyStored(entry.privateFileId,entry.sizeBytes,entry.sha256) is app.daftar.data.attachment.StoreResult.Ok)
            assertFalse(recovery.recover {fail("no duplicate settings application")})
            recovery.acknowledgeCompletion()
        }finally {reopened.close();key.fill(0)}
    }

    @Test fun authenticatedTablesLoadIntoDifferentEncryptedDatabaseWithoutChangingOriginal(): Unit = runBlocking {
        val before = counts(original)
        val loaded = load(backup())
        assertEquals(before, counts(candidate))
        assertEquals(before, counts(original))
        assertEquals(27, loaded.manifest.tables.size)
        val period = Period(LocalDate.of(2026,10,1), LocalDate.of(2026,10,31))
        assertEquals(LedgerRepository(original).totals(period), LedgerRepository(candidate).totals(period))
        assertEquals(JsonValue.obj("example" to JsonValue.Bool(true)), loaded.settings)
        assertEquals(1, candidate.openHelper.readableDatabase.query("PRAGMA foreign_keys").use { it.moveToFirst(); it.getInt(0) })
        candidate.close()
        val prefix = ByteArray(16)
        java.io.DataInputStream(workspace.databaseFile.inputStream()).use { it.readFully(prefix) }
        assertFalse(prefix.contentEquals("SQLite format 3\u0000".toByteArray()))
    }

    @Test fun wrongPassphraseAndTamperingRollbackAllCandidateRows() {
        val bytes = backup()
        val before = counts(original)
        for ((file, password) in listOf(bytes to "wrong phrase".toCharArray(),
            bytes.copyOf().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() } to phrase)) {
            try { load(file, password); fail("must reject") }
            catch (e: BackupException) { assertEquals(BackupError.AUTH_FAILED, e.error) }
            assertTrue(counts(candidate).values.all { it == 0L })
            assertFalse(candidate.openHelper.readableDatabase.inTransaction())
            assertEquals(before, counts(original))
        }
    }

    @Test fun rejectsLiveDatabaseBeforeWriting() {
        val before = counts(original)
        try {
            RestoreTableLoader(workspace, original).load(ByteArrayInputStream(backup()), phrase, { _, _ -> })
            fail("must reject a live database")
        } catch (_: IllegalArgumentException) { }
        assertEquals(before, counts(original))
    }

    @Test fun authenticatedDuplicatePrimaryKeyRollsBackPreviouslyLoadedTables() {
        val originalSource = source()
        val duplicate = object : BackupSource by originalSource {
            override fun tables() = originalSource.tables().map { table ->
                if (table.name != "money_movement") table else TableSnapshot(table.name, table.columns, table.affinities,
                    sequence { for (row in table.rows) { yield(row); yield(row) } })
            }
        }
        val bytes = try { backup(duplicate) } finally { originalSource.close() }
        try { load(bytes); fail("duplicate row must reject") }
        catch (_: RestoreValidationException) { }
        assertTrue(counts(candidate).values.all { it == 0L })
        assertEquals(1L, counts(original).getValue("money_movement"))
    }
    @Test fun injectedFailureAfterInsertAndValidationRollsBackEverything() {
        class InjectedCrash : RuntimeException()
        val bytes = backup()
        val before = counts(original)
        for (point in listOf("restore.insert.money_movement", "restore.tables.validated")) {
            try {
                RestoreTableLoader(workspace, candidate) { if (it == point) throw InjectedCrash() }
                    .load(ByteArrayInputStream(bytes), phrase, { _, _ -> })
                fail("expected injected failure at $point")
            } catch (_: InjectedCrash) { }
            assertTrue(counts(candidate).values.all { it == 0L })
            assertFalse(candidate.openHelper.readableDatabase.inTransaction())
            assertEquals(before, counts(original))
        }
    }

    @Test fun factoryCandidateLoadsTablesAndReencryptsManifestAttachments() {
        val id = UUID.randomUUID().toString()
        val content = ByteArray(180_000) { (it % 239).toByte() }
        val originalSource = source()
        val withAttachment = object : BackupSource by originalSource {
            override fun attachments() = listOf(AttachmentRef(id, content.size.toLong()))
            override fun openAttachment(privateFileId: String) = ByteArrayInputStream(content)
        }
        val bytes = try { backup(withAttachment) } finally { originalSource.close() }
        RestoreWorkspace.create(context).use { fresh ->
            RestoreCandidate.create(context, fresh).use { restored ->
                val loaded = RestoreTableLoader(fresh, restored.database).load(
                    ByteArrayInputStream(bytes), phrase, restored.attachments::write)
                restored.attachments.verify(loaded.manifest)
                assertEquals(counts(original), counts(restored.database))
                val db = restored.database.openHelper.writableDatabase
                fun triggerCount() = db.query("SELECT COUNT(*) FROM sqlite_master WHERE type='trigger'").use {
                    it.moveToFirst(); it.getInt(0)
                }
                assertEquals(0, triggerCount())
                class InjectedGuardFailure : RuntimeException()
                try {
                    restored.installMutationGuards { point ->
                        assertEquals("restore.guards.installed", point)
                        throw InjectedGuardFailure()
                    }
                    fail("guard installation must roll back")
                } catch (_: InjectedGuardFailure) { }
                assertEquals(0, triggerCount())
                assertFalse(db.inTransaction())
                restored.installMutationGuards()
                val installedCount = triggerCount()
                fun triggerNames(database: androidx.sqlite.db.SupportSQLiteDatabase): Set<String> =
                    database.query("SELECT name FROM sqlite_master WHERE type='trigger'").use { cursor ->
                        buildSet { while (cursor.moveToNext()) add(cursor.getString(0)) }
                    }
                assertTrue(installedCount > 0)
                assertEquals(triggerNames(original.openHelper.readableDatabase), triggerNames(db))
                restored.installMutationGuards()
                assertEquals(installedCount, triggerCount())
                try { db.execSQL("DELETE FROM money_movement"); fail("posted movements must be protected") }
                catch (_: android.database.sqlite.SQLiteException) { }
                assertEquals(counts(original), counts(restored.database))
                // Valid ciphertext alone is insufficient: changed metadata must fail re-read verification.
                val changed = loaded.manifest.copy(attachments = loaded.manifest.attachments.map { it.copy(sizeBytes = it.sizeBytes + 1) })
                try { restored.attachments.verify(changed); fail("attachment size mismatch") }
                catch (_: RestoreValidationException) { }
                assertTrue(File(fresh.attachmentsRoot, "store/$id").isFile)
            }
        }
    }
}
