package app.daftar.navigation

import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CompareArrows
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Receipt
import androidx.compose.ui.graphics.vector.ImageVector
import app.daftar.R

/**
 * The five bottom-bar tabs, in reading order (rightmost first in RTL) — 05 §4.
 * Material icons; any directional icon must be autoMirrored.
 */
enum class TopLevelDestination(@StringRes val labelRes: Int, val icon: ImageVector) {
    HOME(R.string.tab_home, Icons.Filled.Home),
    TRANSACTIONS(R.string.tab_transactions, Icons.Filled.Receipt),
    UPCOMING(R.string.tab_upcoming, Icons.Filled.DateRange),
    DEBTS(R.string.tab_debts, Icons.Filled.CompareArrows),
    DOCUMENTS(R.string.tab_documents, Icons.Filled.Description),
}
