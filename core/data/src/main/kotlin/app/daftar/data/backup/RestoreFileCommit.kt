package app.daftar.data.backup

import android.content.Context
import android.system.Os
import android.system.OsConstants
import app.daftar.data.db.AppDatabase
import app.daftar.data.security.AtomicFiles
import app.daftar.data.security.SecureDirs
import app.daftar.data.security.SecureResult
import java.io.File
import java.io.IOException
import java.util.UUID

class RestoreRestartRequiredException : Exception("restore requires a fresh process")

/** Durable redo journal for a private, previously validated candidate. Request only records intent;
 * it NEVER renames live files. Recovery must run in a fresh process before opening ANY live DB,
 * attachment stack, or DB-bound worker. A marker is not rolled back after it becomes durable.
 * Consumers must remain blocked until all four files/directories AND settings have been applied.
 */
class RestoreFileCommit internal constructor(
    private val restoreRoot: File,
    private val targets: Targets,
    private val owner: String = PROCESS_OWNER,
    private val syncDirectory: (File) -> Unit = ::syncAndroidDirectory,
    private val faultInjector: (String) -> Unit = {},
) {
    data class Targets(val database: File, val databaseKey: File, val attachments: File, val attachmentKey: File)
    private val marker get() = File(restoreRoot, "RESTORE_COMMITTING")
    private val completion get() = File(restoreRoot, "RESTORE_FINISHED")
    val pending: Boolean get() = marker.exists()
    val completed: Boolean get() = completion.exists()

    /** Takes ownership before publishing the marker. A caller's finally/VM cleanup cannot remove
     * a candidate whose redo journal is durable, including if an injected fault follows the write.
     */
    @Synchronized fun request(prepared: PreparedRestore) {
      synchronized(PROCESS_LOCK) {
       synchronized(prepared) {
        check(!prepared.discarded) { "restore candidate already discarded" }
        check(!pending) { "restore already pending" }
        prepared.handedToCommit = true
        try { requestCandidate(prepared.workspace.root, prepared.settings) }
        catch (failure: Exception) {
            if (!marker.exists()) prepared.handedToCommit = false
            throw failure
        }
      }
       }
    }

    internal fun requestCandidate(candidate: File, settings: JsonValue) {
      synchronized(PROCESS_LOCK) {
        check(!pending) { "restore already pending" }
        check(restoreRoot.isDirectory || restoreRoot.mkdirs())
        val root = checkedCandidate(candidate.name)
        check(candidate.canonicalFile == root)
        val slots = slots(root)
        val previous = File(root, "previous")
        check(!previous.exists())
        val livePaths = slots.values.map { it.second.canonicalFile }
        check(livePaths.toSet().size == livePaths.size)
        val hadTargets = linkedMapOf<String, JsonValue>()
        for ((name, paths) in slots) {
            val (source, target) = paths
            check(source.exists() && source.canonicalFile == source.absoluteFile)
            check(if (name == "attachments") source.isDirectory else source.isFile)
            check(!target.canonicalFile.toPath().startsWith(root.toPath()))
            hadTargets[name] = JsonValue.Bool(target.exists())
        }
        val journal = JsonValue.obj("version" to JsonValue.Num(1), "candidate" to JsonValue.Str(root.name),
            "owner" to JsonValue.Str(owner), "hadTargets" to JsonValue.Obj(hadTargets), "settings" to settings)
        val bytes = journal.toJson().toByteArray(Charsets.UTF_8)
        check(bytes.size <= MAX_JOURNAL_BYTES)
        // Candidate file contents were fsynced by SQLCipher/AtomicFiles/the attachment sink.
        // Persist their directory entries BEFORE making the redo marker durable.
        root.walkBottomUp().filter { it.isDirectory }.forEach { directory ->
            check(directory.canonicalFile.toPath().startsWith(root.toPath()))
            syncDirectory(directory)
        }
        faultInjector("restore.commit.before_marker")
        if (AtomicFiles.write(marker, bytes) !is SecureResult.Success) throw IOException("restore marker write failed")
        syncDirectory(restoreRoot)
        restoreRoot.parentFile?.let(syncDirectory)
        restoreRoot.parentFile?.parentFile?.let(syncDirectory)
        faultInjector("restore.commit.marked")
      }
    }

    /** Settings callback MUST be idempotent. Throwing keeps the journal and blocks all DB access;
     * startup retries the exact same candidate, even after an arbitrary rename or callback fault.
     */
    @Synchronized fun recover(applySettings: (JsonValue) -> Unit): Boolean {
        if (!pending) return false
        if (marker.length() > MAX_JOURNAL_BYTES) throw IOException("invalid restore marker")
        val journal = JsonReader.parse(marker.readText(Charsets.UTF_8)) as? JsonValue.Obj ?: throw IOException("invalid restore marker")
        check(journal.num("version") == 1L)
        if (journal.str("owner") == owner) throw RestoreRestartRequiredException()
        val root = checkedCandidate(checkNotNull(journal.str("candidate")))
        check(root.isDirectory)
        val hadTargets = checkNotNull(journal.obj("hadTargets"))
        val previous = File(root, "previous")
        check(previous.isDirectory || previous.mkdir())
        syncDirectory(root)
        // Old WAL/SHM must never be replayed against the new encrypted database.
        for (suffix in listOf("-wal", "-shm", "-journal")) {
            val old = File(targets.database.path + suffix)
            val saved = File(previous, "database$suffix")
            if (old.exists()) {
                check(!saved.exists())
                move(old, saved)
            }
            faultInjector("restore.commit.sidecar$suffix")
        }
        for ((name, paths) in slots(root)) {
            val (source, target) = paths
            val backup = File(previous, name)
            val hadTarget = (hadTargets[name] as? JsonValue.Bool)?.value ?: throw IOException("invalid restore marker")
            if (source.exists()) {
                check(source.canonicalFile == source.absoluteFile)
                if (target.exists()) {
                    check(hadTarget && !backup.exists())
                    move(target, backup)
                }
                faultInjector("restore.commit.$name.old_moved")
                check(!target.exists())
                move(source, target)
                faultInjector("restore.commit.$name.new_moved")
            } else {
                check(target.exists() && (!hadTarget || backup.exists())) { "incomplete restore slot" }
            }
        }
        faultInjector("restore.commit.files_applied")
        applySettings(checkNotNull(journal["settings"]))
        faultInjector("restore.commit.settings_applied")
        if (AtomicFiles.write(completion, root.name.toByteArray(Charsets.UTF_8)) !is SecureResult.Success) throw IOException("restore completion write failed")
        syncDirectory(restoreRoot)
        faultInjector("restore.commit.completion_written")
        check(marker.delete())
        syncDirectory(restoreRoot)
        faultInjector("restore.commit.marker_removed")
        check(root.deleteRecursively()) { "restore cleanup failed" }
        syncDirectory(restoreRoot)
        return true
    }

    /** Called only once during fresh-process startup, after recover, before user preparation. */
    @Synchronized fun discardUnmarkedCandidates() {
        check(!pending)
        AtomicFiles.cleanupStaleTemps(restoreRoot)
        restoreRoot.listFiles().orEmpty().filter { it.isDirectory && validId(it.name) }.forEach {
            check(it.canonicalFile.parentFile == restoreRoot.canonicalFile)
            check(it.deleteRecursively())
        }
        if (restoreRoot.exists()) syncDirectory(restoreRoot)
    }

    @Synchronized fun acknowledgeCompletion() {
        check(!pending)
        if (completion.exists()) { check(completion.delete()); syncDirectory(restoreRoot) }
    }

    private fun checkedCandidate(id: String): File {
        require(validId(id))
        val root = File(restoreRoot, id).canonicalFile
        check(root.parentFile == restoreRoot.canonicalFile)
        return root
    }
    private fun validId(id: String): Boolean = runCatching { UUID.fromString(id).toString() == id }.getOrDefault(false)
    private fun slots(root: File) = linkedMapOf(
        "database" to (File(root,"restored.db") to targets.database),
        "databaseKey" to (File(root,"db_passphrase.wrapped") to targets.databaseKey),
        "attachments" to (File(root,"attachments") to targets.attachments),
        "attachmentKey" to (File(root,"attachments_keyset.wrapped") to targets.attachmentKey),
    )
    private fun move(source: File, target: File) {
        val parent = checkNotNull(target.parentFile)
        check(parent.isDirectory || parent.mkdirs())
        if (!source.renameTo(target)) throw IOException("restore rename failed")
        syncDirectory(checkNotNull(source.parentFile))
        syncDirectory(parent)
        parent.parentFile?.let(syncDirectory)
    }

    companion object {
        private val PROCESS_LOCK = Any()
        private val PROCESS_OWNER = UUID.randomUUID().toString()
        private const val MAX_JOURNAL_BYTES = 256 * 1024
        fun forContext(context: Context): RestoreFileCommit {
            val dirs = SecureDirs(context)
            return RestoreFileCommit(File(context.noBackupFilesDir,"restore"), Targets(context.getDatabasePath(AppDatabase.FILE_NAME),
                dirs.dbPassphraseFile(), File(context.filesDir,"attachments"), dirs.attachmentsKeysetFile()))
        }
        private fun syncAndroidDirectory(directory: File) {
            val descriptor = Os.open(directory.path, OsConstants.O_RDONLY, 0)
            try { Os.fsync(descriptor) } finally { Os.close(descriptor) }
        }
    }
}
