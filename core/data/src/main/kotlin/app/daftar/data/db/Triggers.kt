package app.daftar.data.db

import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Defence-in-depth invariants as SQLite triggers (04 §1.6). Room neither generates CHECK
 * constraints nor validates triggers, so every statement is idempotent (`IF NOT EXISTS`) and is
 * (re)applied on create, on every open, and at the end of every migration. Domain code remains
 * the primary enforcement point.
 *
 * Partial-uniqueness rules ("one default currency") are triggers rather than partial indexes:
 * Room compares the indexes it knows about when validating migrations, so an extra partial index
 * would break validation (deviation from 04 §3, recorded in PROJECT-STATUS).
 */
object Triggers {

    private fun abort(message: String) = "SELECT RAISE(ABORT, '$message')"

    private const val CLASSIFICATION_DIRECTION_MISMATCH = """
        (NEW.classification IN ('INCOME','PRINCIPAL_IN') AND NEW.direction <> 'IN') OR
        (NEW.classification IN ('EXPENSE','PRINCIPAL_OUT','OTHER_OUTFLOW') AND NEW.direction <> 'OUT') OR
        NEW.classification NOT IN ('INCOME','PRINCIPAL_IN','EXPENSE','PRINCIPAL_OUT','OTHER_OUTFLOW')"""

    private const val CATEGORY_RULE_BROKEN = """
        (NEW.classification IN ('INCOME','EXPENSE') AND (NEW.category_id IS NULL OR
            (SELECT kind FROM category WHERE id = NEW.category_id) IS NOT NEW.classification)) OR
        (NEW.classification NOT IN ('INCOME','EXPENSE') AND NEW.category_id IS NOT NULL)"""

