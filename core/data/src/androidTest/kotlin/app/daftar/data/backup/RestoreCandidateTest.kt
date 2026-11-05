package app.daftar.data.backup

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.daftar.data.attachment.AttachmentKeyset
import app.daftar.data.attachment.PrivateFileStore
import app.daftar.data.attachment.StoreResult
import app.daftar.data.db.DbKeyProvider
import app.daftar.data.security.KeystoreWrapper
import app.daftar.data.security.SecureResult
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RestoreCandidateTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test fun freshWrappedKeysReopenDatabaseAndAttachmentWithOriginalId() {
        RestoreWorkspace.create(context).use { workspace ->
            val id = UUID.randomUUID().toString()
            val bytes = ByteArray(200_000) { (it % 251).toByte() }
            RestoreCandidate.create(context, workspace).use { candidate ->
                for (table in ExportSchema.TABLES) {
                    candidate.database.openHelper.readableDatabase.query("SELECT COUNT(*) FROM \"$table\"").use {
                        assertTrue(it.moveToFirst()); assertEquals(0L, it.getLong(0))
                    }
                }
                candidate.attachments.write(id, ByteArrayInputStream(bytes))
                try { candidate.attachments.write(id, ByteArrayInputStream(byteArrayOf(9))); fail("duplicate") }
                catch (_: IllegalStateException) { }
            }
            val wrapper = KeystoreWrapper()
            val aead = (AttachmentKeyset(wrapper, workspace.attachmentKeyFile) { true }.streamingAead() as SecureResult.Success).value
            val store = PrivateFileStore(workspace.attachmentsRoot, aead)
            (store.openForRead(id) as StoreResult.Ok).value.use { assertArrayEquals(bytes, it.readBytes()) }
            assertFalse(store.storeFile(id).readBytes().contentEquals(bytes))
            val key = (DbKeyProvider(wrapper, workspace.databaseKeyFile, workspace.databaseFile).passphrase() as SecureResult.Success).value
            try {
                val db = androidx.room.Room.databaseBuilder(context, app.daftar.data.db.AppDatabase::class.java, workspace.databaseFile.absolutePath)
                    .openHelperFactory(net.zetetic.database.sqlcipher.SupportOpenHelperFactory(app.daftar.data.db.SqlCipherKey.raw(key))).build()
                try { assertEquals(2, db.openHelper.readableDatabase.version) } finally { db.close() }
            } finally { key.fill(0) }
            RestoreWorkspace.create(context).use { other ->
                RestoreCandidate.create(context, other).use { }
                val otherKey = (DbKeyProvider(wrapper, other.databaseKeyFile, other.databaseFile).passphrase() as SecureResult.Success).value
                val firstKey = (DbKeyProvider(wrapper, workspace.databaseKeyFile, workspace.databaseFile).passphrase() as SecureResult.Success).value
                try { assertFalse(firstKey.contentEquals(otherKey)) } finally { firstKey.fill(0); otherKey.fill(0) }
                val otherAead = (AttachmentKeyset(wrapper, other.attachmentKeyFile) { false }.streamingAead() as SecureResult.Success).value
                try {
                    otherAead.newDecryptingStream(store.storeFile(id).inputStream(), id.toByteArray()).use { it.readBytes() }
                    fail("independent attachment keysets")
                } catch (_: IOException) { }
            }
        }
    }

    @Test fun interruptedAndCancelledAttachmentLeavesNoPartialFileAndDoesNotCloseEntry() {
        RestoreWorkspace.create(context).use { workspace ->
            var cancelled = false
            RestoreCandidate.create(context, workspace) { cancelled }.use { candidate ->
                val id = UUID.randomUUID().toString()
                var closed = false
                val source = object : InputStream() {
                    override fun read(): Int = throw IOException("interrupted")
                    override fun close() { closed = true }
                }
                try { candidate.attachments.write(id, source); fail("interruption") } catch (_: IOException) { }
                assertFalse(closed)
                assertTrue(java.io.File(workspace.attachmentsRoot, "store").list()!!.isEmpty())
                val cancelling = object : ByteArrayInputStream(ByteArray(100_000)) {
                    override fun read(b: ByteArray, off: Int, len: Int): Int {
                        cancelled = true
                        return super.read(b, off, len)
                    }
                }
                try { candidate.attachments.write(id, cancelling); fail("cancel") } catch (_: BackupCancelledException) { }
                assertTrue(java.io.File(workspace.attachmentsRoot, "store").list()!!.isEmpty())
            }
        }
    }
}
