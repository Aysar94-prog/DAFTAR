package app.daftar.data.db

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Daftar's encrypted database (ADR-008: Room 2.8 over SQLCipher). Schema version 1 may still
 * change until the first public release; after that every change needs a tested migration and
 * `fallbackToDestructiveMigration` is never used (NFR-07).
 */
@Database(
    entities = [
        OperationLogEntity::class, AuditEventEntity::class, DocumentEntity::class, ImportJobEntity::class,
        UserCurrencyEntity::class, OpeningBalanceEntity::class, OpeningBalanceHistoryEntity::class,
        CategoryEntity::class, CategoryMonthlyBudgetEntity::class, MoneyMovementEntity::class, MovementReversalEntity::class,
        MovementClassificationChangeEntity::class, ProvenanceChangeEntity::class, MovementDocumentEntity::class,
        ObligationSeriesEntity::class, ObligationEntity::class, ObligationSettlementEntity::class,
        ObligationDocumentEntity::class, DueDateChangeEntity::class, ReminderLogEntity::class,
        DebtEntity::class, DebtSettlementEntity::class, DebtDocumentEntity::class,
        CheckAutoPayNoticeEntity::class, CheckEntity::class, CheckSettlementEntity::class, CheckOcrSuggestionEntity::class, CheckDocumentEntity::class, DebtCheckLinkEntity::class,
    ],
    version = 3,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun operationLogDao(): OperationLogDao
    abstract fun auditEventDao(): AuditEventDao
    abstract fun documentDao(): DocumentDao
    abstract fun importJobDao(): ImportJobDao
    abstract fun currencyDao(): CurrencyDao
    abstract fun openingBalanceDao(): OpeningBalanceDao
    abstract fun categoryDao(): CategoryDao
    abstract fun categoryMonthlyBudgetDao(): CategoryMonthlyBudgetDao
    abstract fun movementDao(): MovementDao
    abstract fun obligationDao(): ObligationDao
    abstract fun reminderLogDao(): ReminderLogDao
    abstract fun debtDao(): DebtDao
    abstract fun checkAutoPayNoticeDao(): CheckAutoPayNoticeDao
    abstract fun checkDao(): CheckDao

    /** Applies [Triggers] and seeds default categories on create and on every open (idempotent). */
    object SchemaCallback : Callback() {
        override fun onCreate(db: SupportSQLiteDatabase) {
            Triggers.apply(db)
            DefaultCategories.seed(db)
        }

        override fun onOpen(db: SupportSQLiteDatabase) {
            db.execSQL("PRAGMA foreign_keys = ON")
            Triggers.apply(db)
            DefaultCategories.seed(db)
        }
    }

    companion object {
        const val FILE_NAME = "daftar.db"
        val MIGRATION_1_2 = object : androidx.room.migration.Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""CREATE TABLE IF NOT EXISTS check_auto_pay_notice (id TEXT NOT NULL PRIMARY KEY,
                    check_id TEXT NOT NULL, due_revision INTEGER NOT NULL, posted_at INTEGER NOT NULL,
                    FOREIGN KEY(check_id) REFERENCES check_instrument(id) ON UPDATE NO ACTION ON DELETE RESTRICT)""")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_check_auto_pay_notice_check_id_due_revision ON check_auto_pay_notice(check_id,due_revision)")
            }
        }

        val MIGRATION_2_3 = object : androidx.room.migration.Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""CREATE TABLE IF NOT EXISTS category_monthly_budget (
                    category_id TEXT NOT NULL,
                    currency TEXT NOT NULL,
                    effective_month TEXT NOT NULL,
                    amount_minor INTEGER NOT NULL,
                    apply_forward INTEGER NOT NULL,
                    updated_at INTEGER NOT NULL,
                    PRIMARY KEY(category_id, currency, effective_month),
                    FOREIGN KEY(category_id) REFERENCES category(id) ON UPDATE NO ACTION ON DELETE CASCADE,
                    FOREIGN KEY(currency) REFERENCES user_currency(code) ON UPDATE NO ACTION ON DELETE RESTRICT
                )""")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_category_monthly_budget_currency ON category_monthly_budget(currency)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_category_monthly_budget_effective_month ON category_monthly_budget(effective_month)")
            }
        }
    }
}
