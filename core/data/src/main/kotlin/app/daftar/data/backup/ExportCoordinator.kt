package app.daftar.data.backup

import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.GeneralSecurityException
import java.security.SecureRandom

/**
 * Runs one export end to end (07 §8.3): derive the key from the export passphrase, stream the
 * snapshot into the destination, then **re-read the written file** and check it against what was
 * written (FR-BAK-04; full verification is the default decision of §8.3.6).
 *
 * The coordinator owns nothing about the destination: the caller creates the document with SAF
 * (`CreateDocument`) and, on any failure or cancellation, **deletes the partial file** (§8.3.7) —
 * [export] only reports which outcome happened: success, cancellation, or failure. Nothing
 * plaintext is ever written anywhere (§8.1.4).
 *
 * Key material is derived twice by design: once to write, once to prove the file really does open
 * with the passphrase the user was told to keep.
 */
class ExportCoordinator(
    private val iterations: Int = BackupHeader.DEFAULT_ITERATIONS,
    private val isCancelled: () -> Boolean = { false },
    private val onProgress: (BackupProgress) -> Unit = {},
    private val now: () -> Long = { System.currentTimeMillis() },
) {

    /** What the export screen reports on success (SCR-43): the file is verified, not just written. */
    data class Result(
        val manifest: BackupManifest,
        val bytesWritten: Long,
        val elapsedMillis: Long,
    )

    /**
     * @param openDestination opens a fresh stream on the user-chosen document.
     * @param reopenDestination opens the *same* document again, for post-write verification.
     * @param source the database snapshot; closed by this method on every path.
     * @param passphrase held by the caller, never zeroed here (it may be reused after a failure).
     * @throws BackupCancelledException the caller asked to stop; the partial file must be deleted.
     * @throws BackupException [BackupError.AUTH_FAILED] when the file does not match what was
     * written ("النسخة غير سليمة — أعد التصدير"), or [BackupError.IO_FAILURE] for a destination or
     * local I/O failure.
     */
    fun export(
        openDestination: () -> OutputStream,
        reopenDestination: () -> InputStream,
        source: BackupSource,
        passphrase: CharArray,
        appVersion: String,
        roomSchemaVersion: Int,
    ): Result {
        val startedAt = now()
        try {
            if (isCancelled()) throw BackupCancelledException()
            onProgress(BackupProgress(BackupProgress.Phase.PREPARING))

            val salt = ByteArray(BackupHeader.SALT_BYTES).also { SecureRandom().nextBytes(it) }
            val header = BackupHeader(
                formatVersion = BackupHeader.FORMAT_VERSION,
                kdf = KdfId.PBKDF2_HMAC_SHA256,
                iterations = iterations,
                salt = salt,
                cipher = CipherId.AES_GCM_HKDF_STREAMING_1MB,
                // The header is authenticated as associated data (07 §8.2), so it is fixed before the
                // first byte: changing it later makes decryption fail.
                createdAtMillis = startedAt,
            )

            val aead = BackupCrypto.streamingAead(
                BackupCrypto.deriveKey(passphrase, header.salt, header.iterations),
            )
            if (isCancelled()) throw BackupCancelledException()
            val counting = CountingOutputStream(openDestination())
            val written = counting.use { out ->
                BackupWriter(isCancelled, onProgress)
                    .write(out, header, aead, source, appVersion, roomSchemaVersion)
            }
            val bytesWritten = counting.count

            onProgress(BackupProgress(BackupProgress.Phase.VERIFYING))
            val readBack = RestoreCoordinator(isCancelled).verify(reopenDestination(), passphrase)
            // The reader has already checked every entry against its own manifest; this compares
            // that manifest with the one we just produced, so a truncated or stale write cannot be
            // reported as success (§8.3.6, FR-BAK-04).
            if (readBack != written) throw BackupException(BackupError.AUTH_FAILED)

            return Result(readBack, bytesWritten, now() - startedAt)
        } catch (e: IOException) {
            throw BackupException(BackupError.IO_FAILURE, e)
        } catch (e: GeneralSecurityException) {
            throw BackupException(BackupError.IO_FAILURE, e)
        } finally {
            // The database source owns a read transaction that has to be released even when the
            // write fails or is cancelled. Closing is not part of the BackupSource contract because
            // a pure in-memory source has nothing to release.
            if (source is Closeable) source.close()
        }
    }

    /**
     * Counts what reaches the destination so the success state can show a real size (SCR-43), and
     * tolerates the double close, because the writer closes the stream itself.
     */
    private class CountingOutputStream(private val delegate: OutputStream) : OutputStream() {
        var count: Long = 0
            private set

        private var closed = false

        override fun write(b: Int) {
            delegate.write(b)
            count += 1
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            delegate.write(b, off, len)
            count += len
        }

        override fun flush() = delegate.flush()

        override fun close() {
            if (closed) return
            closed = true
            delegate.close()
        }
    }
}
