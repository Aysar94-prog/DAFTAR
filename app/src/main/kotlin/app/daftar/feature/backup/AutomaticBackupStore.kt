package app.daftar.feature.backup

import android.content.Context
import android.net.Uri
import android.util.Base64
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import app.daftar.data.security.KeystoreWrapper
import app.daftar.data.security.SecureResult
import dagger.hilt.android.qualifiers.ApplicationContext
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.time.LocalDate
import java.time.temporal.WeekFields
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject

private val Context.automaticBackupPrefs by preferencesDataStore("automatic_backup")
private val STATE = stringPreferencesKey("state")
private val LOCAL_SECRET = stringPreferencesKey("local_wrapped_secret")
private val MAIL_SECRET = stringPreferencesKey("mail_wrapped_secret")

internal data class SavedBackup(
    val name: String, val uri: String, val day: LocalDate, val generation: String, val bytes: Long, val sha256: String,
)

/** Three recent days, then one file per week from four earlier weeks. */
internal fun retainedBackups(newestFirst: List<SavedBackup>): Set<String> {
    val distinctDays = newestFirst.distinctBy { it.day }
    val daily = distinctDays.take(3)
    val weekly = distinctDays.drop(3).distinctBy { day ->
        val week = WeekFields.ISO
        day.day.get(week.weekBasedYear()) to day.day.get(week.weekOfWeekBasedYear())
    }.take(4)
    return (daily + weekly).map { it.name }.toSet()
}

internal data class BackupDestination(val tree: String, val generation: String)
internal data class BackupMailAddress(val sender: String, val recipient: String)
internal data class PendingBackup(val tree: String, val name: String, val uri: String?)
internal data class AutomaticBackupState(
    val destination: BackupDestination? = null,
    val mail: BackupMailAddress? = null,
    val files: List<SavedBackup> = emptyList(),
    val pending: PendingBackup? = null,
    val fingerprint: String? = null,
    val checkedDay: LocalDate? = null,
    val lastSent: String? = null,
    val localStatus: String? = null,
    val mailStatus: String? = null,
)

