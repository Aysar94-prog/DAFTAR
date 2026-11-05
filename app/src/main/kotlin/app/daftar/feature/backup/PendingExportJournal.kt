package app.daftar.feature.backup

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringSetPreferencesKey
import java.util.UUID
import kotlinx.coroutines.flow.first

/** Persisted before writing: foreground process death must not depend on Activity saved state.
 * Each process owns its live exports; another ViewModel in that process must never delete them.
 */
internal class PendingExportJournal(
    private val store: DataStore<Preferences>,
    private val owner: String = PROCESS_OWNER,
) {
    data class Recovery(val attempted: Set<String>, val failed: Set<String>)

    suspend fun begin(uri: String) {
        store.edit { it[ENABLED] = true; it[PENDING] = it[PENDING].orEmpty() + marker(uri) }
    }
    suspend fun hasDurableState(): Boolean = store.data.first()[ENABLED] == true
    suspend fun complete(uri: String, updateHistory: (MutablePreferences) -> Unit) {
        store.edit {
            updateHistory(it)
            it[PENDING] = it[PENDING].orEmpty() - marker(uri)
        }
    }
    suspend fun finish(uri: String) = remove(marker(uri))
    suspend fun owns(uri: String): Boolean = marker(uri) in store.data.first()[PENDING].orEmpty()

    suspend fun recover(delete: suspend (String) -> Boolean): Recovery {
        val pending = store.data.first()[PENDING].orEmpty().filterNot { it.startsWith("$owner|") }
        val attempted = mutableSetOf<String>()
        val failed = mutableSetOf<String>()
        for (entry in pending) {
            val uri = entry.substringAfter('|')
            attempted += uri
            if (delete(uri)) remove(entry) else failed += uri
        }
        return Recovery(attempted, failed)
    }
    private suspend fun remove(entry: String) {
        store.edit { it[PENDING] = it[PENDING].orEmpty() - entry }
    }
    private fun marker(uri: String) = "$owner|$uri"
    private companion object {
        val ENABLED = booleanPreferencesKey("durable_export_journal")
        val PENDING = stringSetPreferencesKey("pending_export_documents")
        val PROCESS_OWNER = UUID.randomUUID().toString()
    }
}
