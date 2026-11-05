package app.daftar.data.security

import android.content.Context
import java.io.File

/**
 * Locations for secrets inside noBackupFilesDir, which is never included in any backup
 * (07 §2). Wrapped keys and the PIN verifier live here.
 */
class SecureDirs(context: Context) {
    private val root: File = context.noBackupFilesDir

    val keys: File get() = File(root, "keys").also { it.mkdirs() }
    val lock: File get() = File(root, "lock").also { it.mkdirs() }

    fun dbPassphraseFile(): File = File(keys, "db_passphrase.wrapped")
    fun pinVerifierFile(): File = File(lock, "pin_verifier")
    fun pinSkippedFile(): File = File(lock, "pin_skipped")
    fun attachmentsKeysetFile(): File = File(keys, "attachments_keyset.wrapped")
}
