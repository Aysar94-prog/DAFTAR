package app.daftar.ui

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import app.daftar.R
import app.daftar.data.db.CategoryEntity
import app.daftar.domain.movement.Classification

/** Resource keys of the default categories (seeded by DefaultCategories) to Arabic strings. */
@StringRes
fun categoryNameRes(resKey: String?): Int? = when (resKey) {
    "cat_salary" -> R.string.cat_salary
    "cat_freelance" -> R.string.cat_freelance
    "cat_sales" -> R.string.cat_sales
    "cat_gifts" -> R.string.cat_gifts
    "cat_other_income" -> R.string.cat_other_income
    "cat_food" -> R.string.cat_food
    "cat_fuel" -> R.string.cat_fuel
    "cat_transport" -> R.string.cat_transport
    "cat_rent" -> R.string.cat_rent
    "cat_bills" -> R.string.cat_bills
    "cat_health" -> R.string.cat_health
    "cat_education" -> R.string.cat_education
    "cat_shopping" -> R.string.cat_shopping
    "cat_entertainment" -> R.string.cat_entertainment
    "cat_fees" -> R.string.cat_fees
    "cat_other_expense" -> R.string.cat_other_expense
    else -> null
}

/** A user-renamed category shows its custom name; otherwise the translated default. */
@Composable
fun categoryName(category: CategoryEntity, decorated: Boolean = true): String {
    val name = category.customName ?: categoryNameRes(category.nameResKey)?.let { stringResource(it) } ?: category.id
    val emoji = if (decorated && category.kind == "EXPENSE") when (category.icon) {
        in app.daftar.data.ops.CategoryOps.EXPENSE_ICONS -> category.icon
        "food" -> "🍽️"
        "fuel" -> "⛽"
        "bus" -> "🚗"
        "home" -> "🏠"
        "bill" -> "💡"
        "health" -> "💊"
        "school" -> "📚"
        "cart" -> "🛍️"
        "fun" -> "🎬"
        "fees" -> "🏦"
        else -> "🧾"
    } else ""
    return if (emoji.isEmpty()) name else "$emoji  $name"
}

/** 05 §3 labels: principal is never called income or expense. */
@StringRes
fun classificationLabel(c: Classification): Int = when (c) {
    Classification.INCOME -> R.string.class_income
    Classification.PRINCIPAL_IN -> R.string.class_principal_in
    Classification.EXPENSE -> R.string.class_expense
    Classification.PRINCIPAL_OUT -> R.string.class_principal_out
    Classification.OTHER_OUTFLOW -> R.string.class_other_outflow
}

/** Obligation type stored as text (BILL / INSTALLMENT). */
@StringRes
fun obligationTypeLabel(type: String): Int =
    if (type == "INSTALLMENT") R.string.obligation_type_installment else R.string.obligation_type_bill

/** Obligation status stored as text. */
@StringRes
fun obligationStatusLabel(status: String): Int = when (status) {
    "POSTPONED" -> R.string.obligation_status_postponed
    "PAID" -> R.string.obligation_status_paid
    "CANCELLED" -> R.string.obligation_status_cancelled
    else -> R.string.obligation_status_pending
}
