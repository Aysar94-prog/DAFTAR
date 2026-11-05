package app.daftar.data.attachment

import androidx.room.withTransaction
import app.daftar.data.db.AppDatabase
import app.daftar.data.db.DocumentEntity
import app.daftar.data.db.ImportJobEntity
import app.daftar.data.db.ImportState
import app.daftar.data.logging.SafeLog
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.UUID

/** Where an imported file came from (stored for display/filtering, never as a retrieval path). */
enum class ImportSource { CAMERA, PHOTO_PICKER, DOCUMENT_PICKER }

/** A verified private copy waiting for the user's decision (title, duplicate handling). */
data class StagedImport(
    val jobId: String,
    val mediaType: DocumentMediaType,
    val sizeBytes: Long,
    val sha256: String,
    val pageCount: Int?,
    /** Existing live document with identical content, if any (FR-DOC-06). */
    val duplicateOfDocumentId: String?,
)

sealed interface ImportOutcome {
    data class Staged(val staged: StagedImport) : ImportOutcome
    data class Failed(val error: ImportError) : ImportOutcome
}

enum class ImportError { LOW_STORAGE, TOO_LARGE, UNSUPPORTED_TYPE, CORRUPT, IO_INTERRUPTED, SOURCE_UNREADABLE }

/**
 * Private-copy import protocol (08 §2; M01-P03-T03). The source stream (from a picker URI or a
 * camera file) is read once into an encrypted, app-owned copy. No source URI or path is stored.
 * Metadata is created only after the copy is complete and verified; "import complete" is reported
 * only once the job is COMMITTED. File writes and Room transactions are not atomic together, so
 * [recover] completes or cleans up interrupted jobs at start-up.
 */