    val statements: List<String> = listOf(
        // operation_log is append-only: idempotency must never be undone.
        "CREATE TRIGGER IF NOT EXISTS operation_log_no_update BEFORE UPDATE ON operation_log BEGIN ${abort("operation_log is append-only")}; END",
        "CREATE TRIGGER IF NOT EXISTS operation_log_no_delete BEFORE DELETE ON operation_log BEGIN ${abort("operation_log is append-only")}; END",

        // Category budgets are preferences, not ledger movements; keep their value and category valid.
        """CREATE TRIGGER IF NOT EXISTS category_budget_insert_rules BEFORE INSERT ON category_monthly_budget
           WHEN NEW.amount_minor < 0 OR (SELECT kind FROM category WHERE id=NEW.category_id) IS NOT 'EXPENSE'
           BEGIN ${abort("category budget rule violated")}; END""",
        """CREATE TRIGGER IF NOT EXISTS category_budget_update_rules BEFORE UPDATE OF
           category_id, currency, effective_month, amount_minor, apply_forward ON category_monthly_budget
           WHEN NEW.amount_minor < 0 OR (SELECT kind FROM category WHERE id=NEW.category_id) IS NOT 'EXPENSE'
           BEGIN ${abort("category budget rule violated")}; END""",

        // INV-01 / INV-02 on insert.
        """CREATE TRIGGER IF NOT EXISTS movement_insert_rules BEFORE INSERT ON money_movement
           WHEN NEW.amount_minor <= 0 OR $CLASSIFICATION_DIRECTION_MISMATCH OR $CATEGORY_RULE_BROKEN
             OR (NEW.provenance <> 'USER' AND NEW.source_type <> 'CHECK_PAYMENT')
           BEGIN ${abort("money_movement rule violated")}; END""",
        // Reclassification may change classification/category only, within the same rules.
        """CREATE TRIGGER IF NOT EXISTS movement_update_rules BEFORE UPDATE OF classification, category_id ON money_movement
           WHEN $CLASSIFICATION_DIRECTION_MISMATCH OR $CATEGORY_RULE_BROKEN
           BEGIN ${abort("money_movement rule violated")}; END""",
        // Financial fields are immutable once posted: corrections are reversal + superseding movement (DR-41).
        """CREATE TRIGGER IF NOT EXISTS movement_immutable_fields BEFORE UPDATE OF
             amount_minor, currency, direction, effective_date, source_type, operation_key, supersedes_id, created_at
           ON money_movement BEGIN ${abort("posted money_movement is immutable")}; END""",
        // No hard delete of a posted movement (DR-09).
        "CREATE TRIGGER IF NOT EXISTS movement_no_delete BEFORE DELETE ON money_movement BEGIN ${abort("posted money_movement cannot be deleted")}; END",

        // INV-04: reversals are append-only.
        "CREATE TRIGGER IF NOT EXISTS reversal_no_update BEFORE UPDATE ON movement_reversal BEGIN ${abort("movement_reversal is append-only")}; END",
        "CREATE TRIGGER IF NOT EXISTS reversal_no_delete BEFORE DELETE ON movement_reversal BEGIN ${abort("movement_reversal is append-only")}; END",

        """CREATE TRIGGER IF NOT EXISTS movement_provenance_upgrade BEFORE UPDATE OF provenance ON money_movement
           WHEN NOT (OLD.source_type = 'CHECK_PAYMENT' AND OLD.provenance = 'AUTO_ASSUMED' AND NEW.provenance = 'USER_CONFIRMED')
           BEGIN ${abort("provenance upgrade only")}; END""",
        "CREATE TRIGGER IF NOT EXISTS provenance_history_no_update BEFORE UPDATE ON provenance_change BEGIN ${abort("provenance history immutable")}; END",
        "CREATE TRIGGER IF NOT EXISTS provenance_history_no_delete BEFORE DELETE ON provenance_change BEGIN ${abort("provenance history immutable")}; END",

        // Exactly one default currency.
        """CREATE TRIGGER IF NOT EXISTS currency_single_default_insert BEFORE INSERT ON user_currency
           WHEN NEW.is_default = 1 AND EXISTS (SELECT 1 FROM user_currency WHERE is_default = 1)
           BEGIN ${abort("only one default currency")}; END""",
        """CREATE TRIGGER IF NOT EXISTS currency_single_default_update BEFORE UPDATE OF is_default ON user_currency
           WHEN NEW.is_default = 1 AND EXISTS (SELECT 1 FROM user_currency WHERE is_default = 1 AND code <> NEW.code)
           BEGIN ${abort("only one default currency")}; END""",

        // FR-CAT-04: the system "other" category is never deleted or archived.
        """CREATE TRIGGER IF NOT EXISTS category_other_protected BEFORE DELETE ON category
           WHEN OLD.is_system_other = 1 BEGIN ${abort("system category cannot be deleted")}; END""",

        // --- Obligations (M03-P01) ---
        // New obligations start open with a positive amount; series hold 1..120 installments.
        """CREATE TRIGGER IF NOT EXISTS obligation_insert_rules BEFORE INSERT ON obligation
           WHEN NEW.expected_amount_minor <= 0 OR NEW.status NOT IN ('PENDING','POSTPONED')
             OR NEW.type NOT IN ('BILL','INSTALLMENT')
           BEGIN ${abort("obligation rule violated")}; END""",
        """CREATE TRIGGER IF NOT EXISTS obligation_amount_rule BEFORE UPDATE OF expected_amount_minor ON obligation
           WHEN NEW.expected_amount_minor <= 0 OR OLD.status NOT IN ('PENDING','POSTPONED')
           BEGIN ${abort("obligation amount rule violated")}; END""",
        """CREATE TRIGGER IF NOT EXISTS obligation_series_rules BEFORE INSERT ON obligation_series
           WHEN NEW.count < 1 OR NEW.count > 120 OR NEW.amount_minor <= 0
           BEGIN ${abort("obligation_series rule violated")}; END""",
        // INV-22: PAID exactly when one non-reversed settlement exists (checked on every status change).
        """CREATE TRIGGER IF NOT EXISTS obligation_status_matches_settlement BEFORE UPDATE OF status ON obligation
           WHEN NEW.status NOT IN ('PENDING','POSTPONED','PAID','CANCELLED')
             OR (NEW.status = 'PAID') <> EXISTS (SELECT 1 FROM obligation_settlement
                  WHERE obligation_id = NEW.id AND reversed_at IS NULL)
           BEGIN ${abort("obligation status does not match its settlement (INV-22)")}; END""",
        "CREATE TRIGGER IF NOT EXISTS obligation_no_delete_settled BEFORE DELETE ON obligation " +
            "WHEN EXISTS (SELECT 1 FROM obligation_settlement WHERE obligation_id = OLD.id) " +
            "BEGIN ${abort("obligation with settlements cannot be deleted")}; END",
        // INV-22: at most one live settlement per obligation, and settling needs an open obligation.
        """CREATE TRIGGER IF NOT EXISTS settlement_single_active BEFORE INSERT ON obligation_settlement
           WHEN EXISTS (SELECT 1 FROM obligation_settlement WHERE obligation_id = NEW.obligation_id AND reversed_at IS NULL)
             OR NEW.reversed_at IS NOT NULL OR NEW.amount_minor <= 0
           BEGIN ${abort("obligation already has a settlement (INV-22)")}; END""",
        // Settlements are append-only except for being reversed once.
        """CREATE TRIGGER IF NOT EXISTS settlement_immutable BEFORE UPDATE OF
             id, obligation_id, movement_id, amount_minor, created_at, operation_key ON obligation_settlement
           BEGIN ${abort("obligation_settlement is immutable")}; END""",
        """CREATE TRIGGER IF NOT EXISTS settlement_reverse_once BEFORE UPDATE OF reversed_at ON obligation_settlement
           WHEN OLD.reversed_at IS NOT NULL OR NEW.reversed_at IS NULL
           BEGIN ${abort("obligation_settlement can be reversed only once")}; END""",
        "CREATE TRIGGER IF NOT EXISTS settlement_no_delete BEFORE DELETE ON obligation_settlement BEGIN ${abort("obligation_settlement is append-only")}; END",
        // Postponement history is an audit log.
        "CREATE TRIGGER IF NOT EXISTS due_change_no_update BEFORE UPDATE ON due_date_change BEGIN ${abort("due_date_change is append-only")}; END",
        "CREATE TRIGGER IF NOT EXISTS due_change_no_delete BEFORE DELETE ON due_date_change BEGIN ${abort("due_date_change is append-only")}; END",
        // "A movement settles an obligation or a check, never both" is added with check_settlement in M04.

        // --- Debts (M04-P01) ---
        // Origination type matches the direction; amount positive; a counterparty; credit debts never pre-existing.
        """CREATE TRIGGER IF NOT EXISTS debt_insert_rules BEFORE INSERT ON debt
           WHEN NEW.original_amount_minor <= 0 OR trim(NEW.counterparty_name) = ''
             OR NEW.remaining_cached_minor <> NEW.original_amount_minor OR NEW.status_cached <> 'ACTIVE'
             OR NOT ((NEW.origination_type IN ('CASH_LENT','CREDIT_SALE') AND NEW.direction = 'RECEIVABLE')
                  OR (NEW.origination_type IN ('CASH_BORROWED','CREDIT_PURCHASE') AND NEW.direction = 'PAYABLE'))
             OR (NEW.pre_existing = 1 AND NEW.origination_type IN ('CREDIT_SALE','CREDIT_PURCHASE'))
             OR (NEW.origination_movement_id IS NOT NULL AND (NEW.pre_existing = 1 OR NEW.origination_type IN ('CREDIT_SALE','CREDIT_PURCHASE')))
             OR (NEW.origination_movement_id IS NULL AND NEW.pre_existing = 0 AND NEW.origination_type IN ('CASH_LENT','CASH_BORROWED'))
           BEGIN ${abort("debt rule violated")}; END""",
        // The financial definition of a debt never changes after creation.
        """CREATE TRIGGER IF NOT EXISTS debt_immutable BEFORE UPDATE OF
             direction, origination_type, original_amount_minor, currency, pre_existing, origination_movement_id ON debt
           BEGIN ${abort("debt definition is immutable")}; END""",
        // INV-12: the cache must match the live settlements and the status must follow it.
        """CREATE TRIGGER IF NOT EXISTS debt_cache_consistent BEFORE UPDATE OF remaining_cached_minor, status_cached ON debt
           WHEN NEW.remaining_cached_minor <> NEW.original_amount_minor - (SELECT COALESCE(SUM(amount_minor), 0)
                  FROM debt_settlement WHERE debt_id = NEW.id AND reversed_at IS NULL)
             OR (NEW.status_cached <> 'CLOSED_MANUALLY' AND NEW.status_cached <> CASE
                  WHEN NEW.remaining_cached_minor = 0 THEN 'CLOSED'
                  WHEN NEW.remaining_cached_minor = NEW.original_amount_minor THEN 'ACTIVE'
                  ELSE 'PARTIALLY_PAID' END)
           BEGIN ${abort("debt remaining/status does not match its settlements (INV-12)")}; END""",
        "CREATE TRIGGER IF NOT EXISTS debt_no_delete_settled BEFORE DELETE ON debt " +
            "WHEN EXISTS (SELECT 1 FROM debt_settlement WHERE debt_id = OLD.id) OR OLD.origination_movement_id IS NOT NULL " +
            "BEGIN ${abort("debt with money history cannot be deleted")}; END",
        // INV-11 (≤ original), INV-19 (≤ movement amount), one live application per (debt, movement), positive.
        """CREATE TRIGGER IF NOT EXISTS debt_settlement_rules BEFORE INSERT ON debt_settlement
           WHEN NEW.amount_minor <= 0 OR NEW.reversed_at IS NOT NULL
             OR EXISTS (SELECT 1 FROM debt_settlement WHERE debt_id = NEW.debt_id AND movement_id = NEW.movement_id AND reversed_at IS NULL)
             OR (SELECT COALESCE(SUM(amount_minor), 0) FROM debt_settlement WHERE debt_id = NEW.debt_id AND reversed_at IS NULL)
                  + NEW.amount_minor > (SELECT original_amount_minor FROM debt WHERE id = NEW.debt_id)
             OR (SELECT COALESCE(SUM(amount_minor), 0) FROM debt_settlement WHERE movement_id = NEW.movement_id AND reversed_at IS NULL)
                  + NEW.amount_minor > (SELECT amount_minor FROM money_movement WHERE id = NEW.movement_id)
             OR (SELECT currency FROM money_movement WHERE id = NEW.movement_id) IS NOT (SELECT currency FROM debt WHERE id = NEW.debt_id)
           BEGIN ${abort("debt_settlement rule violated (INV-11/17/19)")}; END""",
        """CREATE TRIGGER IF NOT EXISTS debt_settlement_immutable BEFORE UPDATE OF
             id, debt_id, movement_id, amount_minor, created_at, operation_key ON debt_settlement
           BEGIN ${abort("debt_settlement is immutable")}; END""",
        """CREATE TRIGGER IF NOT EXISTS debt_settlement_reverse_once BEFORE UPDATE OF reversed_at ON debt_settlement
           WHEN OLD.reversed_at IS NOT NULL OR NEW.reversed_at IS NULL
           BEGIN ${abort("debt_settlement can be reversed only once")}; END""",
        "CREATE TRIGGER IF NOT EXISTS debt_settlement_no_delete BEFORE DELETE ON debt_settlement BEGIN ${abort("debt_settlement is append-only")}; END",
    )

