package app.daftar.data.backup

import android.content.Context
import java.io.Closeable
import java.io.File
import java.util.UUID

/** An owned candidate under no_backup/restore; never names the live database or live keys. */
class RestoreWorkspace private constructor(val root: File, private val parent: File) : Closeable {
    val databaseFile: File get() = File(root, "restored.db")
    val databaseKeyFile: File get() = File(root, "db_passphrase.wrapped")
    val attachmentsRoot: File get() = File(root, "attachments")
    val attachmentKeyFile: File get() = File(root, "attachments_keyset.wrapped")

    override fun close() {
        check(root.canonicalFile.parentFile == parent && UUID.fromString(root.name).toString() == root.name)
        check(root.deleteRecursively()) { "could not clean restore candidate" }
    }
    companion object {
        fun create(context: Context): RestoreWorkspace {
            val parent = File(context.noBackupFilesDir, "restore").canonicalFile
            check(parent.isDirectory || parent.mkdirs())
            val root = File(parent, UUID.randomUUID().toString()).canonicalFile
            check(root.parentFile == parent && root.mkdir())
            return RestoreWorkspace(root, parent)
        }
    }
}