@Singleton
internal class AutomaticBackupStore @Inject constructor(
    @ApplicationContext context: Context,
    private val keystore: KeystoreWrapper,
) {
    private val prefs = context.automaticBackupPrefs
    val state = prefs.data.map { decode(it[STATE]) }
    suspend fun current() = state.first()

    suspend fun update(change: (AutomaticBackupState) -> AutomaticBackupState) {
        prefs.edit { it[STATE] = encode(change(decode(it[STATE]))) }
    }

    suspend fun enableLocal(destination: BackupDestination, passphrase: CharArray): Boolean {
        val wrapped = wrap(KeystoreWrapper.ALIAS_AUTO_BACKUP, passphrase, destination.generation) ?: return false
        prefs.edit {
            it[LOCAL_SECRET] = wrapped
            it[STATE] = encode(decode(it[STATE]).copy(destination = destination, fingerprint = null,
                checkedDay = null, localStatus = null))
        }
        return true
    }

    suspend fun disableLocal() {
        prefs.edit {
            it.remove(LOCAL_SECRET)
            it.remove(MAIL_SECRET)
            it[STATE] = encode(decode(it[STATE]).copy(destination = null, mail = null, fingerprint = null,
                checkedDay = null, localStatus = null, lastSent = null, mailStatus = null))
        }
    }

    suspend fun enableMail(address: BackupMailAddress, password: CharArray): Boolean {
        val wrapped = wrap(KeystoreWrapper.ALIAS_AUTO_BACKUP_MAIL, password, address.aad()) ?: return false
        var enabled = false
        prefs.edit {
            val state = decode(it[STATE])
            if (state.destination != null) {
                it[MAIL_SECRET] = wrapped
                it[STATE] = encode(state.copy(mail = address, lastSent = null, mailStatus = null))
                enabled = true
            }
        }
        return enabled
    }

    suspend fun disableMail() {
        prefs.edit {
            it.remove(MAIL_SECRET)
            it[STATE] = encode(decode(it[STATE]).copy(mail = null, lastSent = null, mailStatus = null))
        }
    }

    suspend fun passphrase(destination: BackupDestination): CharArray? =
        unwrap(KeystoreWrapper.ALIAS_AUTO_BACKUP, prefs.data.first()[LOCAL_SECRET], destination.generation)

    suspend fun mailPassword(address: BackupMailAddress): CharArray? =
        unwrap(KeystoreWrapper.ALIAS_AUTO_BACKUP_MAIL, prefs.data.first()[MAIL_SECRET], address.aad())

    private fun BackupMailAddress.aad() = "$sender\n$recipient"

    private fun wrap(alias: String, secret: CharArray, scope: String): String? {
        val utf8 = Charsets.UTF_8.encode(CharBuffer.wrap(secret))
        val bytes = ByteArray(utf8.remaining()).also(utf8::get)
        if (utf8.hasArray()) utf8.array().fill(0)
        return try {
            (keystore.wrap(alias, bytes, scope.toByteArray()) as? SecureResult.Success)?.value
                ?.let { Base64.encodeToString(it, Base64.NO_WRAP) }
        } finally { bytes.fill(0) }
    }

    private fun unwrap(alias: String, value: String?, scope: String): CharArray? {
        val packed = value?.let { Base64.decode(it, Base64.NO_WRAP) } ?: return null
        val bytes = (keystore.unwrap(alias, packed, scope.toByteArray()) as? SecureResult.Success)?.value ?: return null
        return try {
            val text = Charsets.UTF_8.decode(ByteBuffer.wrap(bytes))
            CharArray(text.remaining()).also { chars ->
                text.get(chars)
                if (text.hasArray()) text.array().fill('\u0000')
            }
        } finally { bytes.fill(0) }
    }

    private fun encode(state: AutomaticBackupState): String = JSONObject().apply {
        state.destination?.let { put("tree", it.tree); put("generation", it.generation) }
        state.mail?.let { put("sender", it.sender); put("recipient", it.recipient) }
        state.pending?.let { put("pending", JSONObject().put("tree", it.tree).put("name", it.name).put("uri", it.uri)) }
        put("files", JSONArray().apply {
            state.files.forEach { file ->
                put(JSONObject().put("name", file.name).put("uri", file.uri).put("day", file.day.toString())
                    .put("generation", file.generation).put("bytes", file.bytes).put("sha256", file.sha256))
            }
        })
        put("fingerprint", state.fingerprint)
        put("checkedDay", state.checkedDay?.toString())
        put("lastSent", state.lastSent)
        put("localStatus", state.localStatus)
        put("mailStatus", state.mailStatus)
    }.toString()

    private fun decode(value: String?): AutomaticBackupState {
        if (value == null) return AutomaticBackupState()
        val json = JSONObject(value)
        fun JSONObject.optional(key: String) = if (isNull(key)) null else getString(key)
        val files = json.getJSONArray("files")
        return AutomaticBackupState(
            destination = json.optional("tree")?.let { BackupDestination(it, json.getString("generation")) },
            mail = json.optional("sender")?.let { BackupMailAddress(it, json.getString("recipient")) },
            files = (0 until files.length()).map { index ->
                val row = files.getJSONObject(index)
                SavedBackup(row.getString("name"), row.getString("uri"), LocalDate.parse(row.getString("day")),
                    row.getString("generation"), row.getLong("bytes"), row.getString("sha256"))
            },
            pending = json.optJSONObject("pending")?.let {
                PendingBackup(it.getString("tree"), it.getString("name"), it.optional("uri"))
            },
            fingerprint = json.optional("fingerprint"),
            checkedDay = json.optional("checkedDay")?.let(LocalDate::parse),
            lastSent = json.optional("lastSent"),
            localStatus = json.optional("localStatus"),
            mailStatus = json.optional("mailStatus"),
        )
    }
}

internal fun isDriveBackupTree(uri: Uri): Boolean = uri.scheme == "content" &&
    uri.authority?.startsWith("com.google.android.apps.docs.storage") == true &&
    android.provider.DocumentsContract.isTreeUri(uri)

// Device storage or a Google Drive folder chosen through the system folder picker. Backups stay encrypted either way.
internal fun isLocalBackupTree(uri: Uri): Boolean = uri.scheme == "content" &&
    (uri.authority == "com.android.externalstorage.documents" || isDriveBackupTree(uri)) &&
    android.provider.DocumentsContract.isTreeUri(uri)
