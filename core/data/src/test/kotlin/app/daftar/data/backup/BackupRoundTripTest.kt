package app.daftar.data.backup

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * M05-P04-T01 acceptance: a round trip on random data returns every row byte-for-byte; a single
 * flipped byte, a truncated file, an edited header parameter or a wrong passphrase all fail
 * authentication; digests, row counts and attachment sizes are verified.
 */
class BackupRoundTripTest {

    private val passphrase = TestBackup.PASSPHRASE.toCharArray()
    private val header = TestBackup.header()

    @Test
    fun randomDataRoundTripsEveryRowByteForByte() {
        val random = Random(20261014)
        val rows = BackupTables.EXPORTED.associateWith { table ->
            List(random.nextInt(0, 5)) {
                TestBackup.row(
                    id = TestBackup.uuid(),
                    amount = random.nextLong(-1_000_000, 2_000_000),
                    title = randomText(random),
                    confidence = if (random.nextBoolean()) random.nextDouble() else null,
                    note = if (random.nextBoolean()) null else randomText(random),
                )
            }
        }
        val attachments = listOf(
            TestBackup.uuid() to ByteArray(0),
            TestBackup.uuid() to random.nextBytes(1_024),
            // Larger than one ciphertext segment, so encryption really is multi-segment.
            TestBackup.uuid() to random.nextBytes(BackupHeader.SEGMENT_BYTES + 512 * 1024),
        )
        val file = write(TestBackup.Source(rows = rows, attachments = attachments))

        val received = LinkedHashMap<String, MutableList<Map<String, JsonValue>>>()
        val receivedAttachments = LinkedHashMap<String, ByteArray>()
        val manifest = read(file, object : BackupVisitor {
            override fun onTableStart(name: String) {
                received[name] = ArrayList()
            }

            override fun onTableRow(name: String, row: Map<String, JsonValue>) {
                received.getValue(name) += row
            }

            override fun onAttachment(privateFileId: String, bytes: InputStream) {
                receivedAttachments[privateFileId] = bytes.readBytes()
            }
        })

        // Every row, byte-for-byte.
        for (table in BackupTables.EXPORTED) {
            val expected = (rows[table] ?: emptyList()).map(TestBackup::normalize)
            assertEquals("table $table", expected, received[table]?.toList() ?: emptyList<Map<String, JsonValue>>())
        }
        // Every attachment, byte-for-byte, under its original id.
        assertEquals(attachments.size, receivedAttachments.size)
        for ((id, content) in attachments) {
            assertArrayEquals(content, receivedAttachments.getValue(id))
        }
        // Manifest counts and identity.
        assertEquals(BackupTables.EXPORTED.size, manifest.tables.size)
        assertEquals(rows.values.sumOf { it.size.toLong() }, manifest.totalRows)
        assertEquals(attachments.sumOf { it.second.size.toLong() }, manifest.totalAttachmentBytes)
        assertEquals(3, manifest.totalAttachments())
        assertEquals("YER", manifest.defaultCurrency)
        assertEquals("2026-01-01", manifest.lastOpeningBalanceDate)
        assertEquals(BackupHeader.FORMAT_VERSION, manifest.formatVersion)
        assertEquals(2, manifest.roomSchemaVersion)
        manifest.tables.forEach { assertEquals(64, it.sha256.length) }
    }

    @Test
    fun settingsAreRestoredAndListedInTheManifest() {
        val settings = TestBackup.defaultSettings()
        val file = write(TestBackup.Source(settings = settings))
        var restored: JsonValue? = null
        val manifest = read(file, object : BackupVisitor {
            override fun onSettings(settings: JsonValue) {
                restored = settings
            }
        })
        assertEquals(settings, restored)
        assertEquals(64, manifest.settingsSha256.length)
    }

    @Test
    fun emptyDatabaseStillProducesAValidFileWithEveryTable() {
        val file = write(TestBackup.Source())
        val manifest = read(file)
        assertEquals(BackupTables.EXPORTED.size, manifest.tables.size)
        assertEquals(0L, manifest.totalRows)
        manifest.tables.forEach { assertEquals(0L, it.rows) }
    }

    @Test
    fun manifestCarriesTheColumnShapeOfEveryTable() {
        val file = write(TestBackup.Source())
        val manifest = read(file)
        for (table in manifest.tables) {
            assertEquals(TestBackup.COLUMNS, table.columns)
            assertEquals(TestBackup.AFFINITIES, table.affinities)
        }
    }

    // --- failure modes (07 §8.5) -----------------------------------------------------------------

    @Test
    fun flippedByteFailsAuthentication() {
        val file = write(sampleSource())
        // Flip a byte inside the ciphertext body (after the 44-byte header).
        val tampered = file.copyOf().also {
            val index = BackupHeader.HEADER_BYTES + (it.size - BackupHeader.HEADER_BYTES) / 2
            it[index] = (it[index].toInt() xor 0x40).toByte()
        }
        assertAuthFailure(tampered)
    }

    @Test
    fun truncatedFileFailsAuthentication() {
        val file = write(sampleSource())
        assertAuthFailure(file.copyOf(file.size - 1))
        assertAuthFailure(file.copyOf(BackupHeader.HEADER_BYTES + 8))
    }

    @Test
    fun editedHeaderParameterFailsAuthentication() {
        val file = write(sampleSource())
        // created_at lives at offsets 36..43 and is authenticated as associated data.
        val tampered = file.copyOf().also { it[40] = (it[40].toInt() xor 1).toByte() }
        assertAuthFailure(tampered)
    }

