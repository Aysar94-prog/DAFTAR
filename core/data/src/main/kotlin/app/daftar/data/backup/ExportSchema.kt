package app.daftar.data.backup

/**
 * Declared column shape of every exported table, in the order of [BackupTables.EXPORTED].
 *
 * This is the **code-side contract of format v1**, not a reflection of whatever the live database
 * happens to contain: the serializer writes rows under these names and records them in the
 * manifest, so a schema change is a deliberate format change (04 §10: a new column or table
 * requires a serializer update, a format bump, and a converter for the old format). It is
 * generated from the Room schema exported at
 * `core/data/schemas/app.daftar.data.db.AppDatabase/2.json`; regenerate it there after a schema
 * change instead of editing it by hand.
 */
object ExportSchema {

    /** One table's declared shape; the two lists are parallel by construction. */
    data class TableShape(val columns: List<String>, val affinities: List<String>) {
        constructor(vararg pairs: Pair<String, String>) :
            this(pairs.map { it.first }, pairs.map { it.second })
    }

    private val SHAPES: Map<String, TableShape> = linkedMapOf(
        "operation_log" to TableShape(
            "operation_key" to "TEXT",
            "operation_type" to "TEXT",
            "created_at" to "INTEGER",
            "result_ref" to "TEXT",
        ),
        "audit_event" to TableShape(
            "id" to "TEXT",
            "entity_type" to "TEXT",
            "entity_id" to "TEXT",
            "action" to "TEXT",
            "before_json" to "TEXT",
            "after_json" to "TEXT",
            "at" to "INTEGER",
        ),
        "document" to TableShape(
            "id" to "TEXT",
            "kind" to "TEXT",
            "title" to "TEXT",
            "media_type" to "TEXT",
            "private_file_id" to "TEXT",
            "size_bytes" to "INTEGER",
            "sha256" to "TEXT",
            "encryption_scheme" to "TEXT",
            "page_count" to "INTEGER",
            "source" to "TEXT",
            "ocr_text" to "TEXT",
            "doc_date" to "TEXT",
            "note" to "TEXT",
            "created_at" to "INTEGER",
            "deleted_at" to "INTEGER",
        ),
        "user_currency" to TableShape(
            "code" to "TEXT",
            "is_default" to "INTEGER",
            "enabled_at" to "INTEGER",
        ),
        "opening_balance" to TableShape(
            "currency" to "TEXT",
            "amount_minor" to "INTEGER",
            "effective_date" to "TEXT",
            "updated_at" to "INTEGER",
        ),
        "opening_balance_history" to TableShape(
            "id" to "TEXT",
            "currency" to "TEXT",
            "old_amount_minor" to "INTEGER",
            "new_amount_minor" to "INTEGER",
            "old_effective_date" to "TEXT",
            "new_effective_date" to "TEXT",
            "changed_at" to "INTEGER",
        ),
        "category" to TableShape(
            "id" to "TEXT",
            "kind" to "TEXT",
            "name_res_key" to "TEXT",
            "custom_name" to "TEXT",
            "icon" to "TEXT",
            "color" to "TEXT",
            "is_system_other" to "INTEGER",
            "archived_at" to "INTEGER",
            "merged_into_id" to "TEXT",
            "sort_order" to "INTEGER",
        ),
        "money_movement" to TableShape(
            "id" to "TEXT",
            "direction" to "TEXT",
            "classification" to "TEXT",
            "category_id" to "TEXT",
            "amount_minor" to "INTEGER",
            "currency" to "TEXT",
            "effective_date" to "TEXT",
            "source_type" to "TEXT",
            "provenance" to "TEXT",
            "note" to "TEXT",
            "supersedes_id" to "TEXT",
            "operation_key" to "TEXT",
            "created_at" to "INTEGER",
            "created_zone" to "TEXT",
            "version" to "INTEGER",
        ),
        "movement_reversal" to TableShape(
            "id" to "TEXT",
            "movement_id" to "TEXT",
            "reason" to "TEXT",
            "reversed_at" to "INTEGER",
            "operation_key" to "TEXT",
        ),
        "movement_classification_change" to TableShape(
            "id" to "TEXT",
            "movement_id" to "TEXT",
            "from_classification" to "TEXT",
            "to_classification" to "TEXT",
            "from_category_id" to "TEXT",
            "to_category_id" to "TEXT",
            "changed_at" to "INTEGER",
            "trigger" to "TEXT",
            "operation_key" to "TEXT",
        ),
        "provenance_change" to TableShape(
            "id" to "TEXT",
            "movement_id" to "TEXT",
            "from_provenance" to "TEXT",
            "to_provenance" to "TEXT",
            "changed_at" to "INTEGER",
        ),
        "movement_document" to TableShape(
            "movement_id" to "TEXT",
            "document_id" to "TEXT",
            "created_at" to "INTEGER",
        ),
        "obligation_series" to TableShape(
            "id" to "TEXT",
            "title" to "TEXT",
            "type" to "TEXT",
            "count" to "INTEGER",
            "frequency" to "TEXT",
            "first_due_date" to "TEXT",
            "amount_minor" to "INTEGER",
            "currency" to "TEXT",
            "category_id" to "TEXT",
            "remainder_rule" to "TEXT",
            "created_at" to "INTEGER",
        ),
        "obligation" to TableShape(
            "id" to "TEXT",
            "type" to "TEXT",
            "title" to "TEXT",
            "expected_amount_minor" to "INTEGER",
            "currency" to "TEXT",
            "category_id" to "TEXT",
            "due_date" to "TEXT",
            "original_due_date" to "TEXT",
            "due_revision" to "INTEGER",
            "status" to "TEXT",
            "series_id" to "TEXT",
            "series_index" to "INTEGER",
            "reminder_offsets" to "INTEGER",
            "note" to "TEXT",
            "created_at" to "INTEGER",
            "cancelled_at" to "INTEGER",
            "version" to "INTEGER",
        ),
        "obligation_settlement" to TableShape(
            "id" to "TEXT",
            "obligation_id" to "TEXT",
            "movement_id" to "TEXT",
            "amount_minor" to "INTEGER",
            "created_at" to "INTEGER",
            "reversed_at" to "INTEGER",
            "operation_key" to "TEXT",
        ),
        "obligation_document" to TableShape(
            "obligation_id" to "TEXT",
            "document_id" to "TEXT",
            "created_at" to "INTEGER",
        ),
        "due_date_change" to TableShape(
            "id" to "TEXT",
            "target_type" to "TEXT",
            "target_id" to "TEXT",
            "old_date" to "TEXT",
            "new_date" to "TEXT",
            "new_revision" to "INTEGER",
            "changed_at" to "INTEGER",
            "reason" to "TEXT",
        ),
        "reminder_log" to TableShape(
            "id" to "TEXT",
            "target_type" to "TEXT",
            "target_id" to "TEXT",
            "due_revision" to "INTEGER",
            "offset_days" to "INTEGER",
            "fire_date" to "TEXT",
            "posted_at" to "INTEGER",
            "cancelled_at" to "INTEGER",
        ),
        "debt" to TableShape(
            "id" to "TEXT",
            "direction" to "TEXT",
            "origination_type" to "TEXT",
            "counterparty_name" to "TEXT",
            "original_amount_minor" to "INTEGER",
            "currency" to "TEXT",
            "debt_date" to "TEXT",
            "due_date" to "TEXT",
            "description" to "TEXT",
            "category_id" to "TEXT",
            "pre_existing" to "INTEGER",
            "origination_movement_id" to "TEXT",
            "remaining_cached_minor" to "INTEGER",
            "status_cached" to "TEXT",
            "manual_close_reason" to "TEXT",
            "reminder_offsets" to "INTEGER",
            "created_at" to "INTEGER",
            "version" to "INTEGER",
        ),
        "debt_settlement" to TableShape(
            "id" to "TEXT",
            "debt_id" to "TEXT",
            "movement_id" to "TEXT",
            "amount_minor" to "INTEGER",
            "created_at" to "INTEGER",
            "reversed_at" to "INTEGER",
            "operation_key" to "TEXT",
        ),
        "debt_document" to TableShape(
            "debt_id" to "TEXT",
            "document_id" to "TEXT",
            "created_at" to "INTEGER",
        ),
        "check_auto_pay_notice" to TableShape(
            "id" to "TEXT",
            "check_id" to "TEXT",
            "due_revision" to "INTEGER",
            "posted_at" to "INTEGER",
        ),
        "check_instrument" to TableShape(
            "id" to "TEXT",
            "direction" to "TEXT",
            "status" to "TEXT",
            "processing_state" to "TEXT",
            "check_number" to "TEXT",
            "bank_name" to "TEXT",
            "payee" to "TEXT",
            "amount_minor" to "INTEGER",
            "currency" to "TEXT",
            "due_date" to "TEXT",
            "original_due_date" to "TEXT",
            "due_revision" to "INTEGER",
            "purpose" to "TEXT",
            "classification" to "TEXT",
            "category_id" to "TEXT",
            "image_document_id" to "TEXT",
            "confirmed_at" to "INTEGER",
            "processed_at" to "INTEGER",
            "processed_zone" to "TEXT",
            "reminder_offsets" to "INTEGER",
            "note" to "TEXT",
            "created_at" to "INTEGER",
            "version" to "INTEGER",
        ),
        "check_settlement" to TableShape(
            "id" to "TEXT",
            "check_id" to "TEXT",
            "movement_id" to "TEXT",
            "amount_minor" to "INTEGER",
            "due_revision" to "INTEGER",
            "created_at" to "INTEGER",
            "reversed_at" to "INTEGER",
            "operation_key" to "TEXT",
        ),
        "check_ocr_suggestion" to TableShape(
            "id" to "TEXT",
            "check_id" to "TEXT",
            "field" to "TEXT",
            "suggested_value" to "TEXT",
            "confidence" to "REAL",
            "ocr_run_id" to "TEXT",
            "created_at" to "INTEGER",
        ),
        "check_document" to TableShape(
            "check_id" to "TEXT",
            "document_id" to "TEXT",
            "created_at" to "INTEGER",
        ),
        "debt_check_link" to TableShape(
            "id" to "TEXT",
            "debt_id" to "TEXT",
            "check_id" to "TEXT",
            "link_type" to "TEXT",
            "overlap_amount_minor" to "INTEGER",
            "created_at" to "INTEGER",
            "removed_at" to "INTEGER",
            "operation_key" to "TEXT",
        ),
    )

    /** Container order; must match [BackupTables.EXPORTED] exactly (the writer asserts it). */
    val TABLES: List<String> = SHAPES.keys.toList()

    fun shapeOf(table: String): TableShape =
        SHAPES[table] ?: error("table $table is not part of export format v1")

    init {
        require(TABLES == BackupTables.EXPORTED) {
            "ExportSchema order drifted from BackupTables.EXPORTED"
        }
    }
}
