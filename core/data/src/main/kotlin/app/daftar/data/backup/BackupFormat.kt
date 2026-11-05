package app.daftar.data.backup

import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Key-derivation functions of the export format. Only one exists in v1 (07 §8.2). */
enum class KdfId(val code: Int) {
    PBKDF2_HMAC_SHA256(1);

    companion object {
        fun of(code: Int): KdfId? = entries.firstOrNull { it.code == code }
    }
}

/** Streaming ciphers of the export format. Only one exists in v1 (07 §8.2, ADR-019). */
enum class CipherId(val code: Int) {
    AES_GCM_HKDF_STREAMING_1MB(1);

    companion object {
        fun of(code: Int): CipherId? = entries.firstOrNull { it.code == code }
    }
}

/** Why a `.daftar` file could not be read. [AUTH_FAILED] deliberately covers wrong passphrase,
 * a truncated file and a single flipped byte alike (07 §8.5: never distinguish them). */
enum class BackupError {
    /** The magic or the length is wrong: not a Daftar export at all. */
    NOT_A_BACKUP,

    /** A newer export format; the spec asks the user to update the app (07 §8.4). */
    UNSUPPORTED_VERSION,

    /** Known magic but an unknown kdf/cipher/parameter set. */
    UNSUPPORTED_PARAMETERS,

    /** Wrong passphrase, tampering, truncation, or a digest/count mismatch. */
    AUTH_FAILED,

    /** A real local I/O failure (destination unreachable, no space) while writing or reading. */
    IO_FAILURE,
}

/** Failure while writing or reading an encrypted export. No content or secrets in the message. */
class BackupException(val error: BackupError, cause: Throwable? = null) :
    Exception(error.name, cause)

/** Raised when the caller asked to stop; the partial file is deleted by the caller (07 §8.3.7). */
class BackupCancelledException : Exception("cancelled")

/**
 * The v1 export header (07 §8.2). It is written **in the clear** but authenticated: the exact
 * bytes produced by [toBytes] are the associated data of the encrypted stream, so changing any
 * parameter (iterations, salt, version, cipher, creation time) makes decryption fail.
 *
 * Layout, big-endian, 44 bytes:
 * ```
 *  0       13  magic "DAFTAR-EXPORT"
 * 13        1  format_version
 * 14        1  kdf id
 * 15        4  iterations (int32)
 * 19       16  salt
 * 35        1  cipher id
 * 36        8  created_at UTC epoch millis (int64)
 * ```
 */
