package app.daftar.data.attachment

import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.StreamingAead
import com.google.crypto.tink.streamingaead.PredefinedStreamingAeadParameters
import com.google.crypto.tink.streamingaead.StreamingAeadConfig
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PrivateFileStoreTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var aead: StreamingAead

    @Before
    fun setUp() {
        StreamingAeadConfig.register()
        aead = KeysetHandle.generateNew(PredefinedStreamingAeadParameters.AES256_GCM_HKDF_4KB)
            .getPrimitive(RegistryConfiguration.get(), StreamingAead::class.java)
    }

    private fun store(space: Long = Long.MAX_VALUE, max: Long = PrivateFileStore.DEFAULT_MAX_BYTES) =
        PrivateFileStore(tmp.root, aead, { space }, max)

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun <T> StoreResult<T>.ok(): T = (this as StoreResult.Ok<T>).value

    @Test
    fun exportDefersDeletionAcrossStoreInstancesUntilLastLeaseCloses() {
        val exporter = store()
        val cleaner = store()
        val staged = exporter.stage(ByteArrayInputStream(byteArrayOf(1, 2, 3)), 3).ok()
        exporter.promote(staged).ok()
        val first = exporter.deferDeletion()
        val second = cleaner.deferDeletion()
        try {
            assertFalse(cleaner.delete(staged.privateFileId))
            assertTrue(exporter.exists(staged.privateFileId))
            first.close()
            first.close() // release is idempotent
            assertTrue(exporter.exists(staged.privateFileId))
        } finally { first.close(); second.close() }
        assertFalse(exporter.exists(staged.privateFileId))
    }

    @Test
    fun stageVerifyPromoteRead() {
        val s = store()
        val content = Random(1).nextBytes(300_000)
        val staged = s.stage(ByteArrayInputStream(content), content.size.toLong()).ok()
        assertEquals(content.size.toLong(), staged.sizeBytes)
        assertEquals(sha256(content), staged.sha256Hex)
        s.verify(staged).ok()
        s.promote(staged).ok()
        assertFalse(staged.stagingFile.exists())
        assertArrayEquals(content, s.openForRead(staged.privateFileId).ok().use { it.readBytes() })
    }

    // TC-SEC-06: the private copy on disk is ciphertext, not the original bytes.
    @Test
    fun storedFileIsEncrypted() {
        val s = store()
        val jpegHeader = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte())
        val content = jpegHeader + ByteArray(5_000) { 'A'.code.toByte() }
        val staged = s.stage(ByteArrayInputStream(content), null).ok()
        s.promote(staged).ok()
        val onDisk = s.storeFile(staged.privateFileId).readBytes()
        assertFalse(onDisk.copyOf(4).contentEquals(jpegHeader))
        assertFalse(String(onDisk, Charsets.ISO_8859_1).contains("AAAAAAAAAA"))
    }

    // Tampering with one byte is detected (TC-DOC-09).
    @Test
    fun flippedByteIsDetectedAsCorrupt() {
        val s = store()
        val content = Random(2).nextBytes(50_000)
        val staged = s.stage(ByteArrayInputStream(content), null).ok()
        s.promote(staged).ok()
        val file = s.storeFile(staged.privateFileId)
        val bytes = file.readBytes().also { it[it.size / 2] = (it[it.size / 2].toInt() xor 1).toByte() }
        file.writeBytes(bytes)
        assertEquals(StoreResult.Failed(StoreError.CORRUPT), s.verifyStored(staged.privateFileId, staged.sizeBytes, staged.sha256Hex))
    }

    // Associated data binds a file to its id: swapping two files is detected.
    @Test
    fun swappedFilesAreDetected() {
        val s = store()
        val a = s.stage(ByteArrayInputStream(Random(3).nextBytes(1_000)), null).ok().also { s.promote(it).ok() }
        val b = s.stage(ByteArrayInputStream(Random(4).nextBytes(1_000)), null).ok().also { s.promote(it).ok() }
        val fa = s.storeFile(a.privateFileId)
        val fb = s.storeFile(b.privateFileId)
        val tmpBytes = fa.readBytes()
        fa.writeBytes(fb.readBytes())
        fb.writeBytes(tmpBytes)
        assertEquals(StoreResult.Failed(StoreError.CORRUPT), s.verifyStored(a.privateFileId, a.sizeBytes, a.sha256Hex))
    }

    @Test
    fun oversizedSourceIsRejectedWhileStreamingAndLeavesNoFile() {
        val s = store(max = 10_000)
        val result = s.stage(ByteArrayInputStream(ByteArray(20_000)), null) // size unknown up front
        assertEquals(StoreResult.Failed(StoreError.TOO_LARGE), result)
        assertTrue(s.stagingDir.listFiles()!!.isEmpty())
        assertEquals(StoreResult.Failed(StoreError.TOO_LARGE), s.stage(ByteArrayInputStream(ByteArray(1)), 20_000))
    }

    // Regression: the default free-space probe must work before the store directory exists.
    @Test
    fun firstImportIntoNonExistentRootUsesRealFreeSpace() {
        val fresh = PrivateFileStore(File(tmp.root, "not/yet/created"), aead)
        val result = fresh.stage(ByteArrayInputStream(ByteArray(1_000)), null)
        assertTrue("expected Ok, got $result", result is StoreResult.Ok)
    }

    @Test
    fun lowStorageIsRejectedUpFront() {
        assertEquals(StoreResult.Failed(StoreError.LOW_STORAGE), store(space = 1_000).stage(ByteArrayInputStream(ByteArray(10)), 10))
    }

    @Test
    fun interruptedSourceLeavesNoStagingFile() {
        val s = store()
        val failing = object : InputStream() {
            var n = 0
            override fun read(): Int = if (n++ < 70_000) 1 else throw IOException("source gone")
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (n > 70_000) throw IOException("source gone")
                val k = minOf(len, 8_192); n += k; return k
            }
        }
        assertEquals(StoreResult.Failed(StoreError.IO_INTERRUPTED), s.stage(failing, null))
        assertTrue(s.stagingDir.listFiles()!!.isEmpty())
    }

    @Test
    fun invalidIdsCannotEscapeTheStoreDirectory() {
        try {
            store().storeFile("../../databases/daftar.db")
            throw AssertionError("expected rejection")
        } catch (expected: IllegalArgumentException) {
        }
        assertFalse(File(tmp.root, "databases").exists())
    }
}
