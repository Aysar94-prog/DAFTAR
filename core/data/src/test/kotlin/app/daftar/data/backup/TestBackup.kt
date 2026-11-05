package app.daftar.data.backup

import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.UUID

/**
 * Synthetic but realistic snapshot used by the format tests. The columns are the same for every
 * table on purpose: the format library is schema-agnostic (the data layer passes the real Room
 * columns in M05-P04-T02), and this keeps the byte-for-byte assertions readable.
 */
object TestBackup {

    val COLUMNS = listOf("id", "amount_minor", "title", "confidence", "note")
    val AFFINITIES = listOf("TEXT", "INTEGER", "TEXT", "REAL", "TEXT")

    const val PASSPHRASE = "correct horse battery staple"

    /** Low iteration count: PBKDF2 cost is exercised by its own test, not by every round trip. */
    const val TEST_ITERATIONS = 1_000

    fun header(
        iterations: Int = TEST_ITERATIONS,
        salt: ByteArray = ByteArray(BackupHeader.SALT_BYTES) { it.toByte() },
        createdAtMillis: Long = 1_700_000_000_000L,
    ) = BackupHeader(
        formatVersion = BackupHeader.FORMAT_VERSION,
        kdf = KdfId.PBKDF2_HMAC_SHA256,
        iterations = iterations,
        salt = salt,
        cipher = CipherId.AES_GCM_HKDF_STREAMING_1MB,
        createdAtMillis = createdAtMillis,
    )

    fun row(
        id: String = UUID.randomUUID().toString(),
        amount: Long? = 1_234,
        title: String? = "movement",
        confidence: Double? = null,
        note: String? = null,
    ): Map<String, JsonValue> = linkedMapOf(
        "id" to JsonValue.of(id),
        "amount_minor" to JsonValue.of(amount),
        "title" to JsonValue.of(title),
        "confidence" to JsonValue.of(confidence),
        "note" to JsonValue.of(note),
    )

    /** Row as the container must hold it: every column present, absent ones as JSON null. */
    fun normalize(row: Map<String, JsonValue>): Map<String, JsonValue> =
        COLUMNS.associateWith { row[it] ?: JsonValue.Null }

    class Source(
        private val rows: Map<String, List<Map<String, JsonValue>>> = emptyMap(),
        private val attachments: List<Pair<String, ByteArray>> = emptyList(),
        private val settings: JsonValue = defaultSettings(),
        private val defaultCurrency: String? = "YER",
        private val lastOpeningBalanceDate: String? = "2026-01-01",
    ) : BackupSource {

        override fun tables(): List<TableSnapshot> = BackupTables.EXPORTED.map { name ->
            TableSnapshot(name, COLUMNS, AFFINITIES, (rows[name] ?: emptyList()).asSequence())
        }

        override fun attachments(): List<AttachmentRef> =
            attachments.map { AttachmentRef(it.first, it.second.size.toLong()) }

        override fun openAttachment(privateFileId: String): InputStream =
            ByteArrayInputStream(attachments.first { it.first == privateFileId }.second)

        override fun settings(): JsonValue = settings

        override fun defaultCurrencyCode(): String? = defaultCurrency

        override fun lastOpeningBalanceDate(): String? = lastOpeningBalanceDate
    }

    fun defaultSettings(): JsonValue = JsonValue.obj(
        "number_style" to JsonValue.Str("western"),
        "horizon" to JsonValue.Str("MONTH_END"),
        "reminders" to JsonValue.arr(JsonValue.Num(1), JsonValue.Num(3), JsonValue.Num(7)),
        "migrated" to JsonValue.Bool(true),
    )

    fun uuid(): String = UUID.randomUUID().toString()
}
