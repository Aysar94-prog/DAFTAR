package app.daftar.data.backup

import android.database.sqlite.SQLiteException
import androidx.sqlite.db.SupportSQLiteStatement
import app.daftar.data.db.AppDatabase
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream

class RestoreValidationException(cause: Throwable? = null) : Exception("restore data validation failed", cause)

/** SQL loading step only. The caller supplies a fresh SQLCipher database with Room's schema,
 * without seeding default rows or installing mutation triggers before historical rows are loaded.
 * Financial INV checks, attachment encryption, final triggers and atomic activation are still
 * required. This class cannot target the live database and never signals a completed restore.
 */
class RestoreTableLoader(
    private val workspace: RestoreWorkspace,
    private val database: AppDatabase,
    private val faultInjector: (String) -> Unit = {},
) {
    data class LoadedTables(val manifest: BackupManifest, val settings: JsonValue)

    fun load(
        input: InputStream,
        passphrase: CharArray,
        attachmentSink: (String, InputStream) -> Unit,
        isCancelled: () -> Boolean = { false },
        validateBeforeCommit: (LoadedTables) -> Unit = {},
    ): LoadedTables {
        val cancellable = object : FilterInputStream(input) {
            override fun read(): Int {
                if (isCancelled()) throw BackupCancelledException()
                return `in`.read()
            }
            override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                if (isCancelled()) throw BackupCancelledException()
                return `in`.read(bytes, offset, length)
            }
        }
        return cancellable.use { container ->
            val db = database.openHelper.writableDatabase
            require(File(db.path).canonicalFile == workspace.databaseFile.canonicalFile) { "not a restore candidate" }
            require(!db.inTransaction()) { "candidate already in transaction" }
            for (table in ExportSchema.TABLES) {
                db.query("SELECT COUNT(*) FROM \"$table\"").use {
                    check(it.moveToFirst() && it.getLong(0) == 0L) { "candidate must be empty" }
                }
            }
            val foreignKeys = db.query("PRAGMA foreign_keys").use { it.moveToFirst(); it.getInt(0) }
            // Foreign keys can point forward in a historical snapshot. They are checked explicitly
            // before committing this private transaction, then enforcement is restored on every path.
            db.execSQL("PRAGMA foreign_keys = OFF")
            var statement: SupportSQLiteStatement? = null
            var tableName: String? = null
            var restoredSettings: JsonValue? = null
            try {
                db.beginTransaction()
                try {
                    val visitor = object : BackupVisitor {
                        override fun onTableStart(name: String) {
                            if (isCancelled()) throw BackupCancelledException()
                            statement?.close()
                            val shape = ExportSchema.shapeOf(name)
                            val columns = shape.columns.joinToString(",") { "\"$it\"" }
                            val arguments = shape.columns.joinToString(",") { "?" }
                            statement = db.compileStatement("INSERT INTO \"$name\" ($columns) VALUES ($arguments)")
                            tableName = name
                        }
                        override fun onTableRow(name: String, row: Map<String, JsonValue>) {
                            if (isCancelled()) throw BackupCancelledException()
                            if (tableName != name) throw RestoreValidationException()
                            val shape = ExportSchema.shapeOf(name)
                            if (row.keys != shape.columns.toSet()) throw RestoreValidationException()
                            val insert = checkNotNull(statement)
                            insert.clearBindings()
                            for ((index, column) in shape.columns.withIndex()) {
                                val value = row.getValue(column)
                                when {
                                    value == JsonValue.Null -> insert.bindNull(index + 1)
                                    shape.affinities[index] == "TEXT" && value is JsonValue.Str -> insert.bindString(index + 1, value.value)
                                    shape.affinities[index] == "INTEGER" && value is JsonValue.Num -> insert.bindLong(index + 1, value.value)
                                    shape.affinities[index] == "REAL" && value is JsonValue.Dec && value.value.isFinite() -> insert.bindDouble(index + 1, value.value)
                                    shape.affinities[index] == "REAL" && value is JsonValue.Num -> insert.bindDouble(index + 1, value.value.toDouble())
                                    else -> throw RestoreValidationException()
                                }
                            }
                            insert.executeInsert()
                            faultInjector("restore.insert.$name")
                        }
                        override fun onSettings(settings: JsonValue) { restoredSettings = settings }
                        override fun onAttachment(privateFileId: String, bytes: InputStream) {
                            if (isCancelled()) throw BackupCancelledException()
                            attachmentSink(privateFileId, bytes)
                        }
                    }
                    val manifest = BackupReader(container, passphrase).read(visitor)
                    if (manifest.roomSchemaVersion != db.version || manifest.tables.any {
                        val shape = ExportSchema.shapeOf(it.name)
                        it.columns != shape.columns || it.affinities != shape.affinities
                    }) throw RestoreValidationException()
                    db.query("PRAGMA foreign_key_check").use { if (it.moveToFirst()) throw RestoreValidationException() }
                    db.query("PRAGMA quick_check").use {
                        while (it.moveToNext()) if (it.getString(0) != "ok") throw RestoreValidationException()
                    }
                    if (isCancelled()) throw BackupCancelledException()
                    val loaded = LoadedTables(manifest, restoredSettings ?: throw RestoreValidationException())
                    validateBeforeCommit(loaded)
                    if (isCancelled()) throw BackupCancelledException()
                    faultInjector("restore.tables.validated")
                    db.setTransactionSuccessful()
                    loaded
                } catch (e: SQLiteException) {
                    throw RestoreValidationException(e)
                } finally {
                    try { statement?.close() } finally { db.endTransaction() }
                }
            } finally { db.execSQL("PRAGMA foreign_keys = $foreignKeys") }
        }
    }
}
