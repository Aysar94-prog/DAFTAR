package app.daftar.data.db

import android.content.Context
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import net.zetetic.database.sqlcipher.SQLiteDatabase

/** Encrypted, fsynced pre-upgrade copy. Presence means Ready was never published, so a later
 * process restores it before retrying. Key-scoped paths prevent an old failed upgrade from
 * overwriting a subsequently restored book (restores generate a fresh database key).
 * All callers must close their database before rollback; no open connections may see a swap.
 */
internal class MigrationRecovery(context: Context, private val key: ByteArray,
    private val faultInjector: (String) -> Unit = {}) {
    private val database = context.getDatabasePath(AppDatabase.FILE_NAME)
    private val fingerprint = MessageDigest.getInstance("SHA-256").digest(key).let { digest ->
        val digits = "0123456789abcdef"
        CharArray(digest.size * 2) { index ->
            val value = digest[index / 2].toInt() and 255
            digits[if (index % 2 == 0) value ushr 4 else value and 15]
        }.concatToString()
    }
    private val root = File(context.noBackupFilesDir, "migration/$fingerprint")
    private var snapshot: File? = null

    fun prepare(): Boolean {
        // Only one historical production schema exists. Never select a partial temporary copy.
        val previous = File(root, "pre_migration_v1.db")
        if (previous.exists()) {
            snapshot = previous
            rollback()
        }
        if (!database.exists()) return false
        val version = open(SQLiteDatabase.OPEN_READONLY).use { it.version }
        if (version !in 1 until CURRENT_VERSION) return false
        // Merge a hot WAL before copying; copying only the main file without this loses commits.
        open(SQLiteDatabase.OPEN_READWRITE).use { sql ->
            sql.query("PRAGMA wal_checkpoint(TRUNCATE)").use {
                check(it.moveToFirst() && it.getInt(0) == 0) { "Migration checkpoint busy" }
            }
        }
        val target = File(root, "pre_migration_v$version.db")
        if (!target.exists()) copyAtomically(database, target)
        snapshot = target
        return true
    }

    fun rollback() {
        val source = snapshot ?: return
        // A crash anywhere here leaves the immutable snapshot for the next process to retry.
        for (suffix in listOf("-wal", "-shm", "-journal")) {
            val sidecar = File(database.path + suffix)
            check(!sidecar.exists() || sidecar.delete()) { "Migration sidecar cleanup failed" }
        }
        copyAtomically(source, database)
    }

    fun completed() {
        snapshot?.let { check(!it.exists() || it.delete()) { "Migration snapshot cleanup failed" } }
        if (root.exists()) syncDirectory(root)
        snapshot = null
    }

    private fun open(flags: Int): SQLiteDatabase =
        SqlCipherKey.openCompatible(database.path, key, flags, faultInjector)

    private fun copyAtomically(source: File, target: File) {
        val parent = checkNotNull(target.parentFile)
        check(parent.isDirectory || parent.mkdirs())
        val temporary = File.createTempFile(".migration-", ".tmp", parent)
        try {
            FileOutputStream(temporary).use { out ->
                source.inputStream().use { it.copyTo(out) }
                out.fd.sync()
            }
            Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            syncDirectory(parent)
            parent.parentFile?.let(::syncDirectory)
            if (parent == root) parent.parentFile?.parentFile?.let(::syncDirectory)
        } finally { temporary.delete() }
    }

    private fun syncDirectory(directory: File) {
        val descriptor = Os.open(directory.path, OsConstants.O_RDONLY, 0)
        try { Os.fsync(descriptor) } finally { Os.close(descriptor) }
    }

    companion object { const val CURRENT_VERSION = 2 }
}
