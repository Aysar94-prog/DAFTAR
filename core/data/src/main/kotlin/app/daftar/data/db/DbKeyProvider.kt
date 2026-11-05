package app.daftar.data.db

import app.daftar.data.security.AtomicFiles
import app.daftar.data.security.KeystoreWrapper
import app.daftar.data.security.SecureResult
import app.daftar.data.security.SecureStorageError
import java.io.File
import java.security.SecureRandom

/**
 * Provides the SQLCipher passphrase (ADR-008): 32 random bytes, wrapped with the Keystore key
 * [KeystoreWrapper.ALIAS_DB_PASSPHRASE] and stored in noBackupFilesDir.
 *
 * A new passphrase is generated only on first run (no database file yet). If the database exists
 * but its wrapped key is missing or unreadable, this reports an error and never generates a new
 * key — doing so would make existing data unreadable while hiding the problem (06 §6.3).
 */
class DbKeyProvider(
    private val keystore: KeystoreWrapper,
    private val wrappedKeyFile: File,
    private val databaseFile: File,
    private val random: SecureRandom = SecureRandom(),
) {
    fun passphrase(): SecureResult<ByteArray> {
        val stored = when (val r = AtomicFiles.read(wrappedKeyFile)) {
            is SecureResult.Failure -> return r
            is SecureResult.Success -> r.value
        }
        if (stored != null) return keystore.unwrap(KeystoreWrapper.ALIAS_DB_PASSPHRASE, stored)
        if (databaseFile.exists()) return SecureResult.Failure(SecureStorageError.KEY_UNAVAILABLE)

        val fresh = ByteArray(32).also(random::nextBytes)
        val wrapped = when (val w = keystore.wrap(KeystoreWrapper.ALIAS_DB_PASSPHRASE, fresh)) {
            is SecureResult.Failure -> return w
            is SecureResult.Success -> w.value
        }
        return when (val written = AtomicFiles.write(wrappedKeyFile, wrapped)) {
            is SecureResult.Failure -> written
            is SecureResult.Success -> SecureResult.Success(fresh)
        }
    }
}
