package app.daftar.data.backup

import java.io.FilterInputStream
import java.io.InputStream

/** Verifies a candidate before staging. Does not restore or modify the live database.
 * Staging, invariant validation and atomic commit are still required by M05-P04-T03.
 */
class RestoreCoordinator(
    private val isCancelled: () -> Boolean = { false },
    private val onProgress: (BackupProgress) -> Unit = {},
) {
    fun verify(input: InputStream, passphrase: CharArray): BackupManifest {
        fun checkCancellation() {
            if (isCancelled()) throw BackupCancelledException()
        }
        // BackupReader owns header parsing, key derivation and authenticated decryption.
        // Checking every read also allows cancellation during large attachment verification.
        val cancellable = object : FilterInputStream(input) {
            override fun read(): Int {
                checkCancellation()
                return `in`.read()
            }
            override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                checkCancellation()
                return `in`.read(bytes, offset, length)
            }
        }
        return cancellable.use {
            checkCancellation()
            onProgress(BackupProgress(BackupProgress.Phase.VERIFYING))
            BackupReader(it, passphrase).read()
        }
    }
}
