package app.daftar.navigation

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import app.daftar.R

/**
 * The five bottom-bar tabs, in reading order (rightmost first in RTL) — 05 §4.
 * Icons are temporary platform drawables (non-directional); the final icon set comes with the
 * screen designs, and any directional icon must be autoMirrored.
 */
enum class TopLevelDestination(@StringRes val labelRes: Int, @DrawableRes val iconRes: Int) {
    HOME(R.string.tab_home, android.R.drawable.ic_menu_today),
    TRANSACTIONS(R.string.tab_transactions, android.R.drawable.ic_menu_recent_history),
    UPCOMING(R.string.tab_upcoming, android.R.drawable.ic_menu_agenda),
    DEBTS(R.string.tab_debts, android.R.drawable.ic_menu_sort_by_size),
    DOCUMENTS(R.string.tab_documents, android.R.drawable.ic_menu_gallery),
}