    private val checkStatements: List<String> = buildList {
        // INV-14: NULL checks are explicit because SQL three-valued logic must not bypass validation.
        val invalid = """NEW.direction <> 'OUTGOING' OR NEW.status NOT IN ('DRAFT','UPCOMING','POSTPONED','PAID','CANCELLED','RETURNED')
            OR NEW.processing_state NOT IN ('NONE','NEEDS_CLASSIFICATION','NEEDS_REPAIR') OR NEW.due_revision < 0
            OR (NEW.status <> 'DRAFT' AND (
                NEW.amount_minor IS NULL OR typeof(NEW.amount_minor) <> 'integer' OR NEW.amount_minor <= 0 OR NEW.currency IS NULL
                OR NEW.due_date IS NULL OR date(NEW.due_date) IS NULL OR date(NEW.due_date) <> NEW.due_date
                OR (NEW.check_number IS NOT NULL AND trim(NEW.check_number) = '') OR NEW.confirmed_at IS NULL
                OR NEW.purpose IS NULL OR NEW.classification IS NULL
                OR NOT ((NEW.purpose = 'OTHER_PAYMENT' AND NEW.classification = 'OTHER_OUTFLOW')
                    OR (NEW.purpose = 'EXPENSE' AND NEW.classification = 'EXPENSE')
                    OR (NEW.purpose = 'LOAN_PRINCIPAL_REPAYMENT' AND NEW.classification = 'PRINCIPAL_OUT'))
                OR (NEW.classification = 'EXPENSE' AND (NEW.category_id IS NULL OR NOT EXISTS
                    (SELECT 1 FROM category WHERE id = NEW.category_id AND kind = 'EXPENSE' AND archived_at IS NULL)))
                OR (NEW.classification <> 'EXPENSE' AND NEW.category_id IS NOT NULL)))"""
        for (event in listOf("INSERT", "UPDATE")) {
            // Existing malformed imports may be marked for repair. Draft activation and PAID remain strict.
            val rule = if (event == "INSERT") invalid else invalid
                .replace("NEW.status <> 'DRAFT' AND (", "NEW.status <> 'DRAFT' AND (OLD.status = 'DRAFT' OR NEW.status = 'PAID' OR NEW.processing_state = 'NONE') AND (")
                .replace("archived_at IS NULL", "(archived_at IS NULL OR OLD.status = 'PAID')")
            add("""CREATE TRIGGER IF NOT EXISTS check_fields_${event.lowercase()} BEFORE $event ON check_instrument
                WHEN $rule BEGIN ${abort("check confirmation invalid (INV-14)")}; END""")
        }
        add("""CREATE TRIGGER IF NOT EXISTS check_insert_state BEFORE INSERT ON check_instrument
            WHEN NEW.status <> 'DRAFT' BEGIN ${abort("check starts as draft")}; END""")
        add("""CREATE TRIGGER IF NOT EXISTS check_paid_consistent BEFORE UPDATE OF status ON check_instrument
            WHEN (NEW.status = 'PAID') <> EXISTS (SELECT 1 FROM check_settlement WHERE check_id = NEW.id AND reversed_at IS NULL)
            BEGIN ${abort("check status does not match settlement")}; END""")
        add("""CREATE TRIGGER IF NOT EXISTS check_paid_fields_immutable BEFORE UPDATE OF amount_minor, currency, check_number,
            purpose, classification, category_id ON check_instrument WHEN OLD.status = 'PAID' AND (
                NEW.amount_minor IS NOT OLD.amount_minor OR NEW.currency IS NOT OLD.currency OR NEW.check_number IS NOT OLD.check_number
                OR NEW.purpose IS NOT OLD.purpose OR NEW.classification IS NOT OLD.classification OR NEW.category_id IS NOT OLD.category_id)
            BEGIN ${abort("paid check fields immutable")}; END""")
        add("""CREATE TRIGGER IF NOT EXISTS check_settlement_rules BEFORE INSERT ON check_settlement
            WHEN NEW.reversed_at IS NOT NULL OR EXISTS (SELECT 1 FROM check_settlement WHERE check_id = NEW.check_id AND reversed_at IS NULL)
            OR NOT EXISTS (SELECT 1 FROM check_instrument c JOIN money_movement m ON m.id = NEW.movement_id
                WHERE c.id = NEW.check_id AND c.status IN ('UPCOMING','POSTPONED') AND c.confirmed_at IS NOT NULL
                AND c.amount_minor = NEW.amount_minor AND c.amount_minor = m.amount_minor AND c.currency = m.currency
                AND c.due_revision = NEW.due_revision AND m.direction = 'OUT' AND m.source_type = 'CHECK_PAYMENT'
                AND m.classification = c.classification AND m.category_id IS c.category_id)
            OR EXISTS (SELECT 1 FROM movement_reversal WHERE movement_id = NEW.movement_id)
            OR EXISTS (SELECT 1 FROM obligation_settlement WHERE movement_id = NEW.movement_id)
            BEGIN ${abort("invalid check settlement (INV-15/16)")}; END""")
        add("""CREATE TRIGGER IF NOT EXISTS obligation_check_exclusive BEFORE INSERT ON obligation_settlement
            WHEN EXISTS (SELECT 1 FROM check_settlement WHERE movement_id = NEW.movement_id)
            BEGIN ${abort("movement has one settlement source")}; END""")
        add("""CREATE TRIGGER IF NOT EXISTS check_settlement_immutable BEFORE UPDATE OF id, check_id, movement_id, amount_minor,
            due_revision, created_at, operation_key ON check_settlement BEGIN ${abort("check settlement immutable")}; END""")
        add("""CREATE TRIGGER IF NOT EXISTS check_settlement_reverse_once BEFORE UPDATE OF reversed_at ON check_settlement
            WHEN OLD.reversed_at IS NOT NULL OR NEW.reversed_at IS NULL BEGIN ${abort("check settlement reversed once")}; END""")
        add("CREATE TRIGGER IF NOT EXISTS check_settlement_no_delete BEFORE DELETE ON check_settlement BEGIN ${abort("check settlement append-only")}; END")
        add("""CREATE TRIGGER IF NOT EXISTS check_ocr_draft BEFORE INSERT ON check_ocr_suggestion
            WHEN NOT EXISTS (SELECT 1 FROM check_instrument WHERE id = NEW.check_id AND status = 'DRAFT')
              OR NEW.field NOT IN ('AMOUNT','DUE_DATE','CURRENCY','CHECK_NUMBER','BANK_NAME') OR NEW.confidence < 0 OR NEW.confidence > 1
            BEGIN ${abort("OCR suggestions belong to drafts")}; END""")
        add("""CREATE TRIGGER IF NOT EXISTS check_link_rules BEFORE INSERT ON debt_check_link
            WHEN NEW.removed_at IS NOT NULL OR NEW.link_type NOT IN ('CONTEXT','COVERS')
              OR EXISTS (SELECT 1 FROM debt_check_link WHERE debt_id = NEW.debt_id AND check_id = NEW.check_id AND removed_at IS NULL)
              OR (NEW.link_type = 'CONTEXT' AND NEW.overlap_amount_minor IS NOT NULL)
              OR (NEW.link_type = 'COVERS' AND (NEW.overlap_amount_minor IS NULL OR NEW.overlap_amount_minor <= 0))
              OR NOT EXISTS (SELECT 1 FROM debt d JOIN check_instrument c ON c.id = NEW.check_id
                WHERE d.id = NEW.debt_id AND (NEW.link_type = 'CONTEXT' OR
                    (d.currency = c.currency AND c.status IN ('UPCOMING','POSTPONED') AND NEW.overlap_amount_minor <= c.amount_minor
                     AND NEW.overlap_amount_minor <= d.remaining_cached_minor)))
            BEGIN ${abort("invalid check debt link (INV-20)")}; END""")
        add("""CREATE TRIGGER IF NOT EXISTS check_link_immutable BEFORE UPDATE OF id, debt_id, check_id, link_type,
            overlap_amount_minor, created_at, operation_key ON debt_check_link BEGIN ${abort("check link immutable")}; END""")
        add("""CREATE TRIGGER IF NOT EXISTS check_link_remove_once BEFORE UPDATE OF removed_at ON debt_check_link
            WHEN OLD.removed_at IS NOT NULL OR NEW.removed_at IS NULL BEGIN ${abort("check link removed once")}; END""")
        add("CREATE TRIGGER IF NOT EXISTS check_link_no_delete BEFORE DELETE ON debt_check_link BEGIN ${abort("check link history retained")}; END")
    }

