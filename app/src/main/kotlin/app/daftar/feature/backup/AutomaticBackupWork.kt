package app.daftar.feature.backup

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.work.*
import app.daftar.data.backup.BackupFingerprint
import app.daftar.data.backup.DatabaseBackupSource
import app.daftar.data.backup.ExportCoordinator
import app.daftar.data.db.AppDatabase
import app.daftar.data.db.DatabaseState
import app.daftar.root.AppDataController
import app.daftar.root.LedgerGraph
import app.daftar.work.ReminderSettings
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.File
import java.io.IOException
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

@Singleton
internal class AutomaticBackupCoordinator @Inject constructor(
    @ApplicationContext private val context: Context,
    private val store: AutomaticBackupStore,
    private val graph: LedgerGraph,
    private val database: AppDataController,
    private val reminders: ReminderSettings,
) {
    private val mutex = Mutex()
    private val resolver get() = context.contentResolver
    private val work get() = WorkManager.getInstance(context)
    private fun localConstraints(tree: Uri?): Constraints = Constraints.Builder().setRequiresStorageNotLow(true)
        .apply { if (tree != null && isDriveBackupTree(tree)) setRequiredNetworkType(NetworkType.CONNECTED) }.build()
    private val mailConstraints = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
    private val uriGrant = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

    suspend fun start() = mutex.withLock {
        val state = store.current()
        state.destination?.let { scheduleLocal(Uri.parse(it.tree)) }
        if (state.mail != null && state.destination != null) scheduleMail()
    }

    suspend fun enableLocal(tree: Uri, secret: CharArray): Boolean = mutex.withLock {
        if (!isLocalBackupTree(tree)) return@withLock false
        resolver.takePersistableUriPermission(tree, uriGrant)
        val enabled = store.enableLocal(BackupDestination(tree.toString(), UUID.randomUUID().toString()), secret)
        if (enabled) { scheduleLocal(tree); runLocalNow(tree) }
        enabled
    }

    suspend fun disableLocal() = mutex.withLock {
        store.disableLocal()
        listOf(LOCAL_PERIODIC, LOCAL_NOW, MAIL_PERIODIC, MAIL_NOW).forEach(work::cancelUniqueWork)
    }

    suspend fun enableMail(address: BackupMailAddress, secret: CharArray): Boolean = mutex.withLock {
        val enabled = store.enableMail(address, secret)
        if (enabled) { scheduleMail(); runMailNow() }
        enabled
    }

    suspend fun disableMail() = mutex.withLock {
        store.disableMail()
        work.cancelUniqueWork(MAIL_PERIODIC)
        work.cancelUniqueWork(MAIL_NOW)
    }

    fun runLocalNow(tree: Uri? = null) {
        work.enqueueUniqueWork(LOCAL_NOW, ExistingWorkPolicy.REPLACE, OneTimeWorkRequestBuilder<AutomaticLocalBackupWorker>()
            .setConstraints(localConstraints(tree)).build())
    }

    private fun runMailNow() {
        work.enqueueUniqueWork(MAIL_NOW, ExistingWorkPolicy.KEEP, OneTimeWorkRequestBuilder<AutomaticMailBackupWorker>()
            .setConstraints(mailConstraints).build())
    }

    private fun scheduleLocal(tree: Uri) {
        // UPDATE so switching between device and Drive folders also switches the network requirement.
        work.enqueueUniquePeriodicWork(LOCAL_PERIODIC, ExistingPeriodicWorkPolicy.UPDATE,
            PeriodicWorkRequestBuilder<AutomaticLocalBackupWorker>(6, TimeUnit.HOURS).setConstraints(localConstraints(tree)).build())
    }

    private fun scheduleMail() {
        work.enqueueUniquePeriodicWork(MAIL_PERIODIC, ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<AutomaticMailBackupWorker>(6, TimeUnit.HOURS).setConstraints(mailConstraints).build())
    }

    suspend fun local(): Boolean = mutex.withLock {
        val state = store.current()
        val destination = state.destination ?: return@withLock true
        try {
            state.pending?.let { removePending(it) }
            val tree = Uri.parse(destination.tree)
            if (!hasGrant(tree)) { setLocalStatus("folder"); return@withLock true }
            val day = graph.clock.today()
            // If the user removed the latest file from the device, recreate it on the next run.
            val latest = state.files.firstOrNull { it.generation == destination.generation && exists(it.uri) }
            if (latest != null && state.checkedDay == day) {
                prune(state.files)
                return@withLock true
            }
            if (!context.getDatabasePath(AppDatabase.FILE_NAME).exists()) return@withLock true
            database.ensureOpen()
            if (withTimeoutOrNull(30_000) { database.state.first { it != DatabaseState.Opening } } !is DatabaseState.Ready) {
                setLocalStatus("failed")
                return@withLock false
            }
            val settings = backupSettings(reminders.current())
            val attachmentStore = graph.documentStore() ?: throw IOException()
            val db = graph.db
            val fingerprint = DatabaseBackupSource(db, attachmentStore, settings).use(BackupFingerprint::current)
            if (latest != null && fingerprint == state.fingerprint) {
                store.update { it.copy(checkedDay = day, localStatus = "unchanged") }
                prune(state.files)
                return@withLock true
            }
            val secret = store.passphrase(destination)
            if (secret == null) { setLocalStatus("key"); return@withLock true }
            try {
                val name = "daftar-auto-$day-${UUID.randomUUID()}.daftar"
                var pending = PendingBackup(destination.tree, name, null)
                store.update { it.copy(pending = pending) }
                val uri = DocumentsContract.createDocument(resolver, treeDocument(tree), "application/octet-stream", name)
                    ?: throw IOException()
                pending = pending.copy(uri = uri.toString())
                withContext(NonCancellable) { store.update { it.copy(pending = pending) } }
                val document = SafExportDocument(resolver, uri)
                val digest = MessageDigest.getInstance("SHA-256")
                val job = currentCoroutineContext()
                val result = ExportCoordinator(isCancelled = { !job.isActive }).export(
                    { DigestOutputStream(document.openOutput(), digest) }, document::openInput,
                    DatabaseBackupSource(db, attachmentStore, settings), secret,
                    context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "unknown",
                    db.openHelper.readableDatabase.version,
                )
                val file = SavedBackup(name, uri.toString(), day, destination.generation, result.bytesWritten, digest.digest().hex())
                val savedFingerprint = BackupFingerprint.of(result.manifest)
                val files = listOf(file) + state.files.filter { presence(Uri.parse(it.uri)) != false }
                withContext(NonCancellable) {
                    store.update { it.copy(files = files, pending = null, fingerprint = savedFingerprint,
                        checkedDay = day, localStatus = "saved", mailStatus = if (it.mail != null) "pending" else null) }
                }
                if (state.mail != null) runMailNow()
                prune(files)
                context.exportHistory.edit {
                    it[longPreferencesKey("last_success_at")] = graph.clock.now().toEpochMilli()
                    it[longPreferencesKey("last_row_count")] = result.manifest.totalRows
                    it[stringPreferencesKey("last_fingerprint")] = savedFingerprint
                }
                true
            } finally { secret.fill('\u0000') }
        } catch (e: CancellationException) {
            throw e
        } catch (_: SecurityException) {
            setLocalStatus("folder")
            true
        } catch (_: Exception) {
            setLocalStatus("failed")
            false
        }
    }

    suspend fun email(): Boolean = mutex.withLock {
        val state = store.current()
        val destination = state.destination ?: return@withLock true
        val address = state.mail ?: return@withLock true
        val file = state.files.firstOrNull { it.generation == destination.generation && exists(it.uri) }
            ?: return@withLock true
        if (state.lastSent == file.name) return@withLock true
        if (file.bytes !in 1..MAX_BACKUP_EMAIL_BYTES) {
            store.update { it.copy(mailStatus = "oversize") }
            return@withLock true
        }
        val secret = store.mailPassword(address)
        if (secret == null) {
            store.update { it.copy(mailStatus = "key") }
            return@withLock true
        }
        // Freeze only encrypted bytes in private storage, then compare their hash with the verified export.
        val staged = File(context.cacheDir, MAIL_STAGE)
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            val source = SafExportDocument(resolver, Uri.parse(file.uri))
            val job = currentCoroutineContext()
            source.openInput().buffered().use { input ->
                DigestOutputStream(staged.outputStream().buffered(), digest).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var count = 0L
                    while (true) {
                        job.ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        count += read
                        if (count > file.bytes) throw IOException()
                        output.write(buffer, 0, read)
                    }
                    if (count != file.bytes) throw IOException()
                }
            }
            if (digest.digest().hex() != file.sha256) {
                store.update { it.copy(mailStatus = "changed") }
                return@withLock true
            }
            BackupEmail().send(address, secret, file, staged::inputStream) { job.ensureActive() }
            withContext(NonCancellable) { store.update { it.copy(lastSent = file.name, mailStatus = "accepted") } }
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: BackupEmail.Rejected) {
            store.update { it.copy(mailStatus = if (e.code >= 500) "rejected" else "retry") }
            e.code >= 500
        } catch (_: Exception) {
            store.update { it.copy(mailStatus = "retry") }
            false
        } finally {
            secret.fill('\u0000')
            staged.delete()
        }
    }

    private fun hasGrant(uri: Uri): Boolean = isLocalBackupTree(uri) &&
        resolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission && it.isWritePermission }

    private fun treeDocument(tree: Uri): Uri = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))

    private fun exists(uri: String): Boolean = presence(Uri.parse(uri)) == true

    private fun presence(uri: Uri): Boolean? = try {
        resolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID), null, null, null)
            ?.use { it.moveToFirst() }
    } catch (_: java.io.FileNotFoundException) { false }
      catch (_: Exception) { null }

    private suspend fun removePending(pending: PendingBackup) {
        val tree = Uri.parse(pending.tree)
        if (!hasGrant(tree)) {
            // The user can select another folder even when a prior removable volume is gone.
            store.update { it.copy(pending = null) }
            return
        }
        val uri = pending.uri?.let(Uri::parse) ?: findOwnedFile(tree, pending.name)
        if (uri == null || delete(uri)) store.update { it.copy(pending = null) }
        else throw IOException()
    }

    private fun findOwnedFile(tree: Uri, name: String): Uri? {
        val columns = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME)
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        (resolver.query(children, columns, null, null, null) ?: throw IOException()).use { cursor ->
            while (cursor.moveToNext()) {
                if (cursor.getString(1) == name) return DocumentsContract.buildDocumentUriUsingTree(tree, cursor.getString(0))
            }
        }
        return null
    }

    private fun delete(uri: Uri): Boolean =
        presence(uri) == false || runCatching { DocumentsContract.deleteDocument(resolver, uri) }.getOrDefault(false)

    private suspend fun prune(files: List<SavedBackup>) {
        val retained = retainedBackups(files)
        val removed = mutableSetOf<String>()
        for (file in files.filter { it.name !in retained }) {
            val uri = Uri.parse(file.uri)
            try {
                if (presence(uri) == false || !matchesTrackedFile(file, uri) || delete(uri)) removed += file.name
            } catch (e: CancellationException) { throw e }
              catch (_: Exception) { /* Preserve ownership for a later retry if the provider is unavailable. */ }
        }
        if (removed.isNotEmpty()) store.update { it.copy(files = it.files.filterNot { f -> f.name in removed }) }
    }

    private suspend fun matchesTrackedFile(file: SavedBackup, uri: Uri): Boolean {
        val digest = MessageDigest.getInstance("SHA-256")
        SafExportDocument(resolver, uri).openInput().buffered().use { input ->
            var count = 0L
            val buffer = ByteArray(64 * 1024)
            while (true) {
                currentCoroutineContext().ensureActive()
                val read = input.read(buffer)
                if (read < 0) break
                count += read
                if (count > file.bytes) return false
                digest.update(buffer, 0, read)
            }
            return count == file.bytes && digest.digest().hex() == file.sha256
        }
    }

    private suspend fun setLocalStatus(status: String) = store.update { it.copy(localStatus = status) }
    private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }

    private companion object {
        const val LOCAL_PERIODIC = "auto-backup-local"
        const val LOCAL_NOW = "auto-backup-local-now"
        const val MAIL_PERIODIC = "auto-backup-mail"
        const val MAIL_NOW = "auto-backup-mail-now"
        const val MAIL_STAGE = "auto-backup-mail-stage.daftar"
    }
}

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface AutomaticBackupEntryPoint { fun automaticBackup(): AutomaticBackupCoordinator }

class AutomaticLocalBackupWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val worker = EntryPointAccessors.fromApplication(applicationContext, AutomaticBackupEntryPoint::class.java).automaticBackup()
        if (worker.local()) Result.success() else Result.retry()
    }
}

class AutomaticMailBackupWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val worker = EntryPointAccessors.fromApplication(applicationContext, AutomaticBackupEntryPoint::class.java).automaticBackup()
        if (worker.email()) Result.success() else Result.retry()
    }
}