    @Test
    fun wrongPassphraseFailsAuthentication() {
        val file = write(sampleSource())
        try {
            BackupReader(ByteArrayInputStream(file), "not the passphrase".toCharArray()).read()
            throw AssertionError("expected failure")
        } catch (e: BackupException) {
            assertEquals(BackupError.AUTH_FAILED, e.error)
        }
    }

    @Test
    fun foreignFileIsReportedAsNotABackup() {
        try {
            BackupReader(ByteArrayInputStream("not a daftar file at all".toByteArray()), passphrase).read()
            throw AssertionError("expected failure")
        } catch (e: BackupException) {
            assertEquals(BackupError.NOT_A_BACKUP, e.error)
        }
    }

    @Test
    fun attachmentWhoseSizeDisagreesWithTheStoreIsRejectedBeforeWriting() {
        // The document row says 10 bytes but the store yields 3: never write an unrestorable file.
        val id = TestBackup.uuid()
        val delegate = TestBackup.Source(attachments = listOf(id to ByteArray(3)))
        val source = object : BackupSource {
            override fun tables() = delegate.tables()
            override fun attachments() = listOf(AttachmentRef(id, 10))
            override fun openAttachment(privateFileId: String): InputStream = ByteArrayInputStream(ByteArray(3))
            override fun settings() = delegate.settings()
            override fun defaultCurrencyCode() = "YER"
            override fun lastOpeningBalanceDate(): String? = null
        }
        try {
            write(source)
            throw AssertionError("expected rejection")
        } catch (e: BackupException) {
            assertEquals(BackupError.AUTH_FAILED, e.error)
        }
    }

    /** A hostile attachment id must never be reachable, even from a hand-crafted container. */
    @Test
    fun attachmentIdThatEscapesTheStoreIsRejectedWhileReading() {
        val hostile = "attachments/../../databases/daftar.db"
        val file = ByteArrayOutputStream().also { out ->
            out.write(header.toBytes())
            val key = BackupCrypto.deriveKey(passphrase, header.salt, header.iterations)
            val zip = ZipOutputStream(
                BackupCrypto.streamingAead(key).newEncryptingStream(out, header.toBytes()),
            )
            zip.putNextEntry(ZipEntry(hostile))
            zip.write("x".toByteArray())
            zip.closeEntry()
            zip.close()
        }.toByteArray()
        assertAuthFailure(file)
    }

    @Test
    fun cancellationStopsTheWriter() {
        val writer = BackupWriter(isCancelled = { true })
        try {
            writer.write(ByteArrayOutputStream(), header, aead(), sampleSource(), "1.0.0", 2)
            throw AssertionError("expected cancellation")
        } catch (expected: BackupCancelledException) {
        }
    }

    @Test
    fun progressReachesDoneAfterAllPhases() {
        val phases = ArrayList<BackupProgress.Phase>()
        val writer = BackupWriter(onProgress = { phases += it.phase })
        writer.write(ByteArrayOutputStream(), header, aead(), sampleSource(), "1.0.0", 2)
        assertTrue(phases.contains(BackupProgress.Phase.HEADER))
        assertTrue(phases.contains(BackupProgress.Phase.TABLES))
        assertTrue(phases.contains(BackupProgress.Phase.ATTACHMENTS))
        assertTrue(phases.contains(BackupProgress.Phase.SETTINGS))
        assertTrue(phases.contains(BackupProgress.Phase.MANIFEST))
        assertEquals(BackupProgress.Phase.DONE, phases.last())
    }

    @Test
    fun writerRejectsAnIncompleteTableSet() {
        val delegate = TestBackup.Source()
        val incomplete = object : BackupSource {
            override fun tables() = delegate.tables().drop(1)
            override fun attachments() = emptyList<AttachmentRef>()
            override fun openAttachment(privateFileId: String) = ByteArrayInputStream(ByteArray(0))
            override fun settings() = delegate.settings()
            override fun defaultCurrencyCode() = null
            override fun lastOpeningBalanceDate(): String? = null
        }
        try {
            write(incomplete)
            throw AssertionError("expected rejection")
        } catch (expected: IllegalArgumentException) {
        }
    }

    // --- helpers ---------------------------------------------------------------------------------

    private fun sampleSource() = TestBackup.Source(
        rows = mapOf(
            "money_movement" to listOf(TestBackup.row(title = "salary"), TestBackup.row(title = "rent")),
            "debt" to listOf(TestBackup.row(title = "أحمد", confidence = 0.5)),
        ),
        attachments = listOf(
            TestBackup.uuid() to Random(11).nextBytes(4_096),
            TestBackup.uuid() to ByteArray(0),
        ),
    )

    private fun aead() =
        BackupCrypto.streamingAead(BackupCrypto.deriveKey(passphrase, header.salt, header.iterations))

    private fun write(source: BackupSource): ByteArray =
        ByteArrayOutputStream().also { BackupWriter().write(it, header, aead(), source, "1.0.0", 2) }.toByteArray()

    private fun read(file: ByteArray, visitor: BackupVisitor = object : BackupVisitor {}): BackupManifest =
        BackupReader(ByteArrayInputStream(file), passphrase).read(visitor)

    private fun assertAuthFailure(file: ByteArray) {
        try {
            BackupReader(ByteArrayInputStream(file), passphrase).read()
            throw AssertionError("expected AUTH_FAILED")
        } catch (e: BackupException) {
            assertEquals(BackupError.AUTH_FAILED, e.error)
        }
    }

    private fun randomText(random: Random): String {
        val alphabet = "أبتثجحخدذرزسشصضطظعغفقكلمنهوي 0123456789\"\\\n\t"
        return buildString { repeat(random.nextInt(0, 40)) { append(alphabet[random.nextInt(alphabet.length)]) } }
    }
}
