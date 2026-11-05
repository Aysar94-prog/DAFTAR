package app.daftar.data.backup

import java.io.InputStream

/** One attachment offered to the export: the id is the `document.private_file_id` file name. */
data class AttachmentRef(val privateFileId: String, val sizeBytes: Long)

/**
 * One table of the snapshot. [columns] and [affinities] are parallel (`INTEGER`/`TEXT`/`REAL` per
 * the Room schema) and are recorded in the manifest so a schema drift is visible in the file and
 * detectable on restore (04 §10: a new column needs a format bump and a converter).
 *
 * [rows] is consumed exactly once, in order, while the producing read transaction is still open
 * (07 §8.3.4: one consistent WAL snapshot).
 */
class TableSnapshot(
    val name: String,
    val columns: List<String>,
    val affinities: List<String>,
    val rows: Sequence<Map<String, JsonValue>>,
) {
    init {
        require(name.isNotBlank()) { "empty table name" }
        require(columns.isNotEmpty()) { "table $name has no columns" }
        require(columns.size == affinities.size) { "table $name: affinity count mismatch" }
    }
}

/**
 * Everything an export needs, already a consistent snapshot. Implementations live in the data layer
 * (Room reads inside one transaction); the format library never touches Android APIs.
 */
interface BackupSource {
    fun tables(): List<TableSnapshot>
    fun attachments(): List<AttachmentRef>
    /** Plaintext bytes of a device-encrypted attachment, decrypted in-stream (07 §8.2). */
    fun openAttachment(privateFileId: String): InputStream
    /** Non-secret preferences (04 §3.9); opaque to the format library. */
    fun settings(): JsonValue
    fun defaultCurrencyCode(): String?
    fun lastOpeningBalanceDate(): String?
}

/** Per-table manifest record: column shape, row count and the SHA-256 of the NDJSON entry. */
data class TableManifest(
    val name: String,
    val columns: List<String>,
    val affinities: List<String>,
    val rows: Long,
    val bytes: Long,
    val sha256: String,
)

/** Per-attachment manifest record: plaintext size and SHA-256 of the entry in the container. */
data class AttachmentManifest(
    val privateFileId: String,
    val sizeBytes: Long,
    val sha256: String,
)

/**
 * `manifest.json` of the container (07 §8.2): format/app/schema versions, the default currency, the
 * last opening-balance date, and a digest + count for every file inside the container.
 *
 * It is the **last** ZIP entry because a forward-only encrypted stream cannot be revised after the
 * fact: every digest is only known once its entry has been streamed, and the spec forbids buffering
 * the payload (no plaintext on disk, bounded memory). A sequential reader therefore validates the
 * entries against the manifest after it arrives.
 */