class AttachmentImportService(
    private val db: AppDatabase,
    private val store: PrivateFileStore,
    private val readability: ReadabilityChecker,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val jobs = db.importJobDao()
    private val documents = db.documentDao()

    /** Steps PENDING → STAGED → VERIFIED. [openSource] is called once; it may return null. */
    suspend fun stage(
        openSource: () -> InputStream?,
        declaredSize: Long?,
        declaredMediaType: String?,
        intendedKind: String,
        source: ImportSource,
        intendedTargetType: String? = null,
        intendedTargetId: String? = null,
        onJobCreated: (String) -> Unit = {},
        onVerifying: () -> Unit = {},
    ): ImportOutcome {
        val jobId = UUID.randomUUID().toString()
        val t = now()
        jobs.insert(
            ImportJobEntity(
                id = jobId, state = ImportState.PENDING.name, stagingFileName = null, privateFileId = null,
                declaredMediaType = declaredMediaType, detectedMediaType = null, sizeBytes = null, sha256 = null,
                pageCount = null, intendedKind = intendedKind, source = source.name,
                intendedTargetType = intendedTargetType, intendedTargetId = intendedTargetId,
                errorCode = null, createdAt = t, updatedAt = t,
            ),
        )

        onJobCreated(jobId)
        val input = try {
            openSource()
        } catch (e: IOException) {
            null
        } catch (e: SecurityException) {
            null
        } ?: return fail(jobId, ImportError.SOURCE_UNREADABLE)

        val staged = when (val r = input.use { store.stage(it, declaredSize) }) {
            is StoreResult.Failed -> return fail(jobId, r.error.toImportError())
            is StoreResult.Ok -> r.value
        }
        jobs.setStaged(jobId, ImportState.STAGED.name, staged.stagingFile.name, staged.privateFileId,
            staged.sizeBytes, staged.sha256Hex, null, null, now())

        onVerifying()
        // Verify: ciphertext integrity, supported type by magic bytes, and real decodability.
        if (store.verify(staged) is StoreResult.Failed) return failAndDelete(jobId, staged.stagingFile, ImportError.CORRUPT)
        val header = readHeader(staged) ?: return failAndDelete(jobId, staged.stagingFile, ImportError.CORRUPT)
        val type = DocumentMediaType.sniff(header)
            ?: return failAndDelete(jobId, staged.stagingFile, ImportError.UNSUPPORTED_TYPE)
        val readable = readability.check(type) { decrypt(staged) }
        if (readable !is Readable.Yes) return failAndDelete(jobId, staged.stagingFile, ImportError.CORRUPT)

        jobs.setStaged(jobId, ImportState.VERIFIED.name, staged.stagingFile.name, staged.privateFileId,
            staged.sizeBytes, staged.sha256Hex, type.mime, readable.pageCount, now())
        val duplicate = documents.findLiveBySha256(staged.sha256Hex)?.id
        return ImportOutcome.Staged(
            StagedImport(jobId, type, staged.sizeBytes, staged.sha256Hex, readable.pageCount, duplicate),
        )
    }

    /**
     * Steps VERIFIED → PROMOTED → COMMITTED: moves the copy to durable storage, then creates the
     * document row and marks the job committed in one Room transaction. Returns the document id.
     */
    suspend fun commit(jobId: String, title: String, kind: String? = null): String? {
        val job = jobs.find(jobId) ?: return null
        if (job.state == ImportState.COMMITTED.name) return job.privateFileId?.let { documents.findByPrivateFileId(it)?.id }
        if (job.state != ImportState.VERIFIED.name) return null
        val staged = job.toStagedFile() ?: return null
        if (store.promote(staged) is StoreResult.Failed) {
            fail(jobId, ImportError.IO_INTERRUPTED)
            return null
        }
        jobs.setState(jobId, ImportState.PROMOTED.name, null, now())
        return insertDocument(job, title, kind ?: job.intendedKind)
    }

    /** User chose "link existing" or cancelled: delete the staged copy, keep nothing. */
    suspend fun discard(jobId: String) {
        val job = jobs.find(jobId) ?: return
        if (job.state == ImportState.COMMITTED.name) {
            db.withTransaction {
                job.privateFileId?.let { documents.findByPrivateFileId(it) }?.let { doc ->
                    if (documents.referenceCount(doc.id) == 0) documents.markDeleted(doc.id, now())
                }
            }
            cleanupDeletedCopies()
        }
        job.stagingFileName?.let { File(store.stagingDir, it).delete() }
        jobs.setState(jobId, ImportState.DISCARDED.name, null, now())
    }

    /**
     * Start-up recovery (08 §2 table): PENDING/STAGED → FAILED and staging deleted (the source URI
     * is not kept, so the user re-picks); VERIFIED → staging re-verified, then promoted and
     * committed if valid, else FAILED; PROMOTED → stored file verified then committed, else deleted + FAILED.
     */
    /** DB tombstones commit first; a crash during file deletion is retried at the next open. */
    suspend fun cleanupDeletedCopies() {
        for (doc in documents.deleted()) if (documents.referenceCount(doc.id) == 0) store.delete(doc.privateFileId)
    }

    suspend fun recover(): Int {
        cleanupDeletedCopies()
        var touched = 0
        for (job in jobs.unfinished()) {
            touched++
            when (job.state) {
                ImportState.PENDING.name, ImportState.STAGED.name -> {
                    job.stagingFileName?.let { File(store.stagingDir, it).delete() }
                    jobs.setState(job.id, ImportState.FAILED.name, ImportError.IO_INTERRUPTED.name, now())
                }
                ImportState.VERIFIED.name -> {
                    val staged = job.toStagedFile()
                    if (staged == null || !staged.stagingFile.exists() || store.verify(staged) is StoreResult.Failed) {
                        staged?.stagingFile?.delete()
                        jobs.setState(job.id, ImportState.FAILED.name, ImportError.IO_INTERRUPTED.name, now())
                    } else if (store.promote(staged) is StoreResult.Ok) {
                        // 08 §2: a verified copy whose commit was interrupted is completed.
                        jobs.setState(job.id, ImportState.PROMOTED.name, null, now())
                        insertDocument(job, title = "", kind = job.intendedKind)
                    } else {
                        staged.stagingFile.delete()
                        jobs.setState(job.id, ImportState.FAILED.name, ImportError.IO_INTERRUPTED.name, now())
                    }
                }
                ImportState.PROMOTED.name -> {
                    val id = job.privateFileId
                    val ok = id != null && job.sizeBytes != null && job.sha256 != null &&
                        store.verifyStored(id, job.sizeBytes, job.sha256) is StoreResult.Ok
                    if (ok) {
                        insertDocument(job, title = "", kind = job.intendedKind)
                    } else {
                        id?.let { runCatching { store.delete(it) } }
                        jobs.setState(job.id, ImportState.FAILED.name, ImportError.IO_INTERRUPTED.name, now())
                    }
                }
            }
        }
        jobs.deleteFinishedBefore(now() - FINISHED_JOB_RETENTION_MS)
        // Camera targets are plaintext for seconds only (07 §3).
        store.captureDir.listFiles()?.filter { now() - it.lastModified() > CAPTURE_MAX_AGE_MS }?.forEach { it.delete() }
        store.stagingDir.listFiles()?.forEach { file ->
            if (jobs.unfinished().none { it.stagingFileName == file.name }) file.delete()
        }
        return touched
    }

    private suspend fun insertDocument(job: ImportJobEntity, title: String, kind: String): String {
        val documentId = UUID.randomUUID().toString()
        db.withTransaction {
            documents.insert(
                DocumentEntity(
                    id = documentId, kind = kind, title = title,
                    mediaType = job.detectedMediaType ?: job.declaredMediaType ?: "application/octet-stream",
                    privateFileId = requireNotNull(job.privateFileId), sizeBytes = requireNotNull(job.sizeBytes),
                    sha256 = requireNotNull(job.sha256), encryptionScheme = ENCRYPTION_SCHEME,
                    pageCount = job.pageCount, source = job.source, ocrText = null, docDate = null, note = null,
                    createdAt = now(), deletedAt = null,
                ),
            )
            jobs.setState(job.id, ImportState.COMMITTED.name, null, now())
        }
        return documentId
    }

    private fun ImportJobEntity.toStagedFile(): StagedFile? {
        val name = stagingFileName ?: return null
        return StagedFile(privateFileId ?: return null, File(store.stagingDir, name), sizeBytes ?: return null, sha256 ?: return null)
    }

    private fun decrypt(staged: StagedFile): InputStream = store.openStaging(staged)

    private fun readHeader(staged: StagedFile): ByteArray? = try {
        decrypt(staged).use { input ->
            val buf = ByteArray(16)
            var read = 0
            while (read < buf.size) {
                val n = input.read(buf, read, buf.size - read)
                if (n < 0) break
                read += n
            }
            buf.copyOf(read)
        }
    } catch (e: IOException) {
        null
    }

    private suspend fun fail(jobId: String, error: ImportError): ImportOutcome.Failed {
        SafeLog.w(TAG, "IMPORT_${error.name}")
        jobs.setState(jobId, ImportState.FAILED.name, error.name, now())
        return ImportOutcome.Failed(error)
    }

    private suspend fun failAndDelete(jobId: String, staging: File, error: ImportError): ImportOutcome.Failed {
        staging.delete()
        return fail(jobId, error)
    }

    private fun StoreError.toImportError() = when (this) {
        StoreError.TOO_LARGE -> ImportError.TOO_LARGE
        StoreError.LOW_STORAGE -> ImportError.LOW_STORAGE
        StoreError.IO_INTERRUPTED -> ImportError.IO_INTERRUPTED
        StoreError.CORRUPT -> ImportError.CORRUPT
        StoreError.SOURCE_UNREADABLE -> ImportError.SOURCE_UNREADABLE
    }

    companion object {
        const val ENCRYPTION_SCHEME = "TINK_AES256_GCM_HKDF_4KB_V1"
        private const val TAG = "AttachmentImport"
        private const val FINISHED_JOB_RETENTION_MS = 7L * 24 * 60 * 60 * 1000
        private const val CAPTURE_MAX_AGE_MS = 10L * 60 * 1000
    }
}
