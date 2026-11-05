package app.daftar.data.backup

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class BackupCoordinatorTest {
    private val passphrase get() = TestBackup.PASSPHRASE.toCharArray()
    private class Source : BackupSource by TestBackup.Source(), Closeable {
        var closed = false
        override fun close() { closed = true }
    }
    private class TrackedInput(bytes: ByteArray) : ByteArrayInputStream(bytes) {
        var closed = false
        override fun close() { closed = true; super.close() }
    }
    private fun export(bytes: ByteArrayOutputStream, source: Source = Source()): ExportCoordinator.Result =
        ExportCoordinator(TestBackup.TEST_ITERATIONS).export(
            { bytes }, { ByteArrayInputStream(bytes.toByteArray()) }, source, passphrase, "test", 2,
        )

    @Test fun exportReopensDestinationAndVerificationClosesInputAndSnapshot() {
        val output = ByteArrayOutputStream()
        val source = Source()
        lateinit var input: TrackedInput
        val result = ExportCoordinator(TestBackup.TEST_ITERATIONS).export(
            { output }, { TrackedInput(output.toByteArray()).also { input = it } }, source,
            passphrase, "test", 2,
        )
        assertTrue(source.closed)
        assertTrue(input.closed)
        assertEquals(output.size().toLong(), result.bytesWritten)
        assertEquals(27, result.manifest.tables.size)
        assertEquals(result.manifest, RestoreCoordinator().verify(ByteArrayInputStream(output.toByteArray()), passphrase))
    }

    @Test fun failedDestinationStillClosesSnapshot() {
        val source = Source()
        try {
            ExportCoordinator(TestBackup.TEST_ITERATIONS).export(
                { throw IOException("full") }, { error("must not verify") }, source, passphrase, "test", 2,
            )
            fail("expected failure")
        } catch (e: BackupException) { assertEquals(BackupError.IO_FAILURE, e.error) }
        assertTrue(source.closed)
    }

    @Test fun cancellationBeforeDerivationClosesSnapshotWithoutOpeningDestination() {
        val source = Source()
        try {
            ExportCoordinator(TestBackup.TEST_ITERATIONS, isCancelled = { true }).export(
                { error("must not open") }, { error("must not verify") }, source, passphrase, "test", 2,
            )
            fail("expected cancellation")
        } catch (_: BackupCancelledException) { }
        assertTrue(source.closed)
    }

    @Test fun staleValidDestinationCannotReportSuccess() {
        val previous = ByteArrayOutputStream()
        export(previous)
        val source = Source()
        try {
            ExportCoordinator(TestBackup.TEST_ITERATIONS, now = { 1L }).export(
                { ByteArrayOutputStream() }, { ByteArrayInputStream(previous.toByteArray()) },
                source, passphrase, "test", 2,
            )
            fail("expected mismatched manifest")
        } catch (e: BackupException) { assertEquals(BackupError.AUTH_FAILED, e.error) }
        assertTrue(source.closed)
    }

    @Test fun wrongPassphraseClosesVerificationInput() {
        val output = ByteArrayOutputStream()
        export(output)
        val input = TrackedInput(output.toByteArray())
        try {
            RestoreCoordinator().verify(input, "wrong password".toCharArray())
            fail("expected authentication failure")
        } catch (e: BackupException) { assertEquals(BackupError.AUTH_FAILED, e.error) }
        assertTrue(input.closed)
    }

    @Test fun cancellationDuringReadClosesVerificationInput() {
        val output = ByteArrayOutputStream()
        export(output)
        val input = TrackedInput(output.toByteArray())
        var checks = 0
        try {
            RestoreCoordinator(isCancelled = { ++checks > 3 }).verify(input, passphrase)
            fail("expected cancellation")
        } catch (_: BackupCancelledException) { }
        assertTrue(input.closed)
    }

    @Test fun cancelledVerificationNeverReturnsExportSuccess() {
        val output = ByteArrayOutputStream()
        val source = Source()
        var verifying = false
        try {
            ExportCoordinator(TestBackup.TEST_ITERATIONS,
                isCancelled = { verifying },
                onProgress = { if (it.phase == BackupProgress.Phase.VERIFYING) verifying = true },
            ).export({ output }, { ByteArrayInputStream(output.toByteArray()) }, source, passphrase, "test", 2)
            fail("expected cancellation")
        } catch (_: BackupCancelledException) { }
        assertTrue(source.closed)
    }
    @Test fun contentMarkerMatchesExportAndDetectsSameCountEdits() {
        val original = TestBackup.Source(rows = mapOf("money_movement" to listOf(TestBackup.row(id = "row", amount = 5))))
        val changed = TestBackup.Source(rows = mapOf("money_movement" to listOf(TestBackup.row(id = "row", amount = 6))))
        val output = ByteArrayOutputStream()
        val result = ExportCoordinator(TestBackup.TEST_ITERATIONS).export(
            { output }, { ByteArrayInputStream(output.toByteArray()) }, original, passphrase, "test", 2,
        )
        assertEquals(BackupFingerprint.of(result.manifest), BackupFingerprint.current(original))
        assertNotEquals(BackupFingerprint.current(original), BackupFingerprint.current(changed))
    }
    @Test fun verificationAuthenticatesTailBeyondLargeZipCentralDirectory() {
        val delegate = TestBackup.Source()
        val attachments = List(16_000) { AttachmentRef(TestBackup.uuid(), 0) }
        val source = object : BackupSource by delegate {
            override fun attachments() = attachments
            override fun openAttachment(privateFileId: String) = ByteArrayInputStream(byteArrayOf())
        }
        val output = ByteArrayOutputStream()
        val header = TestBackup.header()
        BackupWriter().write(output, header, BackupCrypto.streamingAead(
            BackupCrypto.deriveKey(passphrase, header.salt, header.iterations)), source, "test", 2)
        val bytes = output.toByteArray()
        assertEquals(16_000, RestoreCoordinator().verify(ByteArrayInputStream(bytes), passphrase).totalAttachments())
        bytes[bytes.lastIndex] = (bytes.last().toInt() xor 1).toByte()
        try {
            RestoreCoordinator().verify(ByteArrayInputStream(bytes), passphrase)
            fail("encrypted tail must be authenticated even after the ZIP payload ends")
        } catch (e: BackupException) { assertEquals(BackupError.AUTH_FAILED, e.error) }
    }
    @Test fun alreadyCancelledVerificationClosesProvidedStream() {
        val input = TrackedInput(byteArrayOf())
        try {
            RestoreCoordinator(isCancelled = { true }).verify(input, passphrase)
            fail("expected cancellation")
        } catch (_: BackupCancelledException) { }
        assertTrue(input.closed)
    }
    @Test fun cancellationDuringPreparationNeverOpensDestination() {
        var cancel = false
        val source = Source()
        try {
            ExportCoordinator(TestBackup.TEST_ITERATIONS, isCancelled = { cancel }, onProgress = { cancel = true })
                .export({ error("must not open after cancellation") }, { error("must not verify") }, source, passphrase, "test", 2)
            fail("expected cancellation")
        } catch (_: BackupCancelledException) { }
        assertTrue(source.closed)
    }
}