data class BackupManifest(
    val formatVersion: Int,
    val appVersion: String,
    val roomSchemaVersion: Int,
    val createdAtMillis: Long,
    val defaultCurrency: String?,
    val lastOpeningBalanceDate: String?,
    val tables: List<TableManifest>,
    val attachments: List<AttachmentManifest>,
    val settingsSha256: String,
    val settingsBytes: Long,
    val totalRows: Long,
    val totalAttachmentBytes: Long,
) {
    fun totalAttachments(): Int = attachments.size

    fun table(name: String): TableManifest? = tables.firstOrNull { it.name == name }

    fun toJson(): JsonValue.Obj {
        val tablesJson = LinkedHashMap<String, JsonValue>()
        for (t in tables) tablesJson[t.name] = JsonValue.obj(
            "columns" to JsonValue.Arr(t.columns.map { JsonValue.Str(it) }),
            "affinities" to JsonValue.Arr(t.affinities.map { JsonValue.Str(it) }),
            "rows" to JsonValue.Num(t.rows),
            "bytes" to JsonValue.Num(t.bytes),
            "sha256" to JsonValue.Str(t.sha256),
        )
        val attachmentsJson = LinkedHashMap<String, JsonValue>()
        for (a in attachments) attachmentsJson[a.privateFileId] = JsonValue.obj(
            "size_bytes" to JsonValue.Num(a.sizeBytes),
            "sha256" to JsonValue.Str(a.sha256),
        )
        return JsonValue.obj(
            "format_version" to JsonValue.Num(formatVersion.toLong()),
            "app_version" to JsonValue.Str(appVersion),
            "room_schema_version" to JsonValue.Num(roomSchemaVersion.toLong()),
            "created_at" to JsonValue.Num(createdAtMillis),
            "default_currency" to JsonValue.of(defaultCurrency),
            "last_opening_balance_date" to JsonValue.of(lastOpeningBalanceDate),
            "tables" to JsonValue.Obj(tablesJson),
            "attachments" to JsonValue.Obj(attachmentsJson),
            "settings" to JsonValue.obj(
                "sha256" to JsonValue.Str(settingsSha256),
                "bytes" to JsonValue.Num(settingsBytes),
            ),
            "totals" to JsonValue.obj(
                "tables" to JsonValue.Num(tables.size.toLong()),
                "rows" to JsonValue.Num(totalRows),
                "attachments" to JsonValue.Num(attachments.size.toLong()),
                "attachment_bytes" to JsonValue.Num(totalAttachmentBytes),
            ),
        )
    }

    companion object {
        fun fromJson(obj: JsonValue.Obj): BackupManifest {
            val tablesJson = obj.obj("tables") ?: throw BackupException(BackupError.AUTH_FAILED)
            val tablesList = tablesJson.fields.map { (name, value) ->
                val t = value as? JsonValue.Obj ?: throw BackupException(BackupError.AUTH_FAILED)
                TableManifest(
                    name = name,
                    columns = (t.arr("columns")?.items ?: throw BackupException(BackupError.AUTH_FAILED))
                        .map { (it as? JsonValue.Str)?.value ?: throw BackupException(BackupError.AUTH_FAILED) },
                    affinities = (t.arr("affinities")?.items ?: throw BackupException(BackupError.AUTH_FAILED))
                        .map { (it as? JsonValue.Str)?.value ?: throw BackupException(BackupError.AUTH_FAILED) },
                    rows = t.num("rows") ?: throw BackupException(BackupError.AUTH_FAILED),
                    bytes = t.num("bytes") ?: throw BackupException(BackupError.AUTH_FAILED),
                    sha256 = t.str("sha256") ?: throw BackupException(BackupError.AUTH_FAILED),
                )
            }
            val attachmentsJson = obj.obj("attachments") ?: throw BackupException(BackupError.AUTH_FAILED)
            val attachments = attachmentsJson.fields.map { (id, value) ->
                val a = value as? JsonValue.Obj ?: throw BackupException(BackupError.AUTH_FAILED)
                AttachmentManifest(
                    privateFileId = id,
                    sizeBytes = a.num("size_bytes") ?: throw BackupException(BackupError.AUTH_FAILED),
                    sha256 = a.str("sha256") ?: throw BackupException(BackupError.AUTH_FAILED),
                )
            }
            val settings = obj.obj("settings") ?: throw BackupException(BackupError.AUTH_FAILED)
            val totals = obj.obj("totals") ?: throw BackupException(BackupError.AUTH_FAILED)
            return BackupManifest(
                formatVersion = obj.num("format_version")?.toInt() ?: throw BackupException(BackupError.AUTH_FAILED),
                appVersion = obj.str("app_version") ?: throw BackupException(BackupError.AUTH_FAILED),
                roomSchemaVersion = obj.num("room_schema_version")?.toInt() ?: throw BackupException(BackupError.AUTH_FAILED),
                createdAtMillis = obj.num("created_at") ?: throw BackupException(BackupError.AUTH_FAILED),
                defaultCurrency = obj.str("default_currency"),
                lastOpeningBalanceDate = obj.str("last_opening_balance_date"),
                tables = tablesList,
                attachments = attachments,
                settingsSha256 = settings.str("sha256") ?: throw BackupException(BackupError.AUTH_FAILED),
                settingsBytes = settings.num("bytes") ?: throw BackupException(BackupError.AUTH_FAILED),
                totalRows = totals.num("rows") ?: throw BackupException(BackupError.AUTH_FAILED),
                totalAttachmentBytes = totals.num("attachment_bytes") ?: throw BackupException(BackupError.AUTH_FAILED),
            )
        }
    }
}

/**
 * Coarse progress for the export screen (NFR-15, SCR-43). The order is the progress order the UI
 * may map directly onto a percentage: [Phase.PREPARING] (key derivation) → the writer's phases →
 * [Phase.VERIFYING] (re-reading the written file, FR-BAK-04).
 */
data class BackupProgress(
    val phase: Phase,
    val currentTable: String? = null,
    val tablesWritten: Int = 0,
    val tablesTotal: Int = 0,
    val rowsWritten: Long = 0,
    val attachmentsWritten: Int = 0,
    val attachmentsTotal: Int = 0,
    val bytesWritten: Long = 0,
) {
    enum class Phase { PREPARING, HEADER, TABLES, ATTACHMENTS, SETTINGS, MANIFEST, DONE, VERIFYING }
}

/**
 * Receives a decrypted export in container order. Every callback must consume its payload before
 * returning (the underlying stream is sequential); table rows are pushed row by row.
 */
interface BackupVisitor {
    /** A table is starting. Column shape is authoritative in [onManifest] (the manifest is last). */
    fun onTableStart(name: String) {}
    fun onTableRow(name: String, row: Map<String, JsonValue>) {}
    /** Plaintext bytes of one attachment; read fully before returning. */
    fun onAttachment(privateFileId: String, bytes: InputStream) {}
    fun onSettings(settings: JsonValue) {}
    /** Called once, after every entry has been validated against it. */
    fun onManifest(manifest: BackupManifest) {}
}
