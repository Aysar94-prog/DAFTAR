package app.daftar.data.attachment

import app.daftar.data.db.AppDatabase
import app.daftar.data.security.KeystoreWrapper
import app.daftar.data.security.SecureResult
import java.io.File

/** The assembled private-copy stack; Tink types stay inside :core:data. */
class AttachmentStack(val store: PrivateFileStore, val importService: AttachmentImportService)

object AttachmentStackFactory {
    /**
     * Loads (or, when no attachments exist yet, creates) the attachment keyset and builds the store
     * and import service. Fails with the key error instead of creating a new key over existing files.
     */
    fun build(
        db: AppDatabase,
        keystore: KeystoreWrapper,
        keysetFile: File,
        attachmentsRoot: File,
        renderCacheDir: File,
        /** Bytes the app may allocate; production passes StorageManager.getAllocatableBytes (07 §2). */
        allocatableBytes: (() -> Long)? = null,
    ): SecureResult<AttachmentStack> {
        val store = when (val result = prepareStore(keystore, keysetFile, attachmentsRoot, allocatableBytes)) {
            is SecureResult.Failure -> return result
            is SecureResult.Success -> result.value
        }
        val checker = AndroidReadabilityChecker(renderCacheDir).also { it.clearStale() }
        return SecureResult.Success(AttachmentStack(store, AttachmentImportService(db, store, checker)))
    }

    /** Prepares encrypted-file crypto independently so app startup can overlap DB validation. */
    fun prepareStore(
        keystore: KeystoreWrapper,
        keysetFile: File,
        attachmentsRoot: File,
        allocatableBytes: (() -> Long)? = null,
    ): SecureResult<PrivateFileStore> {
        val keyset = AttachmentKeyset(keystore, keysetFile) {
            File(attachmentsRoot, "store").listFiles()?.isNotEmpty() == true
        }
        val aead = when (val r = keyset.streamingAead()) {
            is SecureResult.Failure -> return r
            is SecureResult.Success -> r.value
        }
        val store = if (allocatableBytes != null) PrivateFileStore(attachmentsRoot, aead, allocatableBytes)
            else PrivateFileStore(attachmentsRoot, aead)
        return SecureResult.Success(store)
    }
}
