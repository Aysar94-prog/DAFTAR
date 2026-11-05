package app.daftar.data.db

import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Default categories (FR-CAT-01). Names are resource keys so they can be translated; ids are
 * stable so seed data never duplicates. "Other" for each kind is protected (FR-CAT-04).
 */
object DefaultCategories {

    data class Seed(val id: String, val kind: String, val resKey: String, val icon: String, val color: String, val isOther: Boolean = false)

    val all: List<Seed> = listOf(
        Seed("sys.income.salary", "INCOME", "cat_salary", "salary", "#1B6B3A"),
        Seed("sys.income.freelance", "INCOME", "cat_freelance", "work", "#2E7D32"),
        Seed("sys.income.sales", "INCOME", "cat_sales", "store", "#388E3C"),
        Seed("sys.income.gifts", "INCOME", "cat_gifts", "gift", "#43A047"),
        Seed("sys.income.other", "INCOME", "cat_other_income", "more", "#607D8B", isOther = true),
        Seed("sys.expense.food", "EXPENSE", "cat_food", "food", "#B3261E"),
        Seed("sys.expense.fuel", "EXPENSE", "cat_fuel", "fuel", "#C62828"),
        Seed("sys.expense.transport", "EXPENSE", "cat_transport", "bus", "#AD1457"),
        Seed("sys.expense.rent", "EXPENSE", "cat_rent", "home", "#6A1B9A"),
        Seed("sys.expense.bills", "EXPENSE", "cat_bills", "bill", "#4527A0"),
        Seed("sys.expense.health", "EXPENSE", "cat_health", "health", "#283593"),
        Seed("sys.expense.education", "EXPENSE", "cat_education", "school", "#1565C0"),
        Seed("sys.expense.shopping", "EXPENSE", "cat_shopping", "cart", "#00838F"),
        Seed("sys.expense.entertainment", "EXPENSE", "cat_entertainment", "fun", "#00695C"),
        Seed("sys.expense.fees", "EXPENSE", "cat_fees", "fees", "#8A5100"),
        Seed("sys.expense.other", "EXPENSE", "cat_other_expense", "more", "#607D8B", isOther = true),
    )

    /** Idempotent seed, safe to run on create and on every open. */
    fun seed(db: SupportSQLiteDatabase) {
        all.forEachIndexed { index, s ->
            db.execSQL(
                """INSERT OR IGNORE INTO category (id, kind, name_res_key, custom_name, icon, color, is_system_other,
                   archived_at, merged_into_id, sort_order) VALUES (?, ?, ?, NULL, ?, ?, ?, NULL, NULL, ?)""",
                arrayOf<Any>(s.id, s.kind, s.resKey, s.icon, s.color, if (s.isOther) 1 else 0, index),
            )
        }
    }
}
