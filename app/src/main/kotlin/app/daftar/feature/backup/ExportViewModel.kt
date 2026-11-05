package app.daftar.feature.backup

import android.content.Intent
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.daftar.R
import app.daftar.data.backup.*
import app.daftar.data.security.LockClock
import app.daftar.data.security.PinVerifier
import app.daftar.root.LedgerGraph
import app.daftar.work.ReminderSettings
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.SharingStarted

internal val Context.exportHistory by preferencesDataStore(name = "export_history")

internal fun acceptablePassphrase(value: String): Boolean = value.length >= 10 &&
    value.lowercase().trim() !in setOf("1234567890", "12345678901", "123456789012", "password123", "qwertyuiop", "abcdefghij") &&
    value.toSet().size >= 4

data class ExportState(
    val authorized: Boolean = false,
    val busy: Boolean = false,
    val progress: BackupProgress? = null,
    val message: Int? = null,
    val bytesWritten: Long? = null,
    val fileName: String? = null,
    val exportedAt: Long? = null,
    val cleanupFailed: Boolean = false,
)

/** Secrets are memory-only; SavedStateHandle contains only a pending document URI for cleanup. */
@HiltViewModel
class ExportViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val graph: LedgerGraph,
    private val verifier: PinVerifier,
    private val clock: LockClock,
    private val reminders: ReminderSettings,
    private val saved: SavedStateHandle,
) : ViewModel() {
    // No PIN set (skipped at setup): there is nothing to re-enter; the export passphrase still protects the file.
    private val mutable = MutableStateFlow(ExportState(authorized = !verifier.isEnrolled()))
    val state = mutable.asStateFlow()
    val lastSuccess = context.exportHistory.data.map { it[longPreferencesKey("last_success_at")] }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val emptyData = graph.db.invalidationTracker.createFlow("money_movement", "debt", "check_instrument", "document", "obligation", "opening_balance")
        .map {
            withContext(Dispatchers.IO) {
                val empty: Boolean? = graph.db.openHelper.readableDatabase.query(
                    "SELECT (SELECT COUNT(*) FROM money_movement)+(SELECT COUNT(*) FROM debt)+" +
                        "(SELECT COUNT(*) FROM check_instrument)+(SELECT COUNT(*) FROM document)+" +
                        "(SELECT COUNT(*) FROM obligation)+(SELECT COUNT(*) FROM opening_balance)",
                ).use { it.moveToFirst(); it.getLong(0) == 0L }
                empty
            }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    private val journal = PendingExportJournal(context.exportHistory)
    private val cancelled = AtomicBoolean(false)
    private var passphrase: CharArray? = null

    init {
        viewModelScope.launch {
            val recovery = journal.recover { withContext(Dispatchers.IO) { deleteDocument(Uri.parse(it)) } }
            val legacy = saved.get<String>(PENDING)
            var failed = recovery.failed.isNotEmpty()
            var interrupted = recovery.attempted.isNotEmpty()
            if (legacy != null && !journal.hasDurableState() && legacy !in recovery.attempted && !journal.owns(legacy)) {
                interrupted = true
                if (withContext(Dispatchers.IO) { deleteDocument(Uri.parse(legacy)) }) saved.remove<String>(PENDING)
                else failed = true
            } else if (legacy != null && !journal.owns(legacy) && legacy !in recovery.failed) saved.remove<String>(PENDING)
            if (interrupted) mutable.value = mutable.value.copy(message = R.string.backup_interrupted, cleanupFailed = failed)
        }
    }

    fun authorize(pin: String) {
        if (mutable.value.busy) return
        cancelled.set(false)
        mutable.value = mutable.value.copy(busy = true, message = null)
        viewModelScope.launch {
            val secret = pin.toCharArray()
            val success = try {
                withContext(Dispatchers.Default) { runCatching { verifier.verify(secret, clock.sample()) is PinVerifier.Result.Success }.getOrDefault(false) }
            } finally { secret.fill('\u0000') }
            mutable.value = mutable.value.copy(busy = false, authorized = success && !cancelled.get(),
                message = if (success) null else R.string.backup_pin_failed)
        }
    }

    fun prepare(value: String): Boolean {
        if (!mutable.value.authorized || mutable.value.busy || !acceptablePassphrase(value)) return false
        passphrase?.fill('\u0000')
        passphrase = value.toCharArray()
        return true
    }

    fun destination(uri: Uri?) {
        if (uri == null) { clearSecret(); return }
        runCatching { context.contentResolver.takePersistableUriPermission(uri,
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
        saved[PENDING] = uri.toString()
        val secret = passphrase
        passphrase = null
        if (secret == null) {
            viewModelScope.launch {
                journal.begin(uri.toString())
                val deleted = withContext(Dispatchers.IO) { deleteDocument(uri) }
                if (deleted) { journal.finish(uri.toString()); saved.remove<String>(PENDING) }
                mutable.value = mutable.value.copy(message = R.string.backup_interrupted, cleanupFailed = !deleted)
            }
            return
        }
        cancelled.set(false)
        mutable.value = mutable.value.copy(busy = true, message = null, bytesWritten = null, cleanupFailed = false, fileName = null, exportedAt = null)
        viewModelScope.launch {
            var success = false
            var result: ExportCoordinator.Result? = null
            var message = R.string.backup_failed
            var fileName: String? = null
            var finishedAt: Long? = null
            try {
                journal.begin(uri.toString())
                val prefs = reminders.current()
                val settings = backupSettings(prefs)
                val document = SafExportDocument(context.contentResolver, uri)
                result = withContext(Dispatchers.IO) {
                    val store = graph.documentStore() ?: throw BackupException(BackupError.IO_FAILURE)
                    val version = context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "unknown"
                    val schema = graph.db.openHelper.readableDatabase.version
                    val source = DatabaseBackupSource(graph.db, store, settings)
                    ExportCoordinator(isCancelled = { cancelled.get() }, onProgress = {
                        mutable.value = mutable.value.copy(progress = it)
                    }).export(
                        document::openOutput,
                        document::openInput,
                        source, secret,
                        version, schema,
                    )
                }
                if (cancelled.get()) throw BackupCancelledException()
                fileName = withContext(Dispatchers.IO) { runCatching { document.displayName() }.getOrNull() }
                finishedAt = graph.clock.now().toEpochMilli()
                journal.complete(uri.toString()) {
                    if (cancelled.get()) throw BackupCancelledException()
                    it[longPreferencesKey("last_success_at")] = finishedAt
                    it[longPreferencesKey("last_row_count")] = result.manifest.totalRows
                    it[stringPreferencesKey("last_fingerprint")] = BackupFingerprint.of(result.manifest)
                }
                success = true
                message = R.string.backup_success
            } catch (_: BackupCancelledException) {
                message = R.string.backup_cancelled
            } catch (e: BackupException) {
                message = if (e.error == BackupError.AUTH_FAILED) R.string.backup_invalid else R.string.backup_failed
            } catch (_: Exception) {
                message = R.string.backup_failed
            } finally {
                secret.fill('\u0000')
                withContext(NonCancellable) {
                    val deleted = success || withContext(Dispatchers.IO) { deleteDocument(uri) }
                    if (deleted) {
                        journal.finish(uri.toString())
                        saved.remove<String>(PENDING)
                    }
                    mutable.value = mutable.value.copy(busy = false, authorized = !verifier.isEnrolled(), message = message,
                        bytesWritten = if (success) result?.bytesWritten else null, cleanupFailed = !deleted,
                        fileName = if (success) fileName else null, exportedAt = if (success) finishedAt else null)
                }
            }
        }
    }

    fun cancel() { cancelled.set(true); clearSecret(); mutable.value = mutable.value.copy(authorized = !verifier.isEnrolled()) }
    private fun clearSecret() { passphrase?.fill('\u0000'); passphrase = null }
    private fun deleteDocument(uri: Uri): Boolean = try {
        DocumentsContract.deleteDocument(context.contentResolver, uri)
    } catch (_: java.io.FileNotFoundException) {
        true // An earlier cleanup may have deleted the file just before the process died.
    } catch (_: Exception) { false }
    override fun onCleared() { cancel(); super.onCleared() }
    private companion object { const val PENDING = "pending_export_document" }
}
