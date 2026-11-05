package app.daftar.data.backup

import android.content.Context
import androidx.room.Room
import app.daftar.data.attachment.AttachmentKeyset
import app.daftar.data.db.AppDatabase
import app.daftar.data.db.DbKeyProvider
import app.daftar.data.db.Triggers
import app.daftar.data.security.KeystoreWrapper
import app.daftar.data.security.SecureResult
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import java.io.Closeable

/** Fresh device-wrapped keys and an unseeded private SQLCipher database. Never activates data.
 * Closing releases database/key memory; workspace ownership and cleanup remain with the caller.
 */
class RestoreCandidate private constructor(
    val database: AppDatabase,
    val attachments: RestoreAttachmentSink,
    private val passphrase: ByteArray,
) : Closeable {
    /** Installs operational guards after historical rows have been loaded. This does not validate
     * financial invariants or authorize activation. DDL rolls back together on failure.
     */
    fun installMutationGuards(faultInjector: (String) -> Unit = {}) {
        val db = database.openHelper.writableDatabase
        check(!db.inTransaction()) { "candidate already in transaction" }
        db.beginTransaction()
        try {
            Triggers.apply(db)
            faultInjector("restore.guards.installed")
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    override fun close() {
        try { database.close() } finally { passphrase.fill(0) }
    }

    companion object {
        fun create(
            context: Context,
            workspace: RestoreWorkspace,
            isCancelled: () -> Boolean = { false },
        ): RestoreCandidate {
            check(workspace.root.isDirectory && workspace.root.list()?.isEmpty() == true) { "candidate must be fresh" }
            if (isCancelled()) throw BackupCancelledException()
            val keystore = KeystoreWrapper()
            val key = when (val result = DbKeyProvider(keystore, workspace.databaseKeyFile, workspace.databaseFile).passphrase()) {
                is SecureResult.Success -> result.value
                is SecureResult.Failure -> throw RestoreValidationException()
            }
            var database: AppDatabase? = null
            try {
                val aead = when (val result = AttachmentKeyset(keystore, workspace.attachmentKeyFile) { false }.streamingAead()) {
                    is SecureResult.Success -> result.value
                    is SecureResult.Failure -> throw RestoreValidationException()
                }
                if (isCancelled()) throw BackupCancelledException()
                System.loadLibrary("sqlcipher")
                // Historical rows must be loaded before operational triggers/default seed rows.
                val opened = Room.databaseBuilder(context, AppDatabase::class.java, workspace.databaseFile.absolutePath)
                    .openHelperFactory(SupportOpenHelperFactory(app.daftar.data.db.SqlCipherKey.raw(key)))
                    .build()
                database = opened
                opened.openHelper.writableDatabase.query("SELECT count(*) FROM sqlite_master").use { it.moveToFirst() }
                return RestoreCandidate(opened, RestoreAttachmentSink(workspace, aead, isCancelled), key)
            } catch (failure: Exception) {
                try { database?.close() } finally { key.fill(0) }
                throw failure
            }
        }
    }
}
