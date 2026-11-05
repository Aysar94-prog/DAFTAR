package app.daftar.root

import android.content.Context
import android.os.storage.StorageManager
import app.daftar.data.attachment.AttachmentImportService
import app.daftar.data.attachment.AndroidReadabilityChecker
import app.daftar.data.attachment.AttachmentStack
import app.daftar.data.attachment.AttachmentStackFactory
import app.daftar.data.attachment.PrivateFileStore
import app.daftar.data.db.AppDatabase
import app.daftar.data.logging.SafeLog
import app.daftar.data.security.KeystoreWrapper
import app.daftar.data.security.SecureDirs
import app.daftar.data.security.SecureResult
import java.io.File

/**
 * Builds the private-copy attachment stack (M01-P03) once the database is open. Attachment keys
 * are independent of the database key: if only the attachment key is lost, financial data stays
 * usable and documents report an error (06 §6.3).
 */
class AttachmentGraph(
    private val context: Context,
    private val keystore: KeystoreWrapper,
    private val dirs: SecureDirs,
) {
    val attachmentsRoot: File get() = File(context.filesDir, "attachments")

    @Volatile private var stack: AttachmentStack? = null
    @Volatile private var preparedStore: PrivateFileStore? = null

    /** Reads only the encrypted attachment keyset; callers start this after process work begins. */
    @Synchronized
    fun prepareStore() { ensureStore() }

    /** Returns the import service, or null when the attachment key is unavailable. */
    @Synchronized
    fun importService(db: AppDatabase): AttachmentImportService? = stackFor(db)?.importService

    fun privateFileStore(): PrivateFileStore? = preparedStore ?: stack?.store

    @Synchronized fun privateFileStore(db: AppDatabase): PrivateFileStore? = stackFor(db)?.store

    @Synchronized
    private fun stackFor(db: AppDatabase): AttachmentStack? {
        stack?.let { return it }
        val store = ensureStore() ?: return null
        val checker = AndroidReadabilityChecker(File(context.cacheDir, "render")).also { it.clearStale() }
        return AttachmentStack(store, AttachmentImportService(db, store, checker)).also { stack = it }
    }

    private fun ensureStore(): PrivateFileStore? {
        preparedStore?.let { return it }
        return when (val result = AttachmentStackFactory.prepareStore(
            keystore, dirs.attachmentsKeysetFile(), attachmentsRoot, allocatableBytes = ::allocatableBytes,
        )) {
            is SecureResult.Success -> result.value.also { preparedStore = it }
            is SecureResult.Failure -> {
                SafeLog.w(TAG, "ATTACHMENT_KEY_${result.error.name}")
                null
            }
        }
    }

    /** Free space including clearable cache, per StorageManager (07 §2). */
    private fun allocatableBytes(): Long {
        val storage = context.getSystemService(StorageManager::class.java)
        val uuid = storage.getUuidForPath(context.filesDir)
        return storage.getAllocatableBytes(uuid)
    }

    private companion object {
        const val TAG = "AttachmentGraph"
    }
}
