package app.daftar.data.backup

import android.database.sqlite.SQLiteException
import androidx.sqlite.db.SupportSQLiteDatabase
import app.daftar.domain.metrics.FlowTotals
import app.daftar.domain.money.Currency
import app.daftar.domain.money.Money
import java.time.LocalDate
import java.time.ZoneId

/** Snapshot checks, never repairs or reconciles money. Historical transition properties (INV-10,
 * 13,20,26) remain covered by domain/read-side tests; INV-25 applies AFTER due reconciliation.
 * In particular an overdue active check is valid in an old backup and must not be paid here.
 */
class RestoreFinancialValidator(
    private val db: SupportSQLiteDatabase,
    private val today: LocalDate,
    private val isCancelled: () -> Boolean = { false },
) {
    data class CurrencySummary(val totals: FlowTotals, val recordedBalance: Money)
    data class Summary(val currencies: Map<Currency, CurrencySummary>)

    fun validate(manifest: BackupManifest): Summary {
        val ownsTransaction = !db.inTransaction()
        if (ownsTransaction) db.beginTransactionNonExclusive()
        try {
            structuralChecks(manifest)
            movementChecks()
            debtChecks()
            obligationChecks()
            checkChecks()
            documentChecks(manifest)
            val result = summarize()
            cancelled()
            if (ownsTransaction) db.setTransactionSuccessful()
            return result
        } catch (failure: SQLiteException) {
            throw RestoreValidationException(failure)
        } catch (failure: ArithmeticException) {
            throw RestoreValidationException(failure)
        } catch (failure: IllegalArgumentException) {
            // No imported values/identifiers are exposed in validation errors.
            throw RestoreValidationException(failure)
        } catch (failure: java.time.DateTimeException) {
            throw RestoreValidationException(failure)
        } finally { if (ownsTransaction) db.endTransaction() }
    }

    private fun cancelled() { if (isCancelled()) throw BackupCancelledException() }
    private fun rejectRows(sql: String, args: Array<out Any?> = emptyArray()) {
        cancelled()
        db.query(sql, args).use { if (it.moveToFirst()) throw RestoreValidationException() }
    }

    private fun structuralChecks(manifest: BackupManifest) {
        rejectRows("PRAGMA foreign_key_check") // INV-21/29, including historical relationships
        db.query("PRAGMA quick_check").use { cursor ->
            if (!cursor.moveToFirst() || cursor.getString(0) != "ok" || cursor.moveToNext()) throw RestoreValidationException()
        }
        val defaults = db.query("SELECT code FROM user_currency WHERE is_default=1").use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }
        }
        val currencyCount = db.query("SELECT COUNT(*) FROM user_currency").use { it.moveToFirst(); it.getInt(0) }
        if (defaults.size != (if (currencyCount == 0) 0 else 1) || defaults.firstOrNull() != manifest.defaultCurrency) {
            throw RestoreValidationException()
        }
        rejectRows("SELECT 1 FROM user_currency WHERE is_default NOT IN (0,1)")
        db.query("SELECT code FROM user_currency").use { while (it.moveToNext()) currency(it.getString(0)) }
        val lastOpening = db.query("SELECT MAX(effective_date) FROM opening_balance").use { it.moveToFirst(); it.getString(0) }
        if (lastOpening != manifest.lastOpeningBalanceDate) throw RestoreValidationException()
        rejectRows("SELECT 1 FROM category WHERE kind NOT IN ('INCOME','EXPENSE') OR is_system_other NOT IN (0,1)")
        rejectRows("SELECT 1 FROM category c JOIN category t ON t.id=c.merged_into_id WHERE c.kind<>t.kind OR c.id=t.id")
        // All persisted date-only columns use the same canonical LocalDate representation.
        for (table in ExportSchema.TABLES) {
            for (column in ExportSchema.shapeOf(table).columns.filter { it.endsWith("_date") && it != "created_at" }) {
                cancelled()
                val repairFilter = if (table == "check_instrument") " AND (status='PAID' OR processing_state='NONE')" else ""
                db.query("SELECT \"$column\" FROM \"$table\" WHERE \"$column\" IS NOT NULL$repairFilter").use { cursor ->
                    while (cursor.moveToNext()) { cancelled(); canonicalDate(cursor.getString(0)) }
                }
            }
        }
    }

    private fun movementChecks() {
        // INV-01/02/24: existing rows bypassed insertion triggers during historical loading.
        rejectRows("""SELECT 1 FROM money_movement m LEFT JOIN category c ON c.id=m.category_id WHERE
            m.direction NOT IN ('IN','OUT') OR m.classification NOT IN ('INCOME','PRINCIPAL_IN','EXPENSE','PRINCIPAL_OUT','OTHER_OUTFLOW')
            OR (m.classification IN ('INCOME','PRINCIPAL_IN') AND m.direction<>'IN')
            OR (m.classification IN ('EXPENSE','PRINCIPAL_OUT','OTHER_OUTFLOW') AND m.direction<>'OUT')
            OR (m.classification IN ('INCOME','EXPENSE') AND (m.category_id IS NULL OR c.kind IS NOT m.classification))
            OR (m.classification NOT IN ('INCOME','EXPENSE') AND m.category_id IS NOT NULL)
            OR m.source_type NOT IN ('MANUAL','CHECK_PAYMENT','OBLIGATION_PAYMENT','DEBT_ORIGINATION','DEBT_SETTLEMENT')
            OR m.provenance NOT IN ('USER','AUTO_ASSUMED','USER_CONFIRMED')
            OR (m.provenance<>'USER' AND m.source_type<>'CHECK_PAYMENT') OR m.version<1""")
        db.query("SELECT amount_minor,currency,effective_date,source_type,created_zone FROM money_movement").use { cursor ->
            while (cursor.moveToNext()) {
                cancelled(); amount(cursor.getLong(0), cursor.getString(1))
                val date = canonicalDate(cursor.getString(2))
                if (cursor.getString(3) == "MANUAL" && date > today) throw RestoreValidationException()
                ZoneId.of(cursor.getString(4))
            }
        }
        // INV-04/05/27 uniqueness is also enforced by Room's indexes; test historical semantics.
        rejectRows("SELECT 1 FROM money_movement m WHERE m.supersedes_id=m.id OR (m.supersedes_id IS NOT NULL AND NOT EXISTS (SELECT 1 FROM movement_reversal r WHERE r.movement_id=m.supersedes_id))")
        rejectRows("SELECT 1 FROM movement_reversal GROUP BY movement_id HAVING COUNT(*)>1")
        rejectRows("SELECT 1 FROM reminder_log GROUP BY target_type,target_id,due_revision,offset_days HAVING COUNT(*)>1")
        rejectRows("SELECT 1 FROM check_auto_pay_notice GROUP BY check_id,due_revision HAVING COUNT(*)>1")
        for (table in listOf("money_movement", "movement_reversal", "movement_classification_change", "obligation_settlement", "debt_settlement", "check_settlement", "debt_check_link")) {
            rejectRows("SELECT 1 FROM $table GROUP BY operation_key HAVING COUNT(*)>1")
        }
    }

    private fun debtChecks() {
        rejectRows("""SELECT 1 FROM debt d WHERE trim(counterparty_name)='' OR pre_existing NOT IN (0,1) OR version<1
            OR NOT ((origination_type IN ('CASH_LENT','CREDIT_SALE') AND direction='RECEIVABLE')
                OR (origination_type IN ('CASH_BORROWED','CREDIT_PURCHASE') AND direction='PAYABLE'))
            OR (origination_type IN ('CREDIT_SALE','CREDIT_PURCHASE') AND (pre_existing=1 OR origination_movement_id IS NOT NULL))
            OR (pre_existing=1 AND origination_movement_id IS NOT NULL)
            OR (origination_type IN ('CASH_LENT','CASH_BORROWED') AND pre_existing=0 AND origination_movement_id IS NULL)
            OR status_cached NOT IN ('ACTIVE','PARTIALLY_PAID','CLOSED','CLOSED_MANUALLY')
            OR (status_cached='CLOSED_MANUALLY' AND (manual_close_reason IS NULL OR trim(manual_close_reason)=''))""")
        db.query("SELECT original_amount_minor,currency FROM debt").use { while (it.moveToNext()) { cancelled(); amount(it.getLong(0), it.getString(1)) } }
        rejectRows("""SELECT 1 FROM debt d LEFT JOIN category c ON c.id=d.category_id WHERE
            (d.origination_type IN ('CASH_LENT','CASH_BORROWED') AND d.category_id IS NOT NULL)
            OR (d.origination_type='CREDIT_SALE' AND c.kind IS NOT 'INCOME')
            OR (d.origination_type='CREDIT_PURCHASE' AND c.kind IS NOT 'EXPENSE')""")
        rejectRows("""SELECT 1 FROM debt d JOIN money_movement m ON m.id=d.origination_movement_id WHERE
            d.currency<>m.currency OR d.original_amount_minor<>m.amount_minor OR m.source_type<>'DEBT_ORIGINATION'
            OR (d.origination_type='CASH_LENT' AND m.classification<>'PRINCIPAL_OUT')
            OR (d.origination_type='CASH_BORROWED' AND m.classification<>'PRINCIPAL_IN')
            OR EXISTS (SELECT 1 FROM movement_reversal r WHERE r.movement_id=m.id)""")
        // INV-11/12: cached remaining/status derives ONLY from live settlements, never check links.
        rejectRows("""SELECT 1 FROM debt d WHERE remaining_cached_minor<0 OR remaining_cached_minor>original_amount_minor
            OR remaining_cached_minor<>original_amount_minor-(SELECT COALESCE(SUM(s.amount_minor),0) FROM debt_settlement s WHERE s.debt_id=d.id AND s.reversed_at IS NULL)
            OR (status_cached<>'CLOSED_MANUALLY' AND status_cached<>CASE WHEN remaining_cached_minor=0 THEN 'CLOSED'
                WHEN remaining_cached_minor=original_amount_minor THEN 'ACTIVE' ELSE 'PARTIALLY_PAID' END)""")
        rejectRows("SELECT 1 FROM debt_settlement WHERE amount_minor<=0 OR typeof(amount_minor)<>'integer'")
        rejectRows("""SELECT 1 FROM debt_settlement s JOIN debt d ON d.id=s.debt_id JOIN money_movement m ON m.id=s.movement_id
            WHERE d.currency<>m.currency OR s.amount_minor>m.amount_minor""")
        // INV-17/18/23: reversed applications remain audit history; live ones must match current money.
        rejectRows("""SELECT 1 FROM debt_settlement s JOIN debt d ON d.id=s.debt_id JOIN money_movement m ON m.id=s.movement_id
            WHERE s.reversed_at IS NULL AND (d.currency<>m.currency
            OR (d.direction='RECEIVABLE' AND m.direction<>'IN') OR (d.direction='PAYABLE' AND m.direction<>'OUT')
            OR m.classification<>CASE d.origination_type WHEN 'CASH_LENT' THEN 'PRINCIPAL_IN' WHEN 'CASH_BORROWED' THEN 'PRINCIPAL_OUT'
                WHEN 'CREDIT_SALE' THEN 'INCOME' ELSE 'EXPENSE' END
            OR EXISTS (SELECT 1 FROM movement_reversal r WHERE r.movement_id=m.id)
            OR EXISTS (SELECT 1 FROM debt x WHERE x.origination_movement_id=m.id)
            OR EXISTS (SELECT 1 FROM obligation_settlement x WHERE x.movement_id=m.id AND x.reversed_at IS NULL))""")
        rejectRows("SELECT 1 FROM debt_settlement WHERE reversed_at IS NULL GROUP BY debt_id,movement_id HAVING COUNT(*)>1")
        rejectRows("""SELECT 1 FROM debt_settlement s JOIN money_movement m ON m.id=s.movement_id WHERE s.reversed_at IS NULL
            GROUP BY s.movement_id HAVING SUM(s.amount_minor)>MAX(m.amount_minor)""") // INV-19
    }

    private fun obligationChecks() {
        rejectRows("SELECT 1 FROM obligation WHERE status NOT IN ('PENDING','POSTPONED','PAID','CANCELLED') OR type NOT IN ('BILL','INSTALLMENT') OR due_revision<0 OR version<1")
        for (table in listOf("obligation", "obligation_series")) {
            rejectRows("SELECT 1 FROM $table o LEFT JOIN category c ON c.id=o.category_id WHERE c.kind IS NOT 'EXPENSE'")
        }
        db.query("SELECT expected_amount_minor,currency FROM obligation UNION ALL SELECT amount_minor,currency FROM obligation_series").use {
            while (it.moveToNext()) { cancelled(); amount(it.getLong(0), it.getString(1)) }
        }
        rejectRows("SELECT 1 FROM obligation_series WHERE count<1 OR count>120")
        // INV-22: no assumption that actual settlement equals the original expected amount.
        rejectRows("""SELECT 1 FROM obligation o WHERE (status='PAID')<>(EXISTS
            (SELECT 1 FROM obligation_settlement s WHERE s.obligation_id=o.id AND s.reversed_at IS NULL))""")
        rejectRows("SELECT 1 FROM obligation_settlement WHERE reversed_at IS NULL GROUP BY obligation_id HAVING COUNT(*)<>1")
        rejectRows("""SELECT 1 FROM obligation_settlement s JOIN obligation o ON o.id=s.obligation_id JOIN money_movement m ON m.id=s.movement_id
            WHERE s.amount_minor<=0 OR s.amount_minor<>m.amount_minor OR o.currency<>m.currency OR m.direction<>'OUT'
            OR m.source_type<>'OBLIGATION_PAYMENT' OR (s.reversed_at IS NULL AND (m.classification<>'EXPENSE'
                OR EXISTS (SELECT 1 FROM movement_reversal r WHERE r.movement_id=m.id)))""")
        rejectRows("SELECT 1 FROM obligation_settlement o JOIN check_settlement c ON c.movement_id=o.movement_id")
        rejectRows("SELECT 1 FROM money_movement m WHERE m.source_type='OBLIGATION_PAYMENT' AND NOT EXISTS (SELECT 1 FROM obligation_settlement s WHERE s.movement_id=m.id)")
    }

    private fun checkChecks() {
        rejectRows("""SELECT 1 FROM check_instrument WHERE direction<>'OUTGOING' OR status NOT IN ('DRAFT','UPCOMING','POSTPONED','PAID','CANCELLED','RETURNED')
            OR processing_state NOT IN ('NONE','NEEDS_CLASSIFICATION','NEEDS_REPAIR') OR due_revision<0 OR version<1""")
        // Repair/classification flags deliberately permit legacy malformed active checks (M04-P06).
        rejectRows("""SELECT 1 FROM check_instrument c LEFT JOIN category k ON k.id=c.category_id
            WHERE c.status<>'DRAFT' AND (c.status='PAID' OR c.processing_state='NONE') AND
            (c.amount_minor IS NULL OR typeof(c.amount_minor)<>'integer' OR c.amount_minor<=0 OR c.currency IS NULL
            OR c.due_date IS NULL OR c.confirmed_at IS NULL OR (c.check_number IS NOT NULL AND trim(c.check_number)='')
            OR c.purpose IS NULL OR c.classification IS NULL OR NOT
                ((c.purpose='OTHER_PAYMENT' AND c.classification='OTHER_OUTFLOW') OR (c.purpose='EXPENSE' AND c.classification='EXPENSE')
                OR (c.purpose='LOAN_PRINCIPAL_REPAYMENT' AND c.classification='PRINCIPAL_OUT'))
            OR (c.classification='EXPENSE' AND k.kind IS NOT 'EXPENSE') OR (c.classification<>'EXPENSE' AND c.category_id IS NOT NULL))""")
        db.query("SELECT amount_minor,currency FROM check_instrument WHERE status<>'DRAFT' AND (status='PAID' OR processing_state='NONE')").use {
            while (it.moveToNext()) { cancelled(); amount(it.getLong(0), it.getString(1)) }
        }
        // INV-15/16: one live full payment, with the revision recorded at the time of settlement.
        rejectRows("""SELECT 1 FROM check_instrument c WHERE (status='PAID')<>(EXISTS
            (SELECT 1 FROM check_settlement s WHERE s.check_id=c.id AND s.reversed_at IS NULL))""")
        rejectRows("SELECT 1 FROM check_settlement WHERE reversed_at IS NULL GROUP BY check_id HAVING COUNT(*)>1")
        rejectRows("SELECT 1 FROM check_settlement GROUP BY check_id,due_revision HAVING COUNT(*)>1")
        rejectRows("""SELECT 1 FROM check_settlement s JOIN check_instrument c ON c.id=s.check_id JOIN money_movement m ON m.id=s.movement_id
            WHERE s.amount_minor<=0 OR s.amount_minor<>m.amount_minor OR m.direction<>'OUT' OR m.source_type<>'CHECK_PAYMENT'
            OR (s.reversed_at IS NULL AND (s.amount_minor IS NOT c.amount_minor OR c.currency IS NOT m.currency
                OR c.classification IS NOT m.classification OR c.category_id IS NOT m.category_id OR s.due_revision<>c.due_revision
                OR EXISTS (SELECT 1 FROM movement_reversal r WHERE r.movement_id=m.id)))""")
        rejectRows("SELECT 1 FROM money_movement m WHERE m.source_type='CHECK_PAYMENT' AND NOT EXISTS (SELECT 1 FROM check_settlement s WHERE s.movement_id=m.id)")
        // INV-20: overlap is historical. Current remaining/check amount may have shrunk; display clips it.
        rejectRows("""SELECT 1 FROM debt_check_link l JOIN debt d ON d.id=l.debt_id JOIN check_instrument c ON c.id=l.check_id WHERE
            l.link_type NOT IN ('CONTEXT','COVERS') OR (l.link_type='CONTEXT' AND l.overlap_amount_minor IS NOT NULL)
            OR (l.link_type='COVERS' AND (l.overlap_amount_minor IS NULL OR l.overlap_amount_minor<=0
                OR l.overlap_amount_minor>d.original_amount_minor OR d.currency IS NOT c.currency))""")
        rejectRows("SELECT 1 FROM debt_check_link WHERE removed_at IS NULL GROUP BY debt_id,check_id HAVING COUNT(*)>1")
    }

    private fun documentChecks(manifest: BackupManifest) {
        val attachments = manifest.attachments.associateBy { it.privateFileId }
        val referenced = mutableSetOf<String>()
        db.query("SELECT private_file_id,size_bytes,sha256,deleted_at FROM document").use { cursor ->
            while (cursor.moveToNext()) {
                cancelled()
                val id = cursor.getString(0) ?: throw RestoreValidationException()
                val entry = attachments[id]
                if (entry == null && !cursor.isNull(3)) continue // cleaned tombstones keep their metadata
                if (entry == null || entry.sizeBytes != cursor.getLong(1) || entry.sha256 != cursor.getString(2)) throw RestoreValidationException()
                referenced += id
            }
        }
        if (referenced != attachments.keys) throw RestoreValidationException()
        for (table in listOf("movement_document", "obligation_document", "debt_document", "check_document")) {
            rejectRows("SELECT 1 FROM $table l JOIN document d ON d.id=l.document_id WHERE d.deleted_at IS NOT NULL")
        }
        rejectRows("SELECT 1 FROM check_instrument c JOIN document d ON d.id=c.image_document_id WHERE d.deleted_at IS NOT NULL")
    }

    private fun summarize(): Summary {
        val result = linkedMapOf<Currency, CurrencySummary>()
        db.query("SELECT code FROM user_currency ORDER BY code").use { currencies ->
            while (currencies.moveToNext()) {
                cancelled()
                val currency = currency(currencies.getString(0))
                val sums = LongArray(7)
                db.query("""SELECT m.direction,m.classification,m.amount_minor FROM money_movement m WHERE m.currency=?
                    AND NOT EXISTS (SELECT 1 FROM movement_reversal r WHERE r.movement_id=m.id)""", arrayOf(currency.code)).use { cursor ->
                    while (cursor.moveToNext()) {
                        cancelled()
                        val value = cursor.getLong(2)
                        val direction = if (cursor.getString(0) == "IN") 2 else 6
                        sums[direction] = Math.addExact(sums[direction], value)
                        val index = when (cursor.getString(1)) {
                            "INCOME" -> 0; "PRINCIPAL_IN" -> 1; "EXPENSE" -> 3; "PRINCIPAL_OUT" -> 4; else -> 5
                        }
                        sums[index] = Math.addExact(sums[index], value)
                    }
                }
                if (Math.addExact(sums[0], sums[1]) != sums[2] || Math.addExact(Math.addExact(sums[3], sums[4]), sums[5]) != sums[6]) {
                    throw RestoreValidationException()
                }
                // Independent SQL grouping checks the same read-side aggregate used in LedgerRepository.
                val sqlSums = LongArray(7)
                db.query("""SELECT m.direction,m.classification,SUM(m.amount_minor) FROM money_movement m WHERE m.currency=?
                    AND NOT EXISTS (SELECT 1 FROM movement_reversal r WHERE r.movement_id=m.id) GROUP BY m.direction,m.classification""", arrayOf(currency.code)).use { cursor ->
                    while (cursor.moveToNext()) {
                        val value = cursor.getLong(2)
                        val direction = if (cursor.getString(0) == "IN") 2 else 6
                        sqlSums[direction] = Math.addExact(sqlSums[direction], value)
                        val index = when (cursor.getString(1)) { "INCOME" -> 0; "PRINCIPAL_IN" -> 1; "EXPENSE" -> 3; "PRINCIPAL_OUT" -> 4; else -> 5 }
                        sqlSums[index] = Math.addExact(sqlSums[index], value)
                    }
                }
                if (!sums.contentEquals(sqlSums)) throw RestoreValidationException()
                val opening = db.query("SELECT amount_minor FROM opening_balance WHERE currency=?", arrayOf(currency.code)).use {
                    if (it.moveToFirst()) it.getLong(0) else 0L
                }
                val totals = FlowTotals(currency, Money(sums[0],currency), Money(sums[1],currency), Money(sums[2],currency),
                    Money(sums[3],currency), Money(sums[4],currency), Money(sums[5],currency), Money(sums[6],currency))
                result[currency] = CurrencySummary(totals, Money(Math.addExact(opening, Math.subtractExact(sums[2], sums[6])), currency))
            }
        }
        return Summary(result)
    }

    private fun currency(code: String): Currency = Currency.fromCode(code) ?: throw RestoreValidationException()
    private fun amount(value: Long, code: String) {
        if (value <= 0 || value > Money.maxFor(currency(code))) throw RestoreValidationException()
    }
    private fun canonicalDate(value: String): LocalDate = LocalDate.parse(value).also {
        if (it.toString() != value) throw RestoreValidationException()
    }
}
