package app.daftar.data.security

import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AtomicFilesTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun writeThenReadReturnsContent() {
        val f = File(tmp.root, "keys/secret.bin")
        assertEquals(SecureResult.Success(Unit), AtomicFiles.write(f, byteArrayOf(1, 2, 3)))
        assertArrayEquals(byteArrayOf(1, 2, 3), AtomicFiles.read(f).getOrNull())
    }

    @Test
    fun overwriteReplacesWholeContentAndLeavesNoTempFiles() {
        val f = File(tmp.root, "v.bin")
        AtomicFiles.write(f, ByteArray(1000) { 7 })
        AtomicFiles.write(f, byteArrayOf(9))
        assertArrayEquals(byteArrayOf(9), f.readBytes())
        assertEquals(listOf("v.bin"), tmp.root.list()!!.toList())
    }

    @Test
    fun missingFileReadsAsNull() {
        assertNull(AtomicFiles.read(File(tmp.root, "absent")).getOrNull())
    }

    // Simulates a crash before the rename: the target keeps its old content; stale temps are removable.
    @Test
    fun interruptedWriteLeavesOldContentAndCleanupRemovesTemps() {
        val f = File(tmp.root, "pin")
        AtomicFiles.write(f, byteArrayOf(1))
        File(tmp.root, ".pin.123.tmp").writeBytes(byteArrayOf(2, 2))
        assertArrayEquals(byteArrayOf(1), f.readBytes())
        AtomicFiles.cleanupStaleTemps(tmp.root)
        assertEquals(listOf("pin"), tmp.root.list()!!.toList())
    }

    @Test
    fun unwritableTargetReportsIoFailure() {
        val blocker = tmp.newFile("blocker")
        val result = AtomicFiles.write(File(blocker, "child.bin"), byteArrayOf(1))
        assertTrue(result is SecureResult.Failure && result.error == SecureStorageError.IO_FAILURE)
    }
}