    fun apply(db: SupportSQLiteDatabase) {
        val ownsTransaction = !db.inTransaction()
        if (ownsTransaction) db.beginTransaction()
        try {
            applyInsideTransaction(db)
            if (ownsTransaction) db.setTransactionSuccessful()
        } finally { if (ownsTransaction) db.endTransaction() }
    }

    private fun applyInsideTransaction(db: SupportSQLiteDatabase) {
        // Pre-release v1: replace changed guards atomically on already-created databases.
        db.execSQL("DROP TRIGGER IF EXISTS check_fields_insert")
        db.execSQL("DROP TRIGGER IF EXISTS check_fields_update")
        db.execSQL("DROP TRIGGER IF EXISTS check_paid_fields_immutable")
        db.execSQL("CREATE TRIGGER IF NOT EXISTS document_protected_delete BEFORE UPDATE OF deleted_at ON document " +
            "WHEN NEW.deleted_at IS NOT NULL AND EXISTS (SELECT 1 FROM check_instrument WHERE image_document_id=NEW.id AND status IN ('UPCOMING','POSTPONED')) " +
            "BEGIN ${abort("active check image cannot be deleted")}; END")
        // A deleted copy cannot acquire new owners while recoverable file cleanup runs (08 §5).
        for (table in listOf("movement_document", "obligation_document", "debt_document", "check_document")) {
            db.execSQL("CREATE TRIGGER IF NOT EXISTS ${table}_live_document BEFORE INSERT ON $table " +
                "WHEN EXISTS (SELECT 1 FROM document WHERE id = NEW.document_id AND deleted_at IS NOT NULL) " +
                "BEGIN ${abort("deleted document cannot be linked")}; END")
        }
        for (event in listOf("INSERT", "UPDATE OF image_document_id")) {
            val suffix = if (event == "INSERT") "insert" else "update"
            db.execSQL("CREATE TRIGGER IF NOT EXISTS check_live_image_$suffix BEFORE $event ON check_instrument " +
                "WHEN EXISTS (SELECT 1 FROM document WHERE id = NEW.image_document_id AND deleted_at IS NOT NULL) " +
                "BEGIN ${abort("deleted image cannot be linked")}; END")
        }
        statements.forEach(db::execSQL)
        checkStatements.forEach(db::execSQL)
    }
}
