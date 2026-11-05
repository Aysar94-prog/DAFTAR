package app.daftar.data.db

import android.content.Context
import androidx.room.testing.MigrationTestHelper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.daftar.data.ops.FinancialOps
import app.daftar.data.backup.RestorePreparation
import app.daftar.data.ops.NewDebt
import app.daftar.data.security.KeystoreWrapper
import app.daftar.data.security.SecureResult
import app.daftar.domain.Outcome
import app.daftar.domain.debt.OriginationType
import app.daftar.domain.money.Currency
import app.daftar.domain.money.Money
import app.daftar.domain.time.SystemAppClock
import java.io.File
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import net.zetetic.database.sqlcipher.SQLiteDatabase
import net.zetetic.database.DatabaseErrorHandler
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Real SQLCipher migration/rollback and INV-12 repair; never touches the user's debug book. */
@RunWith(AndroidJUnit4::class)
class MigrationRecoveryTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val keyFile = File(context.noBackupFilesDir, "migration-test/db.wrapped")
    private val databaseFile = context.getDatabasePath(AppDatabase.FILE_NAME)
    private val keystore = KeystoreWrapper()
    private val provider get() = DbKeyProvider(keystore, keyFile, databaseFile)
    private var opened: AppDatabase? = null
    private lateinit var key: ByteArray
    private var legacyCipherFixture = false

    @get:Rule val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(),
        AppDatabase::class.java, emptyList(), object : androidx.sqlite.db.SupportSQLiteOpenHelper.Factory {
            override fun create(config: androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration): androidx.sqlite.db.SupportSQLiteOpenHelper {
                val material = ByteArray(32) { 7 }
                return SupportOpenHelperFactory(if (legacyCipherFixture) material else SqlCipherKey.raw(material)).create(config)
            }
        })

    private fun reset() {
        context.deleteDatabase(AppDatabase.FILE_NAME)
        keyFile.parentFile?.deleteRecursively()
        File(context.noBackupFilesDir, "migration").deleteRecursively()
        keystore.deleteKey(KeystoreWrapper.ALIAS_DB_PASSPHRASE)
    }

    @Before fun before() {
        System.loadLibrary("sqlcipher")
        reset()
        // MigrationTestHelper uses a stable synthetic key; production still uses the wrapped key.
        key = ByteArray(32) { 7 }
        keyFile.parentFile!!.mkdirs()
        val wrapped = keystore.wrap(KeystoreWrapper.ALIAS_DB_PASSPHRASE, key) as SecureResult.Success
        keyFile.writeBytes(wrapped.value)
    }

    @After fun after() {
        opened?.close()
        reset()
        key.fill(0)
    }

    /** Typed row digests of every schema-1 table, captured from the populated helper database. */
    private lateinit var baseline: Map<String, Set<String>>

    private fun row(db: androidx.sqlite.db.SupportSQLiteDatabase, table: String, vararg values: Pair<String, Any?>) {
        val columns = values.joinToString(",") { it.first }
        db.execSQL("INSERT INTO $table ($columns) VALUES (${values.joinToString(",") { "?" }})",
            values.map { it.second }.toTypedArray())
    }

    private fun populateEveryHistoricalTable(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        val sha = "a".repeat(64)
        row(db, "operation_log", "operation_key" to "old-operation", "operation_type" to "SYNTHETIC",
            "created_at" to 1L, "result_ref" to "retained")
        row(db, "user_currency", "code" to "JOD", "is_default" to 1L, "enabled_at" to 1L)
        row(db, "opening_balance", "currency" to "JOD", "amount_minor" to 5000L,
            "effective_date" to "2026-01-01", "updated_at" to 1L)
        row(db, "opening_balance_history", "id" to "fx-obh", "currency" to "JOD", "old_amount_minor" to null,
            "new_amount_minor" to 5000L, "old_effective_date" to null, "new_effective_date" to "2026-01-01",
            "changed_at" to 1L)
        row(db, "category", "id" to "fx-cat", "kind" to "EXPENSE", "custom_name" to "Synthetic", "icon" to "i",
            "color" to "#000000", "is_system_other" to 0L, "sort_order" to 900L)
        row(db, "category", "id" to "fx-cat-merged", "kind" to "EXPENSE", "custom_name" to "Merged", "icon" to "i",
            "color" to "#000000", "is_system_other" to 0L, "archived_at" to 2L, "merged_into_id" to "fx-cat",
            "sort_order" to 901L)
        row(db, "document", "id" to "fx-doc", "kind" to "CHEQUE_IMAGE", "title" to "Synthetic", "media_type" to "image/jpeg",
            "private_file_id" to "fx-file", "size_bytes" to 10L, "sha256" to sha, "encryption_scheme" to "AES_GCM_V1",
            "page_count" to 1L, "source" to "CAMERA", "ocr_text" to "100.25", "doc_date" to "2026-01-02",
            "note" to "n", "created_at" to 1L)
        row(db, "import_job", "id" to "fx-import", "state" to "DISCARDED", "staging_file_name" to "s.tmp",
            "private_file_id" to "fx-file2", "declared_media_type" to "image/png", "detected_media_type" to "image/png",
            "size_bytes" to 5L, "sha256" to sha, "page_count" to 1L, "intended_kind" to "RECEIPT", "source" to "GALLERY",
            "intended_target_type" to "DEBT", "intended_target_id" to "fx-debt", "error_code" to "DISCARDED",
            "created_at" to 1L, "updated_at" to 2L)
        for ((index, id) in listOf("fx-m-expense", "fx-m-debt-origin", "fx-m-debt-pay", "fx-m-debt-reversed",
            "fx-m-obligation-pay", "fx-m-check-pay").withIndex()) {
            row(db, "money_movement", "id" to id, "direction" to "OUT", "classification" to "EXPENSE",
                "category_id" to "fx-cat", "amount_minor" to 100L + index, "currency" to "JOD",
                "effective_date" to "2026-01-03", "source_type" to "MANUAL", "provenance" to "CONFIRMED",
                "note" to "n", "operation_key" to "fx-op-$id", "created_at" to 1L, "created_zone" to "UTC",
                "version" to 1L)
        }
        row(db, "money_movement", "id" to "fx-m-replacement", "direction" to "OUT", "classification" to "EXPENSE",
            "category_id" to "fx-cat", "amount_minor" to 111L, "currency" to "JOD", "effective_date" to "2026-01-03",
            "source_type" to "MANUAL", "provenance" to "CONFIRMED", "supersedes_id" to "fx-m-expense",
            "operation_key" to "fx-op-replacement", "created_at" to 2L, "created_zone" to "UTC", "version" to 1L)
        row(db, "movement_reversal", "id" to "fx-reversal", "movement_id" to "fx-m-expense", "reason" to "synthetic",
            "reversed_at" to 3L, "operation_key" to "fx-op-reversal")
        row(db, "movement_classification_change", "id" to "fx-class", "movement_id" to "fx-m-expense",
            "from_classification" to "EXPENSE", "to_classification" to "EXPENSE", "from_category_id" to null,
            "to_category_id" to "fx-cat", "changed_at" to 3L, "trigger" to "USER", "operation_key" to "fx-op-class")
        row(db, "provenance_change", "id" to "fx-prov", "movement_id" to "fx-m-expense", "from_provenance" to "ASSUMED",
            "to_provenance" to "CONFIRMED", "changed_at" to 3L)
        row(db, "movement_document", "movement_id" to "fx-m-expense", "document_id" to "fx-doc", "created_at" to 3L)
        row(db, "obligation_series", "id" to "fx-series", "title" to "Rent", "type" to "EXPENSE", "count" to 2L,
            "frequency" to "MONTHLY", "first_due_date" to "2026-02-01", "amount_minor" to 200L, "currency" to "JOD",
            "category_id" to "fx-cat", "remainder_rule" to "LAST", "created_at" to 1L)
        row(db, "obligation", "id" to "fx-obligation", "type" to "EXPENSE", "title" to "Rent 1",
            "expected_amount_minor" to 106L, "currency" to "JOD", "category_id" to "fx-cat", "due_date" to "2026-02-03",
            "original_due_date" to "2026-02-01", "due_revision" to 2L, "status" to "PAID", "series_id" to "fx-series",
            "series_index" to 1L, "reminder_offsets" to 3L, "note" to "n", "created_at" to 1L, "version" to 2L)
        row(db, "obligation_settlement", "id" to "fx-os", "obligation_id" to "fx-obligation",
            "movement_id" to "fx-m-obligation-pay", "amount_minor" to 104L, "created_at" to 3L,
            "operation_key" to "fx-op-os")
        row(db, "obligation_document", "obligation_id" to "fx-obligation", "document_id" to "fx-doc", "created_at" to 3L)
        row(db, "due_date_change", "id" to "fx-due", "target_type" to "OBLIGATION", "target_id" to "fx-obligation",
            "old_date" to "2026-02-01", "new_date" to "2026-02-03", "new_revision" to 2L, "changed_at" to 3L,
            "reason" to "synthetic")
        row(db, "reminder_log", "id" to "fx-reminder", "target_type" to "OBLIGATION", "target_id" to "fx-obligation",
            "due_revision" to 2L, "offset_days" to 1L, "fire_date" to "2026-02-02", "posted_at" to 4L)
        row(db, "debt", "id" to "fx-debt", "direction" to "LENT", "origination_type" to "CASH_LENT",
            "counterparty_name" to "Synthetic", "original_amount_minor" to 1000L, "currency" to "JOD",
            "debt_date" to "2026-01-03", "due_date" to "2026-03-01", "description" to "d", "category_id" to "fx-cat",
            "pre_existing" to 0L, "origination_movement_id" to "fx-m-debt-origin", "remaining_cached_minor" to 700L,
            "status_cached" to "PARTIALLY_PAID", "reminder_offsets" to 3L, "created_at" to 1L, "version" to 2L)
        row(db, "debt", "id" to "fx-debt-open", "direction" to "BORROWED", "origination_type" to "CASH_BORROWED",
            "counterparty_name" to "Synthetic 2", "original_amount_minor" to 500L, "currency" to "JOD",
            "debt_date" to "2026-01-04", "pre_existing" to 1L, "remaining_cached_minor" to 500L,
            "status_cached" to "ACTIVE", "reminder_offsets" to 0L, "created_at" to 1L, "version" to 1L)
        row(db, "debt_settlement", "id" to "fx-ds", "debt_id" to "fx-debt", "movement_id" to "fx-m-debt-pay",
            "amount_minor" to 300L, "created_at" to 3L, "operation_key" to "fx-op-ds")
        row(db, "debt_settlement", "id" to "fx-ds-reversed", "debt_id" to "fx-debt", "movement_id" to "fx-m-debt-reversed",
            "amount_minor" to 50L, "created_at" to 3L, "reversed_at" to 4L, "operation_key" to "fx-op-ds-reversed")
        row(db, "debt_document", "debt_id" to "fx-debt", "document_id" to "fx-doc", "created_at" to 3L)
        row(db, "check_instrument", "id" to "fx-check", "direction" to "ISSUED", "status" to "PAID",
            "processing_state" to "CONFIRMED", "check_number" to "000123", "bank_name" to "Synthetic Bank",
            "payee" to "Synthetic", "amount_minor" to 106L, "currency" to "JOD", "due_date" to "2026-02-03",
            "original_due_date" to "2026-02-01", "due_revision" to 2L, "purpose" to "p", "classification" to "EXPENSE",
            "category_id" to "fx-cat", "image_document_id" to "fx-doc", "confirmed_at" to 3L, "processed_at" to 4L,
            "processed_zone" to "UTC", "reminder_offsets" to 3L, "note" to "n", "created_at" to 1L, "version" to 3L)
        row(db, "check_settlement", "id" to "fx-cs", "check_id" to "fx-check", "movement_id" to "fx-m-check-pay",
            "amount_minor" to 105L, "due_revision" to 2L, "created_at" to 4L, "operation_key" to "fx-op-cs")
        row(db, "check_ocr_suggestion", "id" to "fx-ocr", "check_id" to "fx-check", "field" to "AMOUNT",
            "suggested_value" to "100.25", "confidence" to 0.875, "ocr_run_id" to "fx-run", "created_at" to 2L)
        row(db, "check_document", "check_id" to "fx-check", "document_id" to "fx-doc", "created_at" to 3L)
        row(db, "debt_check_link", "id" to "fx-link", "debt_id" to "fx-debt-open", "check_id" to "fx-check",
            "link_type" to "SETTLES", "overlap_amount_minor" to 10L, "created_at" to 3L, "operation_key" to "fx-op-link")
        row(db, "audit_event", "id" to "fx-audit", "entity_type" to "DEBT", "entity_id" to "fx-debt", "action" to "SYNTHETIC",
            "before_json" to "{}", "after_json" to "{\"remaining\":700}", "at" to 4L)
    }

    private fun tableNames(query: (String) -> android.database.Cursor) = query(
        "SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' AND name NOT LIKE 'room_%' " +
            "AND name NOT LIKE 'android_%' ORDER BY name").use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }

    /** Deterministic typed digest per row; blobs are hex, REAL keeps its exact bit pattern. */
    private fun digests(query: (String) -> android.database.Cursor): Map<String, Set<String>> =
        tableNames(query).associateWith { table ->
            query("SELECT * FROM \"$table\"").use { c ->
                buildSet {
                    while (c.moveToNext()) {
                        val canonical = (0 until c.columnCount).joinToString("|") { i ->
                            when (c.getType(i)) {
                                android.database.Cursor.FIELD_TYPE_NULL -> "N"
                                android.database.Cursor.FIELD_TYPE_INTEGER -> "I${c.getLong(i)}"
                                android.database.Cursor.FIELD_TYPE_FLOAT -> "F${java.lang.Double.doubleToLongBits(c.getDouble(i))}"
                                android.database.Cursor.FIELD_TYPE_BLOB -> "B" + c.getBlob(i).joinToString("") { "%02x".format(it) }
                                else -> "T${c.getString(i)}"
                            }
                        }
                        add(java.security.MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray())
                            .joinToString("") { "%02x".format(it) })
                    }
                }
            }
        }

    private fun versionOne() {
        helper.createDatabase(AppDatabase.FILE_NAME, 1).use {
            populateEveryHistoricalTable(it)
            baseline = digests { sql -> it.query(sql) }
        }
        assertEquals("every schema-1 table", 27, baseline.size)
        baseline.forEach { (table, rows) -> assertTrue("$table must be nonempty", rows.isNotEmpty()) }
    }

    /** Every historical row survives byte-for-byte (typed); startup may only add seeded/new-table rows. */
    private fun assertHistoryPreserved(db: AppDatabase) {
        val after = digests { sql -> db.openHelper.writableDatabase.query(sql) }
        baseline.forEach { (table, rows) ->
            assertTrue("$table lost or changed a historical row", after.getValue(table).containsAll(rows))
        }
        assertTrue(after.containsKey("check_auto_pay_notice"))
        db.openHelper.writableDatabase.query("PRAGMA foreign_key_check").use { assertFalse(it.moveToFirst()) }
        runBlocking { assertTrue(db.debtDao().cacheMismatches().isEmpty()) }
        db.openHelper.writableDatabase.query("SELECT original_amount_minor, remaining_cached_minor FROM debt WHERE id='fx-debt'").use {
            assertTrue(it.moveToFirst()); assertEquals(1000L, it.getLong(0)); assertEquals(700L, it.getLong(1))
        }
        db.openHelper.writableDatabase.query("SELECT sha256, size_bytes FROM document WHERE id='fx-doc'").use {
            assertTrue(it.moveToFirst()); assertEquals("a".repeat(64), it.getString(0)); assertEquals(10L, it.getLong(1))
        }
    }

    private fun ready(): AppDatabase {
        val result = DatabaseOpener(context, provider).open()
        assertTrue("Expected Ready, was $result", result is DatabaseState.Ready)
        return (result as DatabaseState.Ready).database.also { opened = it }
    }

    @Test fun publishedV1MigratesAndRetainsHistory() = runBlocking {
        versionOne()
        helper.runMigrationsAndValidate(AppDatabase.FILE_NAME, 2, true, AppDatabase.MIGRATION_1_2).close()
        val db = ready()
        assertEquals(2, db.openHelper.writableDatabase.version)
        assertEquals("retained", db.operationLogDao().find("old-operation")?.resultRef)
        StartupIntegrity.verify(db, migrated = true)
        assertHistoryPreserved(db)
        InstrumentationRegistry.getInstrumentation().context.assets.open("backup/retained-v1.daftar").use { source ->
            RestorePreparation(context).prepare(source, "private restore test phrase".toCharArray(),
                LocalDate.of(2026, 10, 15)).use { restored ->
                assertEquals(4L, restored.manifest.tables.single { it.name == "debt" }.rows)
                assertEquals(1L, restored.manifest.tables.single { it.name == "document" }.rows)
            }
        }
        assertEquals("retained", db.operationLogDao().find("old-operation")?.resultRef)
    }

    @Test fun legacyPassphraseV1ConvertsAndMigratesWithoutLosingHistory() = runBlocking {
        legacyCipherFixture = true
        versionOne()
        val db = ready()
        assertHistoryPreserved(db)
        db.close(); opened = null
        assertHistoryPreserved(ready())
    }

    @Test fun failedMigrationRestoresEncryptedCopyAndExplicitRetrySucceeds() = runBlocking {
        versionOne()
        // Failure during the DDL, and after the upgrade committed but before Ready, both roll back.
        for (point in listOf("migration.changed", "migration.opened", "migration.validated")) {
            val state = DatabaseOpener(context, provider, faultInjector = {
                if (it == point) error("synthetic migration failure at $point")
            }).open()
            assertEquals(point, DatabaseState.MigrationFailed, state)
            val snapshots = File(context.noBackupFilesDir, "migration").walkTopDown()
                .filter { it.name == "pre_migration_v1.db" }.toList()
            assertEquals(point, 1, snapshots.size)
            assertFalse(snapshots.single().readBytes().take(16).toByteArray()
                .contentEquals("SQLite format 3\u0000".toByteArray()))
            SQLiteDatabase.openDatabase(databaseFile.path, SqlCipherKey.raw(key), null, SQLiteDatabase.OPEN_READONLY,
                DatabaseErrorHandler { _, error -> throw error }, null).use {
                assertEquals(point, 1, it.version)
                assertEquals(point, baseline, digests { sql -> it.query(sql) })
            }
        }
        val db = ready()
        assertEquals(2, db.openHelper.writableDatabase.version)
        assertEquals("retained", db.operationLogDao().find("old-operation")?.resultRef)
        assertHistoryPreserved(db)
        assertTrue(File(context.noBackupFilesDir, "migration").walkTopDown()
            .none { it.name == "pre_migration_v1.db" })
    }

    @Test fun pendingCopyIsRecoveredBeforeNextProcessOpen() = runBlocking {
        versionOne()
        assertTrue(MigrationRecovery(context, key).prepare())
        val legacyFingerprint = java.security.MessageDigest.getInstance("SHA-256").digest(key)
            .joinToString("") { "%02x".format(it) }
        assertTrue(File(context.noBackupFilesDir, "migration/$legacyFingerprint/pre_migration_v1.db").isFile)
        // Simulate migration committed but process died before integrity checks/Ready.
        helper.runMigrationsAndValidate(AppDatabase.FILE_NAME, 2, true, AppDatabase.MIGRATION_1_2).use {
            it.execSQL("INSERT INTO operation_log VALUES ('unpublished','SYNTHETIC',2,NULL)")
        }
        val db = ready()
        assertNull(db.operationLogDao().find("unpublished"))
        assertNotNull(db.operationLogDao().find("old-operation"))
        assertHistoryPreserved(db)
    }

    private suspend fun damagedCache(): Pair<AppDatabase, String> {
        val db = ready()
        val ops = FinancialOps(db, SystemAppClock)
        ops.enableCurrency(Currency.JOD, true)
        val result = ops.createDebt("seed-debt", NewDebt(OriginationType.CASH_LENT, "Synthetic",
            Money(1000, Currency.JOD), SystemAppClock.today())) as Outcome.Ok
        val id = result.value.value
        // A historical bug/corrupt cache is represented by disabling just its update guard.
        db.openHelper.writableDatabase.execSQL("DROP TRIGGER debt_cache_consistent")
        db.openHelper.writableDatabase.execSQL("UPDATE debt SET remaining_cached_minor=12,status_cached='PARTIALLY_PAID' WHERE id=?", arrayOf(id))
        Triggers.apply(db.openHelper.writableDatabase)
        return db to id
    }

    @Test fun startupRepairsCacheAuditsOnceAndPreservesMoney() = runBlocking {
        val (initial, id) = damagedCache()
        val before = initial.auditEventDao().count()
        initial.close(); opened = null
        val repaired = ready()
        assertEquals(1000L, repaired.debtDao().find(id)!!.remainingCachedMinor)
        assertEquals("ACTIVE", repaired.debtDao().find(id)!!.statusCached)
        assertEquals(before + 1, repaired.auditEventDao().count())
        StartupIntegrity.verify(repaired)
        assertEquals(before + 1, repaired.auditEventDao().count())
        assertEquals(0L, repaired.debtDao().liveSettledSum(id))
    }

    @Test fun cacheRepairFailureRollsBackBothCacheAndAudit() = runBlocking {
        val (db, id) = damagedCache()
        val before = db.auditEventDao().count()
        try {
            FinancialOps(db, SystemAppClock) { if (it == "debt-cache-audit") error("synthetic repair failure") }
                .repairDebtCaches("failed-repair")
            fail("Expected injected failure")
        } catch (_: IllegalStateException) { /* injected */ }
        assertEquals(12L, db.debtDao().find(id)!!.remainingCachedMinor)
        assertEquals(before, db.auditEventDao().count())
        assertNull(db.operationLogDao().find("failed-repair"))
    }
}
