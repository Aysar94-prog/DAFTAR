package app.daftar.data.backup

import com.google.crypto.tink.StreamingAead
import java.io.IOException
import java.io.OutputStream
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Writes a `.daftar` container v1 (07 §8.2): the plaintext header, then a single encrypted stream
 * carrying a ZIP of `tables/<table>.ndjson`, `attachments/<private_file_id>`, `settings.json` and
 * `manifest.json`.
 *
 * Streaming properties:
 * - one forward pass; nothing is buffered whole and no plaintext ever reaches the disk;
 * - attachments are stored uncompressed (`Deflater.NO_COMPRESSION`) with a single pass (a `STORED`
 *   entry would need the CRC up front, i.e. a second read of a possibly 1.5 GB document);
 * - every entry is hashed while it is written, so the manifest holds its SHA-256 and size;
 * - ZIP entry times are pinned to the header's `created_at` so the output is deterministic.
 */
class BackupWriter(
    private val isCancelled: () -> Boolean = { false },
    private val onProgress: (BackupProgress) -> Unit = {},
) {

    /**
     * Writes the whole container to [out]. [aead] must already be built from the passphrase-derived
     * key; the header's bytes become the associated data of the stream.
     *
     * @throws BackupCancelledException if [isCancelled] returned true (the caller deletes the file).
     */
    fun write(
        out: OutputStream,
        header: BackupHeader,
        aead: StreamingAead,
        source: BackupSource,
        appVersion: String,
        roomSchemaVersion: Int,
    ): BackupManifest {
        val headerBytes = header.toBytes()
        try {
            out.write(headerBytes)
            onProgress(BackupProgress(BackupProgress.Phase.HEADER))
            val encrypted = aead.newEncryptingStream(out, headerBytes)
            val zip = ZipOutputStream(encrypted)
            val manifest = writeEntries(zip, header, source, appVersion, roomSchemaVersion)
            // Closing the ZIP finalises the deflate central directory and, through it, the Tink
            // stream (whose last segment marker is only written on close). It also closes [out].
            zip.close()
            return manifest
        } catch (e: GeneralSecurityException) {
            throw BackupException(BackupError.IO_FAILURE, e)
        } catch (e: IOException) {
            throw BackupException(BackupError.IO_FAILURE, e)
        }
    }

    private fun writeEntries(
        zip: ZipOutputStream,
        header: BackupHeader,
        source: BackupSource,
        appVersion: String,
        roomSchemaVersion: Int,
    ): BackupManifest {
        val tables = source.tables()
        val attachments = source.attachments()
        // 04 §10: a v1 file always carries exactly the export table set (empty tables included);
        // a new table is a format change, not an optional field.
        require(tables.map { it.name } == BackupTables.EXPORTED) {
            "export must carry exactly the v1 table set"
        }
        require(tables.map { it.name }.toSet().size == tables.size) { "duplicate table" }
        val tableManifests = ArrayList<TableManifest>(tables.size)
        var totalRows = 0L
        var written = 0

        zip.setLevel(Deflater.BEST_SPEED)
        for (table in tables) {
            checkCancelled()
            written += 1
            val entry = ZipEntry(BackupTables.tablePath(table.name)).apply { time = header.createdAtMillis }
            zip.putNextEntry(entry)
            val digest = MessageDigest.getInstance("SHA-256")
            val line = StringBuilder(256)
            var rows = 0L
            var bytes = 0L
            for (row in table.rows) {
                checkCancelled()
                line.setLength(0)
                rowToJson(table, row).writeTo(line)
                line.append('\n')
                val encoded = line.toString().toByteArray(Charsets.UTF_8)
                zip.write(encoded)
                digest.update(encoded)
                bytes += encoded.size
                rows += 1
                if (rows % PROGRESS_ROWS == 0L) {
                    onProgress(
                        BackupProgress(
                            BackupProgress.Phase.TABLES, table.name, written, tables.size,
                            totalRows + rows, 0, attachments.size,
                        ),
                    )
                }
            }
            zip.closeEntry()
            val manifest = TableManifest(
                name = table.name,
                columns = table.columns,
                affinities = table.affinities,
                rows = rows,
                bytes = bytes,
                sha256 = digest.digest().toHex(),
            )
            tableManifests += manifest
            totalRows += rows
            onProgress(
                BackupProgress(
                    BackupProgress.Phase.TABLES, table.name, written, tables.size, totalRows,
                    0, attachments.size,
                ),
            )
        }
        val attachmentManifests = ArrayList<AttachmentManifest>(attachments.size)
        var totalAttachmentBytes = 0L
        val attachmentBuffer = ByteArray(COPY_BUFFER)
        zip.setLevel(Deflater.NO_COMPRESSION)
        for ((index, ref) in attachments.withIndex()) {
            checkCancelled()
            // The id becomes a container path and, on restore, a file name: never emit a hostile one.
            require(PRIVATE_FILE_ID.matches(ref.privateFileId)) { "invalid private file id" }
            val entry = ZipEntry(BackupTables.attachmentPath(ref.privateFileId))
                .apply { time = header.createdAtMillis }
            zip.putNextEntry(entry)
            val digest = MessageDigest.getInstance("SHA-256")
            var size = 0L
            source.openAttachment(ref.privateFileId).use { input ->
                while (true) {
                    checkCancelled()
                    val n = input.read(attachmentBuffer)
                    if (n < 0) break
                    zip.write(attachmentBuffer, 0, n)
                    digest.update(attachmentBuffer, 0, n)
                    size += n
                }
            }
            zip.closeEntry()
            if (size != ref.sizeBytes) {
                // The database and the store disagree: fail instead of writing a file we cannot restore.
                throw BackupException(BackupError.AUTH_FAILED)
            }
            attachmentManifests += AttachmentManifest(ref.privateFileId, size, digest.digest().toHex())
            totalAttachmentBytes += size
            onProgress(
                BackupProgress(
                    BackupProgress.Phase.ATTACHMENTS, null, tables.size, tables.size, totalRows,
                    index + 1, attachments.size, totalAttachmentBytes,
                ),
            )
        }

        zip.setLevel(Deflater.BEST_SPEED)
        onProgress(BackupProgress(BackupProgress.Phase.SETTINGS, tablesWritten = tables.size, tablesTotal = tables.size, rowsWritten = totalRows))
        val settingsJson = source.settings()
        val settingsBytes = settingsJson.toJson().toByteArray(Charsets.UTF_8)
        zip.putNextEntry(ZipEntry(BackupTables.SETTINGS_PATH).apply { time = header.createdAtMillis })
        zip.write(settingsBytes)
        zip.closeEntry()
        val settingsDigest = MessageDigest.getInstance("SHA-256").digest(settingsBytes).toHex()

        val manifest = BackupManifest(
            formatVersion = header.formatVersion,
            appVersion = appVersion,
            roomSchemaVersion = roomSchemaVersion,
            createdAtMillis = header.createdAtMillis,
            defaultCurrency = source.defaultCurrencyCode(),
            lastOpeningBalanceDate = source.lastOpeningBalanceDate(),
            tables = tableManifests,
            attachments = attachmentManifests,
            settingsSha256 = settingsDigest,
            settingsBytes = settingsBytes.size.toLong(),
            totalRows = totalRows,
            totalAttachmentBytes = totalAttachmentBytes,
        )

        onProgress(BackupProgress(BackupProgress.Phase.MANIFEST, tablesWritten = tables.size, tablesTotal = tables.size, rowsWritten = totalRows))
        zip.putNextEntry(ZipEntry(BackupTables.MANIFEST_PATH).apply { time = header.createdAtMillis })
        zip.write(manifest.toJson().toJson().toByteArray(Charsets.UTF_8))
        zip.closeEntry()
        zip.finish()
        zip.flush()
        onProgress(BackupProgress(BackupProgress.Phase.DONE, tablesWritten = tables.size, tablesTotal = tables.size, rowsWritten = totalRows))
        return manifest
    }

    private fun rowToJson(table: TableSnapshot, row: Map<String, JsonValue>): JsonValue.Obj {
        val fields = LinkedHashMap<String, JsonValue>(table.columns.size)
        for (column in table.columns) {
            fields[column] = row[column] ?: JsonValue.Null
        }
        return JsonValue.Obj(fields)
    }

    private fun checkCancelled() {
        if (isCancelled()) throw BackupCancelledException()
    }

    private companion object {
        const val COPY_BUFFER = 64 * 1024
        const val PROGRESS_ROWS = 1_000L
        val PRIVATE_FILE_ID =
            Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")

        fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
    }
}
