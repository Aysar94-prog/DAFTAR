package app.daftar.data.backup

import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.zip.ZipException
import java.util.zip.ZipInputStream

/**
 * Reads and verifies a `.daftar` container v1 (07 §8.2). Sequential by design: the encrypted stream
 * cannot be seeked, so entries are streamed in order and validated against the manifest, which is
 * the last entry (see [BackupManifest]).
 *
 * Verification is complete before the caller may commit anything: every entry's SHA-256, byte count
 * and row count must match the manifest, the table set must be exactly the v1 export set, and the
 * totals must add up. A wrong passphrase, a truncated file, a flipped byte and an edited header all
 * surface as [BackupError.AUTH_FAILED] without distinguishing them (07 §8.5: no leak).
 */
class BackupReader(private val input: InputStream, private val passphrase: CharArray) {

    /**
     * Streams the container into [visitor] and returns the validated manifest. The caller must not
     * commit a restore until this returns and [verify] has passed — which it does internally.
     */
    fun read(visitor: BackupVisitor = object : BackupVisitor {}): BackupManifest {
        val header = BackupHeader.readFrom(input)
        if (header.formatVersion != BackupHeader.FORMAT_VERSION) {
            // Newer versions were rejected while parsing; anything else here is unknown.
            throw BackupException(BackupError.UNSUPPORTED_VERSION)
        }
        val decrypted = BackupCrypto.decryptingStream(passphrase, header, input)
        val zip = ZipInputStream(BufferedInputStream(decrypted, BUFFER))
        return zip.use {
            val streamed = LinkedHashMap<String, StreamedEntry>()
            var manifest: BackupManifest? = null
            val drain = ByteArray(COPY_BUFFER)
            try {
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val name = entry.name
                    if (streamed.containsKey(name)) throw BackupException(BackupError.AUTH_FAILED)
                    when {
                        name == BackupTables.MANIFEST_PATH -> {
                            if (manifest != null) throw BackupException(BackupError.AUTH_FAILED)
                            val bytes = readFully(zip, drain)
                            manifest = parseManifest(bytes)
                        }
                        name == BackupTables.SETTINGS_PATH -> {
                            val digest = MessageDigest.getInstance("SHA-256")
                            val counting = CountingInputStream(zip)
                            val bytes = readFully(DigestInputStream(counting, digest), drain)
                            streamed[name] = StreamedEntry(digest.digest().toHex(), counting.count, 0)
                            visitor.onSettings(parseJson(bytes))
                        }
                        else -> {
                            val table = BackupTables.tableOf(name)
                            val attachmentId = BackupTables.attachmentOf(name)
                            when {
                                table != null -> streamed[name] = readTable(zip, table, visitor, drain)
                                attachmentId != null -> {
                                    requireAttachmentId(attachmentId)
                                    streamed[name] = readAttachment(zip, attachmentId, visitor, drain)
                                }
                                else -> throw BackupException(BackupError.AUTH_FAILED)
                            }
                        }
                    }
                    zip.closeEntry()
                }
                // ZipInputStream stops before the central directory. It can span further AEAD
                // segments when there are many attachments; authenticate through the final segment.
                while (decrypted.read(drain) != -1) { /* bounded streaming drain */ }
            } catch (e: ZipException) {
                throw BackupException(BackupError.AUTH_FAILED, e)
            } catch (e: IOException) {
                // Tink reports a wrong key or a damaged stream as an IOException while reading.
                throw BackupException(BackupError.AUTH_FAILED, e)
            }
            val validated = manifest ?: throw BackupException(BackupError.AUTH_FAILED)
            verify(validated, streamed)
            visitor.onManifest(validated)
            validated
        }
    }

    private fun readTable(
        zip: ZipInputStream,
        table: String,
        visitor: BackupVisitor,
        drain: ByteArray,
    ): StreamedEntry {
        visitor.onTableStart(table)
        val digest = MessageDigest.getInstance("SHA-256")
        val counting = CountingInputStream(zip)
        val reader = BufferedReader(InputStreamReader(DigestInputStream(counting, digest), Charsets.UTF_8), BUFFER)
        var rows = 0L
        while (true) {
            // ZipInputStream returns EOF at the end of the current entry, so this cannot read past it.
            val line = reader.readLine() ?: break
            if (line.isBlank()) continue
            val row = JsonReader.parse(line) as? JsonValue.Obj ?: throw BackupException(BackupError.AUTH_FAILED)
            visitor.onTableRow(table, row.fields)
            rows += 1
        }
        return StreamedEntry(digest.digest().toHex(), counting.count, rows)
    }

    private fun readAttachment(
        zip: ZipInputStream,
        privateFileId: String,
        visitor: BackupVisitor,
        drain: ByteArray,
    ): StreamedEntry {
        val digest = MessageDigest.getInstance("SHA-256")
        val counting = CountingInputStream(zip)
        val digesting = DigestInputStream(counting, digest)
        visitor.onAttachment(privateFileId, digesting)
        // Drain whatever the visitor left so the digest and count cover the whole entry.
        while (digesting.read(drain) >= 0) {
            // discard
        }
        return StreamedEntry(digest.digest().toHex(), counting.count, 0)
    }

    private fun verify(manifest: BackupManifest, streamed: Map<String, StreamedEntry>) {
        if (manifest.formatVersion != BackupHeader.FORMAT_VERSION) {
            throw BackupException(BackupError.AUTH_FAILED)
        }
        val expectedTables = BackupTables.EXPORTED
        if (manifest.tables.size != expectedTables.size ||
            manifest.tables.map { it.name }.toSet() != expectedTables.toSet()
        ) {
            throw BackupException(BackupError.AUTH_FAILED)
        }
        if (manifest.attachments.map { it.privateFileId }.toSet().size != manifest.attachments.size) {
            throw BackupException(BackupError.AUTH_FAILED)
        }
        var rowsTotal = 0L
        for (table in manifest.tables) {
            val entry = streamed[BackupTables.tablePath(table.name)]
                ?: throw BackupException(BackupError.AUTH_FAILED)
            if (entry.sha256 != table.sha256 || entry.bytes != table.bytes || entry.rows != table.rows) {
                throw BackupException(BackupError.AUTH_FAILED)
            }
            rowsTotal += table.rows
        }
        val settings = streamed[BackupTables.SETTINGS_PATH] ?: throw BackupException(BackupError.AUTH_FAILED)
        if (settings.sha256 != manifest.settingsSha256 || settings.bytes != manifest.settingsBytes) {
            throw BackupException(BackupError.AUTH_FAILED)
        }
        var attachmentBytes = 0L
        for (attachment in manifest.attachments) {
            val entry = streamed[BackupTables.attachmentPath(attachment.privateFileId)]
                ?: throw BackupException(BackupError.AUTH_FAILED)
            if (entry.sha256 != attachment.sha256 || entry.bytes != attachment.sizeBytes) {
                throw BackupException(BackupError.AUTH_FAILED)
            }
            attachmentBytes += attachment.sizeBytes
        }
        if (streamed.size != manifest.tables.size + manifest.attachments.size + 1) {
            throw BackupException(BackupError.AUTH_FAILED)
        }
        if (manifest.totalRows != rowsTotal || manifest.totalAttachmentBytes != attachmentBytes) {
            throw BackupException(BackupError.AUTH_FAILED)
        }
    }

    private fun parseManifest(bytes: ByteArray): BackupManifest {
        val obj = JsonReader.parse(String(bytes, Charsets.UTF_8)) as? JsonValue.Obj
            ?: throw BackupException(BackupError.AUTH_FAILED)
        return BackupManifest.fromJson(obj)
    }

    private fun parseJson(bytes: ByteArray): JsonValue = JsonReader.parse(String(bytes, Charsets.UTF_8))

    private fun readFully(input: InputStream, drain: ByteArray): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        while (true) {
            val n = input.read(drain)
            if (n < 0) break
            out.write(drain, 0, n)
        }
        return out.toByteArray()
    }

    /** Attachment ids become file names on restore, so a hostile path must never pass (08 §5). */
    private fun requireAttachmentId(id: String) {
        if (!PRIVATE_FILE_ID.matches(id)) throw BackupException(BackupError.AUTH_FAILED)
    }

    private data class StreamedEntry(val sha256: String, val bytes: Long, val rows: Long)

    private companion object {
        const val BUFFER = 64 * 1024
        const val COPY_BUFFER = 64 * 1024
        val PRIVATE_FILE_ID =
            Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")

        fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
    }
}

/** Counts bytes read through it (the manifest records entry sizes). */
internal class CountingInputStream(private val delegate: InputStream) : InputStream() {
    var count: Long = 0
        private set

    override fun read(): Int {
        val value = delegate.read()
        if (value >= 0) count += 1
        return value
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        val n = delegate.read(b, off, len)
        if (n > 0) count += n
        return n
    }

    override fun close() = delegate.close()
}
