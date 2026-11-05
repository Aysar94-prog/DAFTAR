package app.daftar.navigation

/**
 * Destinations that may be requested from outside the app (launcher shortcut, notification).
 * The incoming Intent is untrusted (06 T-10): only the whitelisted [intentValue]s are accepted and
 * every other extra is ignored. The pending destination is consumed once, after unlock (M01-P02).
 */
enum class PendingDestination(val intentValue: String) {
    ADD_EXPENSE("add_expense"), CHECK_DETAIL("check_detail");

    companion object {
        const val EXTRA_CHECK_ID = "check_id"
        const val EXTRA_DESTINATION = "destination"

        fun fromIntentValue(value: String?): PendingDestination? =
            entries.firstOrNull { it.intentValue == value?.trim() }
    }
}
