package app.daftar.data.backup

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Property-style coverage for the serializer and the container (M05-P04-T01: "وحدة + property tests
 * للمسلسِل"), plus direct proof that the manifest is enforced rather than trusted: a hand-built
 * container that the writer never produced must still read back, and a single wrong digest or row
 * count in it must fail.
 */
class BackupPropertyTest {

    private val passphrase = TestBackup.PASSPHRASE.toCharArray()
    private val header = TestBackup.header()

    @Test
    fun jsonCodecRoundTripsRandomValues() {
        val random = Random(4242)
        repeat(300) {
            val value = randomValue(random, depth = 0)
            assertEquals(value, JsonReader.parse(value.toJson()))
        }
    }

    @Test
    fun containerRoundTripsRandomSnapshots() {
        val random = Random(99)
        repeat(15) { iteration ->
            val rows = BackupTables.EXPORTED.associateWith { table ->
                List(random.nextInt(0, 4)) {
                    TestBackup.row(
                        id = TestBackup.uuid(),
                        amount = if (random.nextBoolean()) random.nextLong() else null,
                        title = randomString(random),
                        confidence = if (random.nextBoolean()) random.nextDouble() else null,
                        note = if (random.nextBoolean()) randomString(random) else null,
                    )
                }
            }
            val attachments = List(random.nextInt(0, 3)) {
                TestBackup.uuid() to random.nextBytes(random.nextInt(0, 2_048))
            }
            val source = TestBackup.Source(rows = rows, attachments = attachments)
            val file = ByteArrayOutputStream()
                .also { BackupWriter().write(it, header, aead(), source, "1.0.0", 2) }
                .toByteArray()

            val received = LinkedHashMap<String, MutableList<Map<String, JsonValue>>>()
            val receivedAttachments = LinkedHashMap<String, ByteArray>()
            val manifest = BackupReader(ByteArrayInputStream(file), passphrase).read(object : BackupVisitor {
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

            for (table in BackupTables.EXPORTED) {
                val expected = (rows[table] ?: emptyList()).map(TestBackup::normalize)
                assertEquals(
                    "iteration $iteration table $table",
                    expected,
                    received[table]?.toList() ?: emptyList<Map<String, JsonValue>>(),
                )
            }
            for ((id, content) in attachments) {
                assertTrue(content.contentEquals(receivedAttachments.getValue(id)))
            }
            assertEquals(rows.values.sumOf { it.size.toLong() }, manifest.totalRows)
            assertEquals(attachments.sumOf { it.second.size.toLong() }, manifest.totalAttachmentBytes)
        }
    }

    // --- manifest enforcement (the reader must not trust the file) -------------------------------

    @Test
    fun handBuiltContainerReadsBack() {
        val manifest = BackupReader(
            ByteArrayInputStream(craftManifest(corruptTableIndex = -1, corruptRowCount = -1)),
            passphrase,
        ).read()
        assertEquals(BackupTables.EXPORTED.size, manifest.tables.size)
        manifest.tables.forEach { assertEquals(0L, it.rows) }
    }

    @Test
    fun wrongDigestInTheManifestFailsVerification() {
        assertAuthFailure(craftManifest(corruptTableIndex = 0, corruptRowCount = -1))
    }

    @Test
    fun wrongRowCountInTheManifestFailsVerification() {
        assertAuthFailure(craftManifest(corruptTableIndex = -1, corruptRowCount = 0))
    }

    private fun aead() =
        BackupCrypto.streamingAead(BackupCrypto.deriveKey(passphrase, header.salt, header.iterations))

    /**
     * Builds a v1 container by hand (all tables empty) with an optional lie in the manifest. The
     * reader only sees the file, so this proves the digest/count checks are real.
     */
    private fun craftManifest(corruptTableIndex: Int, corruptRowCount: Int): ByteArray {
        val settingsBytes = TestBackup.defaultSettings().toJson().toByteArray(Charsets.UTF_8)
        val tablesJson = LinkedHashMap<String, JsonValue>()
        BackupTables.EXPORTED.forEachIndexed { index, name ->
            val digest = sha256(ByteArray(0))
            tablesJson[name] = JsonValue.obj(
                "columns" to JsonValue.Arr(TestBackup.COLUMNS.map { JsonValue.Str(it) }),
                "affinities" to JsonValue.Arr(TestBackup.AFFINITIES.map { JsonValue.Str(it) }),
                "rows" to JsonValue.Num(if (index == corruptRowCount) 5L else 0L),
                "bytes" to JsonValue.Num(0L),
                "sha256" to JsonValue.Str(if (index == corruptTableIndex) sha256("x".toByteArray()) else digest),
            )
        }
        val manifest = JsonValue.obj(
            "format_version" to JsonValue.Num(1L),
            "app_version" to JsonValue.Str("1.0.0"),
            "room_schema_version" to JsonValue.Num(2L),
            "created_at" to JsonValue.Num(header.createdAtMillis),
            "default_currency" to JsonValue.Null,
            "last_opening_balance_date" to JsonValue.Null,
            "tables" to JsonValue.Obj(tablesJson),
            "attachments" to JsonValue.Obj(LinkedHashMap()),
            "settings" to JsonValue.obj(
                "sha256" to JsonValue.Str(sha256(settingsBytes)),
                "bytes" to JsonValue.Num(settingsBytes.size.toLong()),
            ),
            "totals" to JsonValue.obj(
                "tables" to JsonValue.Num(BackupTables.EXPORTED.size.toLong()),
                "rows" to JsonValue.Num(0L),
                "attachments" to JsonValue.Num(0L),
                "attachment_bytes" to JsonValue.Num(0L),
            ),
        )
        return ByteArrayOutputStream().also { out ->
            out.write(header.toBytes())
            val zip = ZipOutputStream(
                aead().newEncryptingStream(out, header.toBytes()),
            )
            for (name in BackupTables.EXPORTED) {
                zip.putNextEntry(ZipEntry(BackupTables.tablePath(name)))
                zip.closeEntry()
            }
            zip.putNextEntry(ZipEntry(BackupTables.SETTINGS_PATH))
            zip.write(settingsBytes)
            zip.closeEntry()
            zip.putNextEntry(ZipEntry(BackupTables.MANIFEST_PATH))
            zip.write(manifest.toJson().toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            zip.close()
        }.toByteArray()
    }

    private fun assertAuthFailure(file: ByteArray) {
        try {
            BackupReader(ByteArrayInputStream(file), passphrase).read()
            throw AssertionError("expected AUTH_FAILED")
        } catch (e: BackupException) {
            assertEquals(BackupError.AUTH_FAILED, e.error)
        }
    }

    private fun randomValue(random: Random, depth: Int): JsonValue = when (random.nextInt(if (depth > 2) 5 else 6)) {
        0 -> JsonValue.Null
        1 -> JsonValue.Str(randomString(random))
        2 -> JsonValue.Num(random.nextLong())
        3 -> JsonValue.Bool(random.nextBoolean())
        4 -> JsonValue.Dec(random.nextDouble())
        else -> JsonValue.Obj(
            LinkedHashMap<String, JsonValue>().also {
                repeat(random.nextInt(0, 4)) { key -> it["k$key"] = randomValue(random, depth + 1) }
            },
        )
    }

    private fun randomString(random: Random): String {
        val alphabet = "أبتثجحخ 0123\\\"\\\\\\n\\t\\u0000\\u001f"
        return buildString { repeat(random.nextInt(0, 24)) { append(alphabet[random.nextInt(alphabet.length)]) } }
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
