package app.daftar.lock

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/**
 * Device-local security preferences (FR-SEC-03/04, OQ-11/OQ-12). Deliberately NOT part of the
 * encrypted backup: a restore must never weaken the lock settings of the target device.
 */
data class SecurityPrefs(
    /** Background time after which the app locks again; 0 = on leaving the app (OQ-12 default). */
    val relockTimeoutMs: Long = RELOCK_IMMEDIATE,
    /** Blocks screenshots and hides the recent-apps preview (default on, OQ-11). */
    val screenPrivacy: Boolean = true,
) {
    companion object {
        const val RELOCK_IMMEDIATE = 0L
        const val RELOCK_ONE_MINUTE = 60_000L
        const val RELOCK_FIVE_MINUTES = 300_000L
        val TIMEOUT_OPTIONS = listOf(RELOCK_IMMEDIATE, RELOCK_ONE_MINUTE, RELOCK_FIVE_MINUTES)
    }
}

private val Context.securityStore: DataStore<Preferences> by preferencesDataStore(name = "security_settings")

class SecuritySettings(private val store: DataStore<Preferences>) {

    constructor(context: Context) : this(context.applicationContext.securityStore)

    val prefs: Flow<SecurityPrefs> = store.data.map { p ->
        val timeout = p[RELOCK_MS]?.takeIf { it in SecurityPrefs.TIMEOUT_OPTIONS } ?: SecurityPrefs.RELOCK_IMMEDIATE
        SecurityPrefs(relockTimeoutMs = timeout, screenPrivacy = p[SCREEN_PRIVACY] ?: true)
    }

    suspend fun current(): SecurityPrefs = prefs.first()

    suspend fun setRelockTimeout(ms: Long) {
        require(ms in SecurityPrefs.TIMEOUT_OPTIONS)
        store.edit { it[RELOCK_MS] = ms }
    }

    suspend fun setScreenPrivacy(enabled: Boolean) = store.edit { it[SCREEN_PRIVACY] = enabled }

    private companion object {
        val RELOCK_MS = longPreferencesKey("relock_timeout_ms")
        val SCREEN_PRIVACY = booleanPreferencesKey("screen_privacy")
    }
}
