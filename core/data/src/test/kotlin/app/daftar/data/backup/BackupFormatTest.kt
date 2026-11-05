package app.daftar.data.backup

import java.io.ByteArrayInputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupFormatTest {

    @Test
    fun headerIsFortyFourBytesAndRoundTrips() {
        val header = TestBackup.header()
        val bytes = header.toBytes()
        assertEquals(44, bytes.size)
        assertEquals(BackupHeader.HEADER_BYTES, bytes.size)
        assertEquals(header, BackupHeader.parse(bytes))
        assertEquals(header, BackupHeader.readFrom(ByteArrayInputStream(bytes)))
    }

    @Test
    fun defaultParametersMatchTheSpecification() {
        assertEquals(1, BackupHeader.FORMAT_VERSION)
        assertEquals(600_000, BackupHeader.DEFAULT_ITERATIONS)
        assertEquals(1 shl 20, BackupHeader.SEGMENT_BYTES)
        assertEquals(16, BackupHeader.SALT_BYTES)
        assertEquals("DAFTAR-EXPORT", String(BackupHeader.MAGIC, Charsets.US_ASCII))
    }

    @Test
    fun foreignOrShortInputIsNotABackup() {
        for (bytes in listOf(ByteArray(0), ByteArray(10), ByteArray(44), "NOT-A-DAFTAR".toByteArray())) {
            assertError(BackupError.NOT_A_BACKUP) { BackupHeader.parse(bytes) }
        }
    }

    @Test
    fun newerVersionIsRejectedWithItsOwnMessage() {
        val bytes = TestBackup.header().toBytes()
        bytes[13] = 2 // format_version
        assertError(BackupError.UNSUPPORTED_VERSION) { BackupHeader.parse(bytes) }
    }

    @Test
    fun unknownKdfCipherOrIterationsAreRejected() {
        val badKdf = TestBackup.header().toBytes().also { it[14] = 9 }
        assertError(BackupError.UNSUPPORTED_PARAMETERS) { BackupHeader.parse(badKdf) }

        val badCipher = TestBackup.header().toBytes().also { it[35] = 9 }
        assertError(BackupError.UNSUPPORTED_PARAMETERS) { BackupHeader.parse(badCipher) }

        val zeroIterations = TestBackup.header().toBytes().also { it[15] = 0; it[16] = 0; it[17] = 0; it[18] = 0 }
        assertError(BackupError.UNSUPPORTED_PARAMETERS) { BackupHeader.parse(zeroIterations) }
    }

    @Test
    fun everyExportedTableAppearsExactlyOnceAndImportJobNeverDoes() {
        assertEquals(27, BackupTables.EXPORTED.size)
        assertEquals(BackupTables.EXPORTED.size, BackupTables.EXPORTED.toSet().size)
        assertTrue("import_job" !in BackupTables.EXPORTED)
        assertEquals(listOf("import_job"), BackupTables.EXCLUDED)
    }

    @Test
    fun containerPathHelpersRoundTrip() {
        val bytes = TestBackup.header().toBytes()
        assertArrayEquals(bytes, BackupHeader.parse(bytes).toBytes())
        assertEquals("tables/debt.ndjson", BackupTables.tablePath("debt"))
        assertEquals("debt", BackupTables.tableOf("tables/debt.ndjson"))
        assertEquals(null, BackupTables.tableOf("tables/debt.json"))
        val id = TestBackup.uuid()
        assertEquals("attachments/$id", BackupTables.attachmentPath(id))
        assertEquals(id, BackupTables.attachmentOf("attachments/$id"))
        assertEquals(null, BackupTables.attachmentOf("manifest.json"))
    }

    private fun assertError(expected: BackupError, block: () -> Unit) {
        try {
            block()
            throw AssertionError("expected $expected")
        } catch (e: BackupException) {
            assertEquals(expected, e.error)
        }
    }
}
