package app.daftar.feature.backup

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.daftar.R
import app.daftar.data.backup.BackupProgress
import java.time.LocalDate

@Composable
fun ExportScreen(viewModel: ExportViewModel, onBack: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val empty by viewModel.emptyData.collectAsStateWithLifecycle()
    val external: app.daftar.attachment.DocumentExternalViewModel = androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel()
    DisposableEffect(viewModel) { onDispose { viewModel.cancel() } }
    var pin by remember { mutableStateOf("") }
    var phrase by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf("") }
    var show by remember { mutableStateOf(false) }
    var acknowledged by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) {
        viewModel.destination(it)
        phrase = ""; confirmation = ""; acknowledged = false
    }
    BackHandler(state.busy) { viewModel.cancel() }
    Surface(Modifier.fillMaxSize().testTag("screen_export")) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            TextButton(onClick = onBack, enabled = !state.busy, modifier = Modifier.testTag("backup_back")) {
                Text(stringResource(R.string.action_back))
            }
            Text(stringResource(R.string.backup_title), style = MaterialTheme.typography.titleLarge)
            Text(stringResource(R.string.backup_explanation))
            if (empty == true) Text(stringResource(R.string.backup_empty), modifier = Modifier.testTag("backup_empty"))
            if (!state.authorized) {
                OutlinedTextField(pin, { pin = it.filter(Char::isDigit).take(12) },
                    label = { Text(stringResource(R.string.backup_pin)) }, enabled = !state.busy,
                    visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    modifier = Modifier.fillMaxWidth().testTag("backup_pin"))
                Button(onClick = { viewModel.authorize(pin); pin = "" }, enabled = pin.isNotEmpty() && !state.busy,
                    modifier = Modifier.testTag("backup_authorize")) { Text(stringResource(R.string.backup_authorize)) }
            } else if (!state.busy) {
                val transform = if (show) VisualTransformation.None else PasswordVisualTransformation()
                OutlinedTextField(phrase, { phrase = it }, label = { Text(stringResource(R.string.backup_passphrase)) },
                    visualTransformation = transform, modifier = Modifier.fillMaxWidth().testTag("backup_passphrase"))
                OutlinedTextField(confirmation, { confirmation = it }, label = { Text(stringResource(R.string.backup_confirmation)) },
                    visualTransformation = transform, modifier = Modifier.fillMaxWidth().testTag("backup_confirmation"))
                TextButton(onClick = { show = !show }, modifier = Modifier.testTag("backup_show")) {
                    Text(stringResource(if (show) R.string.backup_hide else R.string.backup_show))
                }
                Text(stringResource(if (!acceptablePassphrase(phrase)) R.string.backup_strength_weak
                    else if (phrase.length >= 20) R.string.backup_strength_strong else R.string.backup_strength_medium),
                    modifier = Modifier.testTag("backup_strength"))
                Text(stringResource(R.string.backup_warning), color = MaterialTheme.colorScheme.error)
                Row {
                    Checkbox(acknowledged, { acknowledged = it }, modifier = Modifier.testTag("backup_acknowledge"))
                    Text(stringResource(R.string.backup_acknowledge))
                }
                Button(onClick = {
                    if (viewModel.prepare(phrase)) {
                        external.allow()
                        launcher.launch("daftar-${LocalDate.now()}.daftar")
                    }
                }, enabled = acknowledged && acceptablePassphrase(phrase) && phrase == confirmation,
                    modifier = Modifier.testTag("backup_destination")) { Text(stringResource(R.string.backup_destination)) }
            }
            if (state.busy) {
                val progress = state.progress
                if (progress?.phase == BackupProgress.Phase.TABLES && progress.tablesTotal > 0) {
                    LinearProgressIndicator(progress = { progress.tablesWritten.toFloat() / progress.tablesTotal }, modifier = Modifier.fillMaxWidth())
                } else LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Text(stringResource(if (progress?.phase == BackupProgress.Phase.VERIFYING) R.string.backup_verifying else R.string.backup_working),
                    modifier = Modifier.testTag("backup_progress").semantics { liveRegion = LiveRegionMode.Polite })
                TextButton(onClick = viewModel::cancel, modifier = Modifier.testTag("backup_cancel")) { Text(stringResource(R.string.backup_cancel)) }
            }
            state.message?.let { Text(stringResource(it), modifier = Modifier.testTag("backup_result").semantics { liveRegion = LiveRegionMode.Polite }) }
            state.bytesWritten?.let { Text(stringResource(R.string.backup_size, it), modifier = Modifier.testTag("backup_size")) }
            state.fileName?.let { Text(stringResource(R.string.backup_name, it), modifier = Modifier.testTag("backup_name")) }
            state.exportedAt?.let { Text(stringResource(R.string.backup_date,
                java.time.Instant.ofEpochMilli(it).atZone(java.time.ZoneId.systemDefault()).toLocalDate().toString()),
                modifier = Modifier.testTag("backup_date")) }
            if (state.cleanupFailed) Text(stringResource(R.string.backup_cleanup_failed), modifier = Modifier.testTag("backup_cleanup_failed"))
            Text(stringResource(R.string.backup_cloud))
        }
    }
}
