package app.daftar.data.backup

import android.content.Context
import java.io.Closeable
import java.io.InputStream
import java.time.LocalDate

/** Owns a fully authenticated/validated private candidate. No live file is renamed by preparation.
 * The eventual commit protocol must take ownership explicitly; close discards the entire candidate.
 */
class PreparedRestore internal constructor(
    val workspace: RestoreWorkspace,
    val manifest: BackupManifest,
    val settings: JsonValue,
    val finances: RestoreFinancialValidator.Summary,
) : Closeable {
    internal var handedToCommit = false
    internal var discarded = false
    @Synchronized override fun close() {
        if (!handedToCommit && !discarded) { workspace.close(); discarded = true }
    }
}

enum class RestorePhase { DECRYPTING, VALIDATING_DATA, VALIDATING_ATTACHMENTS }

class RestorePreparation(private val context: Context) {
    fun prepare(
        input: InputStream,
        passphrase: CharArray,
        today: LocalDate,
        isCancelled: () -> Boolean = { false },
        onPhase: (RestorePhase) -> Unit = {},
        faultInjector: (String) -> Unit = {},
    ): PreparedRestore = input.use { source ->
        val workspace = RestoreWorkspace.create(context)
        try {
            RestoreCandidate.create(context, workspace, isCancelled).use { candidate ->
                onPhase(RestorePhase.DECRYPTING)
                var finances: RestoreFinancialValidator.Summary? = null
                val loaded = RestoreTableLoader(workspace, candidate.database, faultInjector).load(
                    source, passphrase, candidate.attachments::write, isCancelled,
                    validateBeforeCommit = {
                        onPhase(RestorePhase.VALIDATING_DATA)
                        finances = RestoreFinancialValidator(candidate.database.openHelper.writableDatabase, today, isCancelled).validate(it.manifest)
                        onPhase(RestorePhase.VALIDATING_ATTACHMENTS)
                        candidate.attachments.verify(it.manifest)
                        faultInjector("restore.financial.validated")
                    },
                )
                if (isCancelled()) throw BackupCancelledException()
                candidate.installMutationGuards(faultInjector)
                // All SQLite connections close before UI confirmation or a future file switch.
                candidate.database.openHelper.writableDatabase.query("PRAGMA wal_checkpoint(TRUNCATE)").use {
                    if (!it.moveToFirst() || it.getInt(0) != 0) throw RestoreValidationException()
                }
                faultInjector("restore.prepared")
                if (isCancelled()) throw BackupCancelledException()
                PreparedRestore(workspace, loaded.manifest, loaded.settings, checkNotNull(finances))
            }
        } catch (failure: Exception) {
            try { workspace.close() } catch (cleanup: Exception) { failure.addSuppressed(cleanup) }
            throw failure
        }
    }
}
