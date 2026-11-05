package app.daftar.data.backup

import android.database.Cursor
import androidx.sqlite.db.SupportSQLiteDatabase
import app.daftar.data.attachment.PrivateFileStore
import app.daftar.data.attachment.StoreResult
import app.daftar.data.backup.ExportSchema.TableShape
import app.daftar.data.db.AppDatabase
import java.io.Closeable
import java.io.InputStream
import java.util.Locale

/**
 * [BackupSource] over the live database and the attachment store (07 §8.3.4).
 *
 * **Snapshot.** All 27 tables are read inside *one* read transaction, so an export never observes a
 * half-committed operation even while a worker writes: the transaction opens when [tables] is
 * requested (before [attachments] reads `document`, so the attachment list comes from the same
 * snapshot as the rows) and closes as soon as the last table has been streamed.
 *
 * Attachment **content** is deliberately copied *after* that. The files are the multi-gigabyte part
 * of an export (NFR-15), and holding the database lock for minutes would stall every writer for the
 * sake of data that does not live in the database anyway; the rows are the part that must be
 * consistent, and they are. Files still referenced by the snapshot are kept alive by the export's
 * deferred deletion (07 §8.3.4); one that vanishes regardless fails the export instead of producing
 * a file that claims an attachment it does not contain.
 *
 * **Shape.** Row keys come from [ExportSchema] — the declared v1 contract — and the live table is
 * compared against it before a single row is read. An added, removed or retyped column is a schema
 * change that needs a serializer update and a format bump (04 §10); it is not something to smuggle
 * into a file that says it is v1.
 *
 * Never holds plaintext: attachments come back from [PrivateFileStore] already decrypting in-stream.
 */
