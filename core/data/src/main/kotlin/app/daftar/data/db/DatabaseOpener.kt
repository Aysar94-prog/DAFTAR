package app.daftar.data.db

import android.content.Context
import android.os.Build
import android.os.Trace
import androidx.room.Room
import app.daftar.data.logging.SafeLog
import app.daftar.data.security.SecureResult
import app.daftar.data.security.SecureStorageError
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory

/** Outcome of opening the encrypted database; failures map to the recovery screen (SCR-40). */
sealed interface DatabaseState {
    data object Opening : DatabaseState
    data class Ready(val database: AppDatabase) : DatabaseState
    /** Wrapped key missing/invalid or Keystore unusable. Nothing has been deleted. */
    data object KeyUnavailable : DatabaseState
    /** The file could not be opened with the key (corrupt, or key mismatch). Nothing deleted. */
    data object Corrupt : DatabaseState
    /** Upgrade failed; encrypted pre-upgrade data was preserved for retry or export recovery. */
    data object MigrationFailed : DatabaseState
}

/**
 * Opens [AppDatabase] over SQLCipher. Never deletes or recreates files on failure (06 §6.3) and
 * never enables destructive migration. Must be called off the main thread.
 */
class DatabaseOpener(private val context: Context, private val keyProvider: DbKeyProvider,
    private val beforeOpen: () -> Unit = {},
    private val faultInjector: (String) -> Unit = {}) {

    fun open(onKeyAvailable: () -> Unit = {}): DatabaseState {
        try { traceSection("daftar_restore_recovery") { beforeOpen() } } catch (_: Exception) {
            SafeLog.w(TAG, "RESTORE_RECOVERY_FAILED")
            return DatabaseState.Corrupt
        }
        val passphrase = when (val p = traceSection("daftar_db_key_fetch") { keyProvider.passphrase() }) {
            is SecureResult.Success -> p.value
            is SecureResult.Failure -> {
                SafeLog.w(TAG, "DB_KEY_${p.error.name}")
                return if (p.error == SecureStorageError.TAMPERED || p.error == SecureStorageError.MALFORMED) {
                    DatabaseState.Corrupt
                } else {
                    DatabaseState.KeyUnavailable
                }
            }
        }
        onKeyAvailable()
        traceSection("daftar_sqlcipher_runtime") { ensureNativeLibraryLoaded() }
        val recovery = MigrationRecovery(context, passphrase, faultInjector)
        val migrated = try { traceSection("daftar_migration_prepare") { recovery.prepare() } } catch (failure: Exception) {
            SafeLog.e(TAG, "DB_MIGRATION_PREPARE_FAILED", failure)
            return DatabaseState.Corrupt
        }
        // The factory holds this array for the lifetime of the open helper, so it is not zeroed
        // here (Kotlin/Java cannot guarantee in-memory wiping anyway — 06 §6.1 limitation).
        val rawKey = try { SqlCipherKey.raw(passphrase) } catch (_: IllegalArgumentException) {
            SafeLog.w(TAG, "DB_KEY_MALFORMED")
            return DatabaseState.Corrupt
        }
        val factory = SupportOpenHelperFactory(rawKey)
        val db = Room.databaseBuilder(context, AppDatabase::class.java, AppDatabase.FILE_NAME)
            .openHelperFactory(factory)
            .addMigrations(object : androidx.room.migration.Migration(1, 2) {
                override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                    AppDatabase.MIGRATION_1_2.migrate(db)
                    faultInjector("migration.changed")
                }
            })
            .addMigrations(object : androidx.room.migration.Migration(2, 3) {
                override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                    AppDatabase.MIGRATION_2_3.migrate(db)
                    faultInjector("migration.changed")
                }
            })
            .addCallback(AppDatabase.SchemaCallback)
            .build()
        return try {
            // Room opens lazily; force the open now so a wrong key or corrupt file is detected here.
            traceSection("daftar_room_open") {
                db.openHelper.writableDatabase.query("SELECT count(*) FROM sqlite_master").use { it.moveToFirst() }
            }
            faultInjector("migration.opened")
            traceSection("daftar_startup_integrity") { StartupIntegrity.verify(db, migrated) }
            faultInjector("migration.validated")
            traceSection("daftar_migration_complete") { recovery.completed() }
            DatabaseState.Ready(db)
        } catch (e: Exception) {
            // Room also throws IllegalStateException for an invalid or missing migration.
            SafeLog.e(TAG, "DB_OPEN_FAILED", e)
            db.close()
            if (migrated) {
                try { recovery.rollback() } catch (rollback: Exception) {
                    SafeLog.e(TAG, "DB_MIGRATION_ROLLBACK_PENDING", rollback)
                }
                DatabaseState.MigrationFailed
            } else DatabaseState.Corrupt
        }
    }

    companion object {
        /** Loads public native code only; never opens a database or unwraps a key. */
        fun warmRuntime() { ensureNativeLibraryLoaded() }
        private const val TAG = "DatabaseOpener"
        @Volatile private var loaded = false

        private fun ensureNativeLibraryLoaded() {
            if (!loaded) synchronized(this) {
                if (!loaded) {
                    System.loadLibrary("sqlcipher")
                    loaded = true
                }
            }
        }
    }
}

private inline fun <T> traceSection(name: String, block: () -> T): T {
    if (Build.VERSION.SDK_INT < 29 || !Trace.isEnabled()) return block()
    Trace.beginSection(name)
    return try { block() } finally { Trace.endSection() }
}
