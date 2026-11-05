package app.daftar.data.backup

import java.security.MessageDigest

/** Content marker for FR-BAK-08. Time, salt and app version do not constitute user-data changes. */
object BackupFingerprint {
    fun of(manifest: BackupManifest): String = combine(
        manifest.tables.map { it.name to it.sha256 }, manifest.settingsSha256,
    )

    /** Same NDJSON serialization as the writer, one row at a time, inside the source snapshot. */
    fun current(source: BackupSource): String {
        val tables = source.tables().map { table ->
            val digest = MessageDigest.getInstance("SHA-256")
            for (row in table.rows) {
                val fields = LinkedHashMap<String, JsonValue>()
                for (column in table.columns) fields[column] = row[column] ?: JsonValue.Null
                digest.update(JsonValue.Obj(fields).toJson().toByteArray(Charsets.UTF_8))
                digest.update(10.toByte())
            }
            table.name to hex(digest.digest())
        }
        return combine(tables, hex(MessageDigest.getInstance("SHA-256")
            .digest(source.settings().toJson().toByteArray(Charsets.UTF_8))))
    }

    private fun combine(tables: List<Pair<String, String>>, settings: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        for ((name, sha) in tables.sortedBy { it.first }) {
            digest.update("$name:$sha\n".toByteArray(Charsets.UTF_8))
        }
        digest.update(settings.toByteArray(Charsets.UTF_8))
        return hex(digest.digest())
    }
    private fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }
}
