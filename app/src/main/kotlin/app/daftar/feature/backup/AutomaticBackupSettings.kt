package app.daftar.feature.backup

import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.daftar.R
import app.daftar.data.security.LockClock
import app.daftar.data.security.PinVerifier
import app.daftar.designsystem.DaftarCard
import app.daftar.lock.AppLockController
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class BackupSettingsAction(val busy: Boolean = false, val error: Int? = null)

@HiltViewModel
internal class AutomaticBackupViewModel @Inject constructor(
    store: AutomaticBackupStore,
    private val coordinator: AutomaticBackupCoordinator,
    private val pinVerifier: PinVerifier,
    private val clock: LockClock,
    private val lockController: AppLockController,
) : ViewModel() {
    val state = store.state.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), AutomaticBackupState())
    val action = MutableStateFlow(BackupSettingsAction())
    val requiresPin get() = pinVerifier.isEnrolled()

    fun clearError() { if (!action.value.busy) action.value = BackupSettingsAction() }
    fun beforeFolderPicker() = lockController.allowOneExternalActivity()

    fun saveLocal(tree: Uri, passphrase: String, pin: String, done: () -> Unit) {
        if (!acceptablePassphrase(passphrase)) return
        if (!isLocalBackupTree(tree)) {
            action.value = BackupSettingsAction(error = R.string.auto_backup_local_folder_only)
            return
        }
        save(pin, passphrase, done) { coordinator.enableLocal(tree, it) }
    }

    fun saveMail(sender: String, recipient: String, password: String, pin: String, done: () -> Unit) {
        val address = BackupMailAddress(sender.trim(), recipient.trim())
        val appPassword = password.filterNot(Char::isWhitespace)
        if (!validBackupMailbox(address.sender) || !validBackupMailbox(address.recipient) ||
            !appPassword.matches(Regex("[A-Za-z0-9]{16}"))) {
            action.value = BackupSettingsAction(error = R.string.auto_backup_mail_invalid)
            return
        }
        save(pin, appPassword, done) { coordinator.enableMail(address, it) }
    }

    fun disableLocal() = change { coordinator.disableLocal() }
    fun disableMail() = change { coordinator.disableMail() }

    private fun change(block: suspend () -> Unit) {
        if (action.value.busy) return
        action.value = BackupSettingsAction(busy = true)
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { block() }
                action.value = BackupSettingsAction()
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { action.value = BackupSettingsAction(error = R.string.auto_backup_settings_failed) }
        }
    }

    private fun save(pin: String, value: String, done: () -> Unit, block: suspend (CharArray) -> Boolean) {
        if (action.value.busy) return
        action.value = BackupSettingsAction(busy = true)
        viewModelScope.launch {
            val pinChars = pin.toCharArray()
            val secret = value.toCharArray()
            try {
                val result = withContext(Dispatchers.IO) {
                    if (requiresPin && pinVerifier.verify(pinChars, clock.sample()) !is PinVerifier.Result.Success)
                        R.string.backup_pin_failed
                    else if (!block(secret)) R.string.auto_backup_settings_failed
                    else null
                }
                action.value = BackupSettingsAction(error = result)
                if (result == null) done()
            } catch (e: CancellationException) { throw e }
            catch (_: SecurityException) { action.value = BackupSettingsAction(error = R.string.auto_backup_folder_failed) }
            catch (_: Exception) { action.value = BackupSettingsAction(error = R.string.auto_backup_settings_failed) }
            finally { pinChars.fill('\u0000'); secret.fill('\u0000') }
        }
    }
}

