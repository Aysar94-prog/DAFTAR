package app.daftar.data.backup

import android.content.Context
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * M05-P04-T01 on-device evidence: the format library over the real Android runtime (Tink's
 * `AesGcmHkdfStreaming`, `PBKDF2WithHmacSHA256`, `java.util.zip`) and a payload far larger than the
 * heap the test harness is allowed to retain (07 §8.6, NFR-15).
 *
 * The attachments are generated on demand and hashed while streaming, so this test never holds the
 * payload: if the writer or reader buffered an entry, the retained-heap guard fires instead of the
 * test passing with a huge allocation. The full 1.5 GB measurement on the weak API 26 device
 * belongs to M05-P04-T04; this proves the streaming path is real on a device.
 */
@RunWith(AndroidJUnit4::class)
class BackupStreamingInstrumentedTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val passphrase = "correct horse battery staple".toCharArray()

    private val files = ArrayList<File>()

    @After
    fun cleanUp() {
        files.forEach { it.delete() }
        files.clear()
    }

    @Test
    fun largePayloadStreamsWithBoundedMemoryAndVerifies() {
        // ~48 MiB of attachments (one multi-segment: 1 MiB segments) plus 20,000 rows, so both the
        // uncompressed attachment path and the deflated NDJSON path are exercised.
        val bigSize = 32L * 1024 * 1024
        val smallSize = 16L * 1024 * 1024
        val bigId = UUID.randomUUID().toString()
        val smallId = UUID.randomUUID().toString()
        val rows = BackupTables.EXPORTED.associateWith { table ->
            if (table == "money_movement") {
                List(20_000) { index ->
                    row(
                        id = UUID.randomUUID().toString(),
                        amount = index.toLong(),
                        title = "movement-$index",
                        note = if (index % 7 == 0) "ملاحظة عربية $index" else null,
                    )
                }
            } else {
                emptyList()
            }
        }
        val source = object : BackupSource {
            override fun tables(): List<TableSnapshot> = BackupTables.EXPORTED.map { name ->
                TableSnapshot(name, COLUMNS, AFFINITIES, (rows[name] ?: emptyList()).asSequence())
            }

            override fun attachments(): List<AttachmentRef> =
                listOf(AttachmentRef(bigId, bigSize), AttachmentRef(smallId, smallSize))

            override fun openAttachment(privateFileId: String): InputStream =
                PatternInputStream(if (privateFileId == bigId) bigSize else smallSize)

            override fun settings() = prefs()
            override fun defaultCurrencyCode() = "YER"
            override fun lastOpeningBalanceDate() = "2026-01-01"
        }

        val header = header(iterations = 20_000)
        val aead = BackupCrypto.streamingAead(BackupCrypto.deriveKey(passphrase, header.salt, header.iterations))
        val target = newFile("export-large.daftar")

        val beforeBytes = retainedHeapBytes()
        target.outputStream().use { out ->
            BackupWriter().write(out, header, aead, source, "1.0.0", 2)
        }
        val afterWriteBytes = retainedHeapBytes()
        assertTrue(
            "writer retained ${(afterWriteBytes - beforeBytes) / (1024 * 1024)} MiB",
            afterWriteBytes - beforeBytes < bigSize / 2,
        )

        val fileSize = target.length()
        assertTrue("container smaller than its payload: $fileSize", fileSize >= bigSize + smallSize)
        assertTrue("container ballooned: $fileSize", fileSize < (bigSize + smallSize) * 2)

        // Read it back streaming, hashing each attachment instead of keeping it.
        var rowsSeen = 0L
        val attachmentDigests = LinkedHashMap<String, Pair<Long, String>>()
        val manifest = BackupReader(target.inputStream(), passphrase).read(object : BackupVisitor {
            override fun onTableRow(name: String, row: Map<String, JsonValue>) {
                rowsSeen += 1
            }

            override fun onAttachment(privateFileId: String, bytes: InputStream) {
                val digest = MessageDigest.getInstance("SHA-256")
                var size = 0L
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val n = bytes.read(buffer)
                    if (n < 0) break
                    digest.update(buffer, 0, n)
                    size += n
                }
                attachmentDigests[privateFileId] = size to digest.digest().toHex()
            }
        })
        val afterReadBytes = retainedHeapBytes()
        assertTrue(
            "reader retained ${(afterReadBytes - afterWriteBytes) / (1024 * 1024)} MiB",
            afterReadBytes - afterWriteBytes < bigSize / 2,
        )

        assertEquals(20_000L, rowsSeen)
        assertEquals(rowsSeen, manifest.totalRows)
        assertEquals(bigSize + smallSize, manifest.totalAttachmentBytes)
        val big = attachmentDigests.getValue(bigId)
        assertEquals(bigSize, big.first)
        assertEquals(PatternInputStream(bigSize).sha256(), big.second)
        val small = attachmentDigests.getValue(smallId)
        assertEquals(smallSize, small.first)
        assertEquals(PatternInputStream(smallSize).sha256(), small.second)
    }

    /** The production iteration count must be usable on a device, not just on a desktop JVM. */
    @Test
    fun productionIterationCountIsUsableOnDevice() {
        val salt = ByteArray(BackupHeader.SALT_BYTES) { it.toByte() }
        val started = System.nanoTime()
        val key = BackupCrypto.deriveKey(passphrase, salt, BackupHeader.DEFAULT_ITERATIONS)
        val millis = (System.nanoTime() - started) / 1_000_000
        Log.i(TAG, "PBKDF2-HMAC-SHA256 ${BackupHeader.DEFAULT_ITERATIONS} iterations took ${millis}ms")
        assertEquals(BackupCrypto.KEY_BYTES, key.size)
        assertTrue("PBKDF2 ${BackupHeader.DEFAULT_ITERATIONS} took ${millis}ms", millis < 30_000)
        // Deterministic on-device too.
        val again = BackupCrypto.deriveKey(passphrase, salt, BackupHeader.DEFAULT_ITERATIONS)
        assertTrue(key.contentEquals(again))
    }

    @Test
    fun wrongPassphraseOnARealFileFailsAuthentication() {
        val header = header(iterations = 20_000)
        val aead = BackupCrypto.streamingAead(BackupCrypto.deriveKey(passphrase, header.salt, header.iterations))
        val target = newFile("export-wrong-pass.daftar")
        target.outputStream().use { out ->
            BackupWriter().write(out, header, aead, emptySource(), "1.0.0", 2)
        }
        try {
            BackupReader(target.inputStream(), "wrong".toCharArray()).read()
            throw AssertionError("expected failure")
        } catch (e: BackupException) {
            assertEquals(BackupError.AUTH_FAILED, e.error)
        }
    }

    // --- fixture ---------------------------------------------------------------------------------

    private fun header(iterations: Int) = BackupHeader(
        formatVersion = BackupHeader.FORMAT_VERSION,
        kdf = KdfId.PBKDF2_HMAC_SHA256,
        iterations = iterations,
        salt = ByteArray(BackupHeader.SALT_BYTES) { it.toByte() },
        cipher = CipherId.AES_GCM_HKDF_STREAMING_1MB,
        createdAtMillis = 1_700_000_000_000L,
    )

    private fun row(
        id: String,
        amount: Long?,
        title: String?,
        confidence: Double? = null,
        note: String? = null,
    ): Map<String, JsonValue> = linkedMapOf(
        "id" to JsonValue.of(id),
        "amount_minor" to JsonValue.of(amount),
        "title" to JsonValue.of(title),
        "confidence" to JsonValue.of(confidence),
        "note" to JsonValue.of(note),
    )

    private fun settings(): JsonValue = JsonValue.obj(
        "number_style" to JsonValue.Str("western"),
        "reminders" to JsonValue.arr(JsonValue.Num(1), JsonValue.Num(3), JsonValue.Num(7)),
    )

    private fun prefs(): JsonValue = JsonValue.obj(
        "number_style" to JsonValue.Str("western"),
        "reminders" to JsonValue.arr(JsonValue.Num(1), JsonValue.Num(3), JsonValue.Num(7)),
    )

    private fun emptySource(): BackupSource = object : BackupSource {
        override fun tables(): List<TableSnapshot> = BackupTables.EXPORTED.map { name ->
            TableSnapshot(name, COLUMNS, AFFINITIES, emptySequence())
        }

        override fun attachments() = emptyList<AttachmentRef>()
        override fun openAttachment(privateFileId: String): InputStream =
            throw UnsupportedOperationException("no attachments")

        override fun settings() = prefs()
        override fun defaultCurrencyCode(): String? = null
        override fun lastOpeningBalanceDate(): String? = null
    }

    private fun newFile(name: String): File =
        File(context.cacheDir, "backup-test/$name").also {
            it.parentFile?.mkdirs()
            it.delete()
            files += it
        }

    private fun retainedHeapBytes(): Long {
        System.gc()
        Thread.sleep(150)
        val runtime = Runtime.getRuntime()
        return runtime.totalMemory() - runtime.freeMemory()
    }

    /**
     * Deterministic pseudo-random bytes produced on demand: the test never allocates the payload,
     * so any memory growth the guard sees comes from the code under test.
     */
    private class PatternInputStream(private val size: Long, private val seed: Int = 7) : InputStream() {
        private var position = 0L

        override fun read(): Int {
            if (position >= size) return -1
            val value = byteAt(position)
            position += 1
            return value
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (position >= size) return -1
            val count = minOf(len.toLong(), size - position).toInt()
            for (index in 0 until count) b[off + index] = byteAt(position + index).toByte()
            position += count
            return count
        }

        fun sha256(): String {
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(64 * 1024)
            var index = 0L
            while (index < size) {
                val count = minOf(buffer.size.toLong(), size - index).toInt()
                for (offset in 0 until count) buffer[offset] = byteAt(index + offset).toByte()
                digest.update(buffer, 0, count)
                index += count
            }
            return digest.digest().toHex()
        }

        private fun byteAt(index: Long): Int = ((index * 31 + seed) % 251).toInt()

        override fun close() = Unit
    }
}

private val COLUMNS = listOf("id", "amount_minor", "title", "confidence", "note")
private val AFFINITIES = listOf("TEXT", "INTEGER", "TEXT", "REAL", "TEXT")
private const val TAG = "BackupStreamingTest"

private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
