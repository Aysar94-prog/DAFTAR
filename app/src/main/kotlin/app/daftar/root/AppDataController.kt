package app.daftar.root

import app.daftar.data.db.DatabaseOpener
import app.daftar.data.db.DatabaseState
import app.daftar.data.logging.SafeLog
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first

/**
 * Opens the encrypted database once per process, after the first unlock, off the main thread,
 * then runs start-up recovery for interrupted imports (08 §2). Failures surface as
 * [DatabaseState.KeyUnavailable] / [DatabaseState.Corrupt] for SCR-40; nothing is ever deleted
 * automatically.
 */
class AppDataController(
    private val opener: DatabaseOpener,
    private val attachments: AttachmentGraph,
    private val ioDispatcher: CoroutineDispatcher,
    private val clock: app.daftar.domain.time.AppClock,
) {
    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val _state = MutableStateFlow<DatabaseState>(DatabaseState.Opening)
    val state: StateFlow<DatabaseState> = _state.asStateFlow()
    private var started = false
    private val unlockGate = DueUnlockGate(scope)
    val duePending: StateFlow<Boolean> = unlockGate.pending

    suspend fun prepareUnlock() {
        ensureOpen()
        val result = state.first { it != DatabaseState.Opening }
        if (result is DatabaseState.Ready) app.daftar.performance.PerformanceTrace.stage("daftar_due_reconcile") {
            unlockGate.prepare {
                app.daftar.data.ops.FinancialOps(result.database, clock).reconcileDueChecks()
            }
        }
    }

    /** Idempotent: opens once; call again via [retry] after a failure. */
    @Synchronized
    fun ensureOpen() {
        if (started) return
        started = true
        scope.launch {
            var attachmentPreparation: kotlinx.coroutines.Deferred<Unit>? = null
            val launchAttachmentPreparation = this
            val result = app.daftar.performance.PerformanceTrace.stage("daftar_database_open") {
                opener.open {
                    attachmentPreparation = launchAttachmentPreparation.async {
                        runCatching { app.daftar.performance.PerformanceTrace.stage("daftar_attachment_prepare") {
                            attachments.prepareStore()
                        } }.onFailure { SafeLog.e(TAG, "ATTACHMENT_PREPARE_FAILED", it) }
                    }
                }
            }
            if (result is DatabaseState.Ready) {
                attachmentPreparation?.await()
                runCatching { app.daftar.performance.PerformanceTrace.stage("daftar_attachment_recovery") {
                    val service = attachments.importService(result.database)
                    service?.recover()
                } }
                    .onFailure { SafeLog.e(TAG, "IMPORT_RECOVERY_FAILED", it) }
            } else attachmentPreparation?.cancel()
            _state.value = result
        }
    }

    @Synchronized
    fun retry() {
        if (_state.value is DatabaseState.Ready) return
        _state.value = DatabaseState.Opening
        started = false
        ensureOpen()
    }

    private companion object {
        const val TAG = "AppDataController"
    }
}
