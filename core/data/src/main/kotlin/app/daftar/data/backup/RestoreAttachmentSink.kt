package app.daftar.data.backup

import app.daftar.data.attachment.PrivateFileStore
import app.daftar.data.attachment.StoreResult
import com.google.crypto.tink.StreamingAead
import java.io.InputStream
import java.io.RandomAccessFile
import java.io.IOException
import java.security.MessageDigest

/** Streams plaintext directly into the candidate's encrypted store, retaining the original AAD/id.
 * The caller must discard the entire workspace if container authentication or validation fails.
 * This does not close the ZIP entry stream supplied by BackupReader.
 */
class RestoreAttachmentSink(
    workspace: RestoreWorkspace,
    private val aead: StreamingAead,
    private val isCancelled: () -> Boolean = { false },
) {
    private val store = PrivateFileStore(workspace.attachmentsRoot, aead)

    fun write(privateFileId: String, source: InputStream) {
        if (isCancelled()) throw BackupCancelledException()
        val target = store.storeFile(privateFileId) // validates UUID before constructing the path
        check(target.createNewFile()) { "duplicate restore attachment" }
        try {
            target.outputStream().use { raw ->
                aead.newEncryptingStream(raw, privateFileId.toByteArray(Charsets.UTF_8)).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        if (isCancelled()) throw BackupCancelledException()
                        val count = source.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                    }
                }
            }
            RandomAccessFile(target, "rw").use { it.fd.sync() }
            if (isCancelled()) throw BackupCancelledException()
        } catch (failure: Exception) {
            target.delete()
            throw failure
        }
    }

    /** Re-reads the candidate ciphertext against the already authenticated container manifest. */
    fun verify(manifest: BackupManifest) {
        val expected = manifest.attachments.map { it.privateFileId }.toSet()
        if (store.storeDir.list()?.toSet() != expected) throw RestoreValidationException()
        for (attachment in manifest.attachments) {
            if (isCancelled()) throw BackupCancelledException()
            val input = when (val opened = store.openForRead(attachment.privateFileId)) {
                is StoreResult.Ok -> opened.value
                is StoreResult.Failed -> throw RestoreValidationException()
            }
            val digest = MessageDigest.getInstance("SHA-256")
            var size = 0L
            try {
                input.use { source ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        if (isCancelled()) throw BackupCancelledException()
                        val count = source.read(buffer)
                        if (count < 0) break
                        size = Math.addExact(size, count.toLong())
                        digest.update(buffer, 0, count)
                    }
                }
            } catch (failure: IOException) { throw RestoreValidationException(failure) }
            val hash = digest.digest().joinToString("") { "%02x".format(it) }
            if (size != attachment.sizeBytes || hash != attachment.sha256) throw RestoreValidationException()
        }
    }
}
