package app.daftar.data.attachment

import android.annotation.SuppressLint
import com.google.crypto.tink.StreamingAead
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.util.UUID

/** Error codes for private-copy storage (08 §5). No paths or content in errors. */
enum class StoreError { TOO_LARGE, LOW_STORAGE, IO_INTERRUPTED, CORRUPT, SOURCE_UNREADABLE }

sealed interface StoreResult<out T> {
    data class Ok<T>(val value: T) : StoreResult<T>
    data class Failed(val error: StoreError) : StoreResult<Nothing>
}

/** A fully written, still-unpromoted encrypted copy in staging. */
data class StagedFile(val privateFileId: String, val stagingFile: File, val sizeBytes: Long, val sha256Hex: String)

/**
 * App-owned private copies of imported documents and check images (confirmed requirement,
 * 08 §1; ADR-009). Layout under [root]: `store/` (durable), `staging/` (in progress),
 * `capture/` (camera target, plaintext for seconds). Every file is encrypted with Tink streaming
 * AEAD; the associated data is the random private file id, so files cannot be swapped.
 *
 * The SHA-256 and size are of the plaintext, computed while copying. The source is read once
 * and never written to. Pure JVM apart from the injected [StreamingAead].
 */
// The default free-space probe is a JVM fallback for tests; the app passes
// StorageManager.getAllocatableBytes (AttachmentGraph), which also counts clearable cache.
@SuppressLint("UsableSpace")
class PrivateFileStore(
    private val root: File,
    private val aead: StreamingAead,
    // File.usableSpace is 0 for a path that does not exist yet, so the root is created first
    // (found on device: the very first import on a fresh install failed as LOW_STORAGE).
    private val usableSpaceBytes: () -> Long = { root.also { it.mkdirs() }.usableSpace },
    val maxFileBytes: Long = DEFAULT_MAX_BYTES,
) {
    private object DeletionState {
        val guard = Any()
        var readers = 0
        val pending = mutableSetOf<File>()
    }
    private val deletionGuard get() = DeletionState.guard
    private var exportReaders: Int
        get() = DeletionState.readers
        set(value) { DeletionState.readers = value }
    private val pendingDeletes get() = DeletionState.pending

    val storeDir: File get() = File(root, "store").also { it.mkdirs() }
    val stagingDir: File get() = File(root, "staging").also { it.mkdirs() }
    val captureDir: File get() = File(root, "capture").also { it.mkdirs() }

    /**
     * Streams [source] into an encrypted staging file. [declaredSize] (if known) is used for the
     * up-front space check; the size limit is enforced while streaming either way.
     */
    fun stage(source: InputStream, declaredSize: Long?): StoreResult<StagedFile> {
        if (declaredSize != null && declaredSize > maxFileBytes) return StoreResult.Failed(StoreError.TOO_LARGE)
        val needed = (declaredSize ?: maxFileBytes) + SPACE_MARGIN_BYTES
        if (usableSpaceBytes() < needed) return StoreResult.Failed(StoreError.LOW_STORAGE)

        val id = UUID.randomUUID().toString()
        val staging = File(stagingDir, "$id.part")
        val digest = MessageDigest.getInstance("SHA-256")
        var total = 0L
        try {
            aead.newEncryptingStream(staging.outputStream(), id.toByteArray()).use { out ->
                val buffer = ByteArray(BUFFER)
                while (true) {
                    val n = source.read(buffer)
                    if (n < 0) break
                    total += n
                    if (total > maxFileBytes) {
                        out.close()
                        staging.delete()
                        return StoreResult.Failed(StoreError.TOO_LARGE)
                    }
                    digest.update(buffer, 0, n)
                    out.write(buffer, 0, n)
                }
            }
        } catch (e: IOException) {
            staging.delete()
            return StoreResult.Failed(if (usableSpaceBytes() < SPACE_MARGIN_BYTES) StoreError.LOW_STORAGE else StoreError.IO_INTERRUPTED)
        } catch (e: GeneralSecurityException) {
            staging.delete()
            return StoreResult.Failed(StoreError.IO_INTERRUPTED)
        }
        return StoreResult.Ok(StagedFile(id, staging, total, digest.digest().toHex()))
    }

    /** Re-reads the staged ciphertext and checks length and digest (08 §2 "verify"). */
    fun verify(staged: StagedFile): StoreResult<Unit> =
        checkIntegrity(staged.stagingFile, staged.privateFileId, staged.sizeBytes, staged.sha256Hex)

    /** Atomically moves a verified staging file to its durable location. */
    fun promote(staged: StagedFile): StoreResult<File> = try {
        val target = storeFile(staged.privateFileId)
        try {
            Files.move(staged.stagingFile.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
        } catch (e: AtomicMoveNotSupportedException) {
            Files.move(staged.stagingFile.toPath(), target.toPath())
        }
        StoreResult.Ok(target)
    } catch (e: IOException) {
        StoreResult.Failed(StoreError.IO_INTERRUPTED)
    }

    /** Verifies a stored file against the expected size and digest (detects later corruption). */
    fun verifyStored(privateFileId: String, expectedSize: Long, expectedSha256Hex: String): StoreResult<Unit> =
        checkIntegrity(storeFile(privateFileId), privateFileId, expectedSize, expectedSha256Hex)

    /** Decrypting stream of a stored file. Tampering surfaces as an IOException while reading. */
    fun openForRead(privateFileId: String): StoreResult<InputStream> {
        val file = storeFile(privateFileId)
        if (!file.exists()) return StoreResult.Failed(StoreError.CORRUPT)
        return try {
            StoreResult.Ok(aead.newDecryptingStream(file.inputStream(), privateFileId.toByteArray()))
        } catch (e: GeneralSecurityException) {
            StoreResult.Failed(StoreError.CORRUPT)
        } catch (e: IOException) {
            StoreResult.Failed(StoreError.CORRUPT)
        }
    }

    /** Decrypting stream of a staged (not yet promoted) copy, for verification and type checks. */
    fun openStaging(staged: StagedFile): InputStream =
        aead.newDecryptingStream(staged.stagingFile.inputStream(), staged.privateFileId.toByteArray())

    fun exists(privateFileId: String): Boolean = storeFile(privateFileId).exists()

    /** Pins durable files while a backup snapshot is streamed. Deletes resume after the last lease. */
    fun deferDeletion(): java.io.Closeable {
        synchronized(deletionGuard) { exportReaders += 1 }
        var closed = false
        return java.io.Closeable {
            synchronized(deletionGuard) {
                if (!closed) {
                    closed = true
                    exportReaders -= 1
                    if (exportReaders == 0) {
                        pendingDeletes.forEach { it.delete() }
                        pendingDeletes.clear()
                    }
                }
            }
        }
    }

    fun delete(privateFileId: String): Boolean = synchronized(deletionGuard) {
        val file = storeFile(privateFileId)
        if (exportReaders > 0) { pendingDeletes += file; false } else file.delete()
    }

    fun storeFile(privateFileId: String): File {
        require(ID_PATTERN.matches(privateFileId)) { "invalid private file id" }
        return File(storeDir, privateFileId)
    }

    private fun checkIntegrity(file: File, id: String, expectedSize: Long, expectedHex: String): StoreResult<Unit> {
        if (!file.exists()) return StoreResult.Failed(StoreError.CORRUPT)
        val digest = MessageDigest.getInstance("SHA-256")
        var total = 0L
        try {
            aead.newDecryptingStream(file.inputStream(), id.toByteArray()).use { input ->
                val buffer = ByteArray(BUFFER)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    total += n
                    digest.update(buffer, 0, n)
                }
            }
        } catch (e: IOException) {
            return StoreResult.Failed(StoreError.CORRUPT)
        } catch (e: GeneralSecurityException) {
            return StoreResult.Failed(StoreError.CORRUPT)
        }
        return if (total == expectedSize && digest.digest().toHex() == expectedHex) StoreResult.Ok(Unit)
        else StoreResult.Failed(StoreError.CORRUPT)
    }

    companion object {
        const val DEFAULT_MAX_BYTES = 25L * 1024 * 1024
        private const val SPACE_MARGIN_BYTES = 32L * 1024 * 1024
        private const val BUFFER = 64 * 1024
        private val ID_PATTERN = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")

        fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
    }
}