@Composable
internal fun AutomaticBackupSettings(vm: AutomaticBackupViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val action by vm.action.collectAsStateWithLifecycle()
    var localDialog by remember { mutableStateOf(false) }
    var emailDialog by remember { mutableStateOf(false) }
    var disableLocal by remember { mutableStateOf(false) }
    var folder by remember { mutableStateOf<Uri?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { picked ->
        if (picked != null) { folder = picked; localDialog = true }
    }

    DaftarCard {
        Text(stringResource(R.string.auto_backup_title), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.auto_backup_retention))
        state.destination?.let {
            val treeUri = Uri.parse(it.tree)
            val folderName = if (isDriveBackupTree(treeUri)) "Google Drive"
                else DocumentsContract.getTreeDocumentId(treeUri).substringAfter(':').ifEmpty { "Documents" }
            Text(stringResource(R.string.auto_backup_location, folderName))
        }
        val count = state.files.size
        Text(stringResource(R.string.auto_backup_count, count), modifier = Modifier.testTag("automatic_backup_count"))
        state.files.firstOrNull()?.let { Text(stringResource(R.string.auto_backup_last, it.day.toString())) }
        state.localStatus?.let { status ->
            Text(stringResource(when (status) {
                "saved" -> R.string.auto_backup_verified
                "unchanged" -> R.string.auto_backup_unchanged
                "folder" -> R.string.auto_backup_folder_failed
                "key" -> R.string.auto_backup_key_failed
                else -> R.string.auto_backup_local_failed
            }))
        }
        TextButton(onClick = {
            vm.clearError()
            vm.beforeFolderPicker()
            picker.launch(state.destination?.tree?.let(Uri::parse)
                ?: DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:Documents"))
        }, enabled = !action.busy,
            modifier = Modifier.testTag("automatic_backup_folder")) {
            Text(stringResource(if (state.destination == null) R.string.auto_backup_enable_local else R.string.auto_backup_change_folder))
        }
        if (state.destination != null) {
            TextButton(onClick = { disableLocal = true }, enabled = !action.busy) { Text(stringResource(R.string.auto_backup_disable_local)) }
            Text(stringResource(R.string.auto_backup_mail_title), style = MaterialTheme.typography.titleMedium)
            state.mail?.let { Text(stringResource(R.string.auto_backup_mail_to, it.recipient)) }
            state.mailStatus?.let { status ->
                Text(stringResource(when (status) {
                    "accepted" -> R.string.auto_backup_mail_accepted
                    "oversize" -> R.string.auto_backup_mail_oversize
                    "rejected" -> R.string.auto_backup_mail_rejected
                    "changed" -> R.string.auto_backup_mail_file_changed
                    "key" -> R.string.auto_backup_key_failed
                    else -> R.string.auto_backup_mail_retry
                }))
            }
            TextButton(onClick = { vm.clearError(); emailDialog = true }, enabled = !action.busy,
                modifier = Modifier.testTag("automatic_backup_mail")) {
                Text(stringResource(if (state.mail == null) R.string.auto_backup_enable_mail else R.string.auto_backup_edit_mail))
            }
            if (state.mail != null) TextButton(onClick = vm::disableMail, enabled = !action.busy) {
                Text(stringResource(R.string.auto_backup_disable_mail))
            }
        }
        if (!localDialog && !emailDialog) action.error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
    }

    if (localDialog) {
        var passphrase by remember { mutableStateOf("") }
        var confirmation by remember { mutableStateOf("") }
        var pin by remember { mutableStateOf("") }
        fun close() { passphrase = ""; confirmation = ""; pin = ""; folder = null; localDialog = false; vm.clearError() }
        AlertDialog(onDismissRequest = { if (!action.busy) close() },
            title = { Text(stringResource(R.string.auto_backup_enable_local)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.auto_backup_local_notice))
                    SecretField(passphrase, { passphrase = it }, R.string.backup_passphrase, action.busy, tag = "automatic_backup_passphrase")
                    SecretField(confirmation, { confirmation = it }, R.string.backup_confirmation, action.busy, tag = "automatic_backup_confirmation")
                    if (vm.requiresPin) SecretField(pin, { pin = it }, R.string.backup_pin, action.busy, KeyboardType.NumberPassword)
                    action.error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = {
                TextButton(onClick = { folder?.let { vm.saveLocal(it, passphrase, pin, ::close) } },
                    enabled = !action.busy && passphrase == confirmation && acceptablePassphrase(passphrase) &&
                        (!vm.requiresPin || pin.isNotBlank()), modifier = Modifier.testTag("automatic_backup_save")) {
                    Text(stringResource(R.string.action_save))
                }
            },
            dismissButton = { TextButton(onClick = ::close, enabled = !action.busy) { Text(stringResource(R.string.action_cancel)) } },
        )
    }

    if (emailDialog) {
        var sender by remember { mutableStateOf(state.mail?.sender.orEmpty()) }
        var recipient by remember { mutableStateOf(state.mail?.recipient.orEmpty()) }
        var password by remember { mutableStateOf("") }
        var pin by remember { mutableStateOf("") }
        fun close() { password = ""; pin = ""; emailDialog = false; vm.clearError() }
        AlertDialog(onDismissRequest = { if (!action.busy) close() },
            title = { Text(stringResource(R.string.auto_backup_mail_title)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.auto_backup_mail_notice))
                    OutlinedTextField(sender, { sender = it }, label = { Text(stringResource(R.string.auto_backup_sender)) },
                        modifier = Modifier.fillMaxWidth(), singleLine = true, enabled = !action.busy,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email))
                    OutlinedTextField(recipient, { recipient = it }, label = { Text(stringResource(R.string.auto_backup_recipient)) },
                        modifier = Modifier.fillMaxWidth(), singleLine = true, enabled = !action.busy,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email))
                    SecretField(password, { password = it }, R.string.auto_backup_app_password, action.busy)
                    if (vm.requiresPin) SecretField(pin, { pin = it }, R.string.backup_pin, action.busy, KeyboardType.NumberPassword)
                    action.error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = { TextButton(onClick = { vm.saveMail(sender, recipient, password, pin, ::close) },
                enabled = !action.busy && sender.isNotBlank() && recipient.isNotBlank() && password.isNotBlank() &&
                    (!vm.requiresPin || pin.isNotBlank())) { Text(stringResource(R.string.auto_backup_enable_mail)) } },
            dismissButton = { TextButton(onClick = ::close, enabled = !action.busy) { Text(stringResource(R.string.action_cancel)) } },
        )
    }

    if (disableLocal) AlertDialog(
        onDismissRequest = { disableLocal = false },
        title = { Text(stringResource(R.string.auto_backup_disable_local)) },
        text = { Text(stringResource(R.string.auto_backup_disable_notice)) },
        confirmButton = { TextButton(onClick = { disableLocal = false; vm.disableLocal() }) { Text(stringResource(R.string.action_ok)) } },
        dismissButton = { TextButton(onClick = { disableLocal = false }) { Text(stringResource(R.string.action_cancel)) } },
    )
}

@Composable
private fun SecretField(value: String, change: (String) -> Unit, label: Int, busy: Boolean,
    type: KeyboardType = KeyboardType.Password, tag: String? = null) {
    val modifier = Modifier.fillMaxWidth().let { if (tag == null) it else it.testTag(tag) }
    OutlinedTextField(value, change, label = { Text(stringResource(label)) }, modifier = modifier,
        singleLine = true, enabled = !busy, visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = type))
}