class BackupHeader(
    val formatVersion: Int,
    val kdf: KdfId,
    val iterations: Int,
    val salt: ByteArray,
    val cipher: CipherId,
    val createdAtMillis: Long,
) {
    fun toBytes(): ByteArray {
        require(salt.size == SALT_BYTES) { "salt must be $SALT_BYTES bytes" }
        val buffer = ByteBuffer.allocate(HEADER_BYTES).order(ByteOrder.BIG_ENDIAN)
        buffer.put(MAGIC)
        buffer.put(formatVersion.toByte())
        buffer.put(kdf.code.toByte())
        buffer.putInt(iterations)
        buffer.put(salt)
        buffer.put(cipher.code.toByte())
        buffer.putLong(createdAtMillis)
        return buffer.array()
    }

    override fun equals(other: Any?): Boolean = other is BackupHeader &&
        other.formatVersion == formatVersion && other.kdf == kdf && other.iterations == iterations &&
        other.salt.contentEquals(salt) && other.cipher == cipher && other.createdAtMillis == createdAtMillis

    override fun hashCode(): Int {
        var result = formatVersion
        result = 31 * result + kdf.hashCode()
        result = 31 * result + iterations
        result = 31 * result + salt.contentHashCode()
        result = 31 * result + cipher.hashCode()
        result = 31 * result + createdAtMillis.hashCode()
        return result
    }

    override fun toString(): String =
        "BackupHeader(v$formatVersion, ${kdf.name}, iterations=$iterations, ${cipher.name}, created=$createdAtMillis)"

    companion object {
        /** ASCII marker; also the prefix of the cache hint used by the UI. */
        val MAGIC: ByteArray = "DAFTAR-EXPORT".toByteArray(Charsets.US_ASCII)
        const val FORMAT_VERSION = 1
        const val SALT_BYTES = 16
        const val HEADER_BYTES = 44

        /** Default PBKDF2 iteration count (OQ-16); timed on the reference weak device in T04. */
        const val DEFAULT_ITERATIONS = 600_000

        /** AES-GCM-HKDF ciphertext segment size (07 §8.2). */
        const val SEGMENT_BYTES = 1 shl 20

        /** Parses a header, rejecting a foreign file or a format newer than this build. */
        fun parse(bytes: ByteArray): BackupHeader {
            if (bytes.size < HEADER_BYTES) throw BackupException(BackupError.NOT_A_BACKUP)
            if (!bytes.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)) {
                throw BackupException(BackupError.NOT_A_BACKUP)
            }
            val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
            buffer.position(MAGIC.size)
            val version = buffer.get().toInt() and 0xFF
            if (version > FORMAT_VERSION) throw BackupException(BackupError.UNSUPPORTED_VERSION)
            if (version < 1) throw BackupException(BackupError.NOT_A_BACKUP)
            val kdf = KdfId.of(buffer.get().toInt() and 0xFF)
                ?: throw BackupException(BackupError.UNSUPPORTED_PARAMETERS)
            val iterations = buffer.int
            if (iterations <= 0) throw BackupException(BackupError.UNSUPPORTED_PARAMETERS)
            val salt = ByteArray(SALT_BYTES).also { buffer.get(it) }
            val cipher = CipherId.of(buffer.get().toInt() and 0xFF)
                ?: throw BackupException(BackupError.UNSUPPORTED_PARAMETERS)
            val createdAt = buffer.long
            return BackupHeader(version, kdf, iterations, salt, cipher, createdAt)
        }

        /** Reads exactly [HEADER_BYTES] from [input]; a short read is not a backup. */
        fun readFrom(input: InputStream): BackupHeader {
            val bytes = ByteArray(HEADER_BYTES)
            var read = 0
            while (read < HEADER_BYTES) {
                val n = try {
                    input.read(bytes, read, HEADER_BYTES - read)
                } catch (e: IOException) {
                    throw BackupException(BackupError.NOT_A_BACKUP, e)
                }
                if (n < 0) throw BackupException(BackupError.NOT_A_BACKUP)
                read += n
            }
            return parse(bytes)
        }
    }
}

/**
 * The tables included in an export: everything in 04 §3.1–3.8 **except** `import_job`, which is a
 * resumable in-progress import protocol, not user data (04 §10). Order is the schema's entity
 * order so the container layout is deterministic. Keys/verifier (§3.9) are never in the database.
 */
object BackupTables {
    val EXPORTED: List<String> = listOf(
        "operation_log", "audit_event", "document",
        "user_currency", "opening_balance", "opening_balance_history",
        "category", "money_movement", "movement_reversal", "movement_classification_change",
        "provenance_change", "movement_document",
        "obligation_series", "obligation", "obligation_settlement", "obligation_document",
        "due_date_change", "reminder_log",
        "debt", "debt_settlement", "debt_document",
        "check_auto_pay_notice", "check_instrument", "check_settlement", "check_ocr_suggestion",
        "check_document", "debt_check_link",
    )

    /** Explicitly never exported (04 §8.2 "لا يُصدَّر"). */
    val EXCLUDED: List<String> = listOf("import_job")

    /** Container paths of the non-table entries. */
    const val MANIFEST_PATH = "manifest.json"
    const val SETTINGS_PATH = "settings.json"
    const val TABLES_PREFIX = "tables/"
    const val ATTACHMENTS_PREFIX = "attachments/"
    const val TABLE_SUFFIX = ".ndjson"

    fun tablePath(table: String): String = "$TABLES_PREFIX$table$TABLE_SUFFIX"
    fun attachmentPath(privateFileId: String): String = "$ATTACHMENTS_PREFIX$privateFileId"

    fun tableOf(path: String): String? =
        if (path.startsWith(TABLES_PREFIX) && path.endsWith(TABLE_SUFFIX)) {
            path.removePrefix(TABLES_PREFIX).removeSuffix(TABLE_SUFFIX)
        } else {
            null
        }

    fun attachmentOf(path: String): String? =
        if (path.startsWith(ATTACHMENTS_PREFIX)) path.removePrefix(ATTACHMENTS_PREFIX) else null
}