class DatabaseBackupSource(
    private val database: AppDatabase,
    private val store: PrivateFileStore,
    /** Non-secret preferences (04 §3.9), already read by the caller; DataStore is a coroutine API. */
    private val settingsJson: JsonValue,
) : BackupSource, Closeable {

    private val deletionLease = store.deferDeletion()
    private var activeCursor: Cursor? = null
    private var snapshotOpen = false
    private var snapshotEnded = false
    private var tablesConsumed = 0
    private var tablesDone = false

    private var defaultCurrency: String? = null
    private var lastOpeningBalanceDate: String? = null

    private val db: SupportSQLiteDatabase get() = database.openHelper.readableDatabase

    override fun tables(): List<TableSnapshot> {
        beginSnapshot()
        return ExportSchema.TABLES.map { name ->
            val shape = ExportSchema.shapeOf(name)
            TableSnapshot(name, shape.columns, shape.affinities, rows(name, shape))
        }
    }

    override fun attachments(): List<AttachmentRef> {
        beginSnapshot()
        val refs = ArrayList<AttachmentRef>()
        db.query(
            "SELECT private_file_id, size_bytes, deleted_at FROM document " +
                "WHERE private_file_id IS NOT NULL ORDER BY created_at, id",
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val id = cursor.getString(0) ?: continue
                if (id.isEmpty()) continue
                val declaredSize = cursor.getLong(1)
                val softDeleted = !cursor.isNull(2)
                when {
                    store.exists(id) -> refs += AttachmentRef(id, declaredSize)
                    // Soft-deleted documents have already had their file removed by maintenance
                    // (08 §5), so their row may legitimately point at nothing.
                    softDeleted -> Unit
                    else -> throw BackupException(
                        BackupError.IO_FAILURE,
                        IllegalStateException("a live document is missing its stored file"),
                    )
                }
            }
        }
        return refs
    }

    override fun openAttachment(privateFileId: String): InputStream =
        when (val result = store.openForRead(privateFileId)) {
            is StoreResult.Ok -> result.value
            is StoreResult.Failed -> throw BackupException(
                BackupError.IO_FAILURE,
                IllegalStateException("a stored attachment could not be opened"),
            )
        }

    override fun settings(): JsonValue = settingsJson

    override fun defaultCurrencyCode(): String? = defaultCurrency

    override fun lastOpeningBalanceDate(): String? = lastOpeningBalanceDate

    /**
     * Ends the read transaction if the export stopped early. Called by the export coordinator in a
     * `finally`; on the normal path the last table already released it.
     */
    override fun close() {
        try {
            activeCursor?.close()
        } finally {
            activeCursor = null
            try { if (snapshotOpen) endSnapshot(success = false) } finally { deletionLease.close() }
        }
    }

    // --- snapshot lifecycle ---------------------------------------------------------------------

    private fun beginSnapshot() {
        if (snapshotOpen || snapshotEnded) return
        db.beginTransactionNonExclusive()
        snapshotOpen = true
        try {
            for (table in ExportSchema.TABLES) verifyShape(table, ExportSchema.shapeOf(table))
            // Cached here so the manifest values come from the same snapshot as the rows, even
            // though the writer asks for them after the transaction has been released.
            defaultCurrency = firstText("SELECT code FROM user_currency WHERE is_default = 1 LIMIT 1")
            lastOpeningBalanceDate = firstText("SELECT MAX(effective_date) FROM opening_balance")
        } catch (e: RuntimeException) {
            endSnapshot(success = false)
            throw e
        }
    }

    private fun endSnapshot(success: Boolean) {
        if (!snapshotOpen) return
        snapshotOpen = false
        snapshotEnded = true
        try {
            if (success) db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    private fun onTableConsumed() {
        tablesConsumed += 1
        if (!tablesDone && tablesConsumed >= ExportSchema.TABLES.size) {
            tablesDone = true
            endSnapshot(success = true)
        }
    }

    // --- reading --------------------------------------------------------------------------------

    private fun rows(table: String, shape: TableShape): Sequence<Map<String, JsonValue>> = sequence {
        val sql = "SELECT " + shape.columns.joinToString(",") { "\"$it\"" } + " FROM \"$table\""
        val cursor = db.query(sql)
        activeCursor = cursor
        try {
            while (cursor.moveToNext()) yield(readRow(shape, cursor))
        } finally {
            // Kotlin sequence abandonment does not execute finally; close() also owns this cursor.
            cursor.close()
            activeCursor = null
            onTableConsumed()
        }
    }

    private fun readRow(shape: TableShape, cursor: Cursor): Map<String, JsonValue> {
        val row = LinkedHashMap<String, JsonValue>(shape.columns.size * 2)
        for (index in shape.columns.indices) {
            row[shape.columns[index]] = when (cursor.getType(index)) {
                Cursor.FIELD_TYPE_NULL -> JsonValue.Null
                Cursor.FIELD_TYPE_INTEGER -> JsonValue.Num(cursor.getLong(index))
                Cursor.FIELD_TYPE_FLOAT -> JsonValue.Dec(cursor.getDouble(index))
                Cursor.FIELD_TYPE_STRING -> JsonValue.Str(cursor.getString(index))
                // v1 declares no BLOB column, so this can only be a value whose type has drifted
                // away from the declared affinity; refusing beats writing an unrestorable row.
                else -> throw BackupException(BackupError.IO_FAILURE)
            }
        }
        return row
    }

    private fun firstText(sql: String): String? = db.query(sql).use { cursor ->
        if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getString(0) else null
    }

    private fun verifyShape(table: String, shape: TableShape) {
        val actual = LinkedHashMap<String, String>()
        db.query("PRAGMA table_info($table)").use { cursor ->
            val name = cursor.getColumnIndexOrThrow("name")
            val type = cursor.getColumnIndexOrThrow("type")
            while (cursor.moveToNext()) actual[cursor.getString(name)] = cursor.getString(type)
        }
        if (actual.isEmpty()) {
            throw IllegalStateException("table $table is missing from the database")
        }
        val declared = LinkedHashMap<String, String>(shape.columns.size * 2)
        shape.columns.forEachIndexed { index, column -> declared[column] = shape.affinities[index] }
        if (actual.keys != declared.keys) {
            throw IllegalStateException(
                "schema drift in $table: export format v1 declares ${declared.keys} " +
                    "but the database has ${actual.keys}",
            )
        }
        for ((column, affinity) in declared) {
            val actualType = actual.getValue(column)
            if (!typeMatches(affinity, actualType)) {
                throw IllegalStateException(
                    "schema drift in $table.$column: export format v1 declares " +
                        "$affinity but the database has $actualType",
                )
            }
        }
    }

    /**
     * SQLite column types are declarative, so the declared type and the Room affinity are
     * equivalent when they resolve to the same affinity (SQLite's documented rule).
     */
    private fun typeMatches(declared: String, actual: String): Boolean {
        if (declared.equals(actual, ignoreCase = true)) return true
        return affinityOf(declared) == affinityOf(actual)
    }

    private fun affinityOf(type: String): String {
        val upper = type.uppercase(Locale.ROOT)
        return when {
            upper.isEmpty() -> "BLOB"
            upper.contains("INT") -> "INTEGER"
            upper.contains("CHAR") || upper.contains("CLOB") || upper.contains("TEXT") -> "TEXT"
            upper.contains("BLOB") -> "BLOB"
            upper.contains("REAL") || upper.contains("FLOA") || upper.contains("DOUB") -> "REAL"
            else -> "NUMERIC"
        }
    }
}
