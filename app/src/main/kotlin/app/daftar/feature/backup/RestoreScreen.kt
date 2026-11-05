package app.daftar.feature.backup

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.daftar.R
import app.daftar.data.backup.RestorePhase
import java.time.Instant
import java.time.ZoneId

@Composable
fun RestoreScreen(viewModel:RestoreViewModel,onBack:()->Unit,onExport:(()->Unit)?=null) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var phrase by remember {mutableStateOf("")}
    var confirmation by remember {mutableStateOf("")}
    val external:app.daftar.attachment.DocumentExternalViewModel=androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel()
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {viewModel.selected(it);phrase="";confirmation=""}
    val lifecycle=LocalLifecycleOwner.current
    val latest by rememberUpdatedState(state)
    DisposableEffect(lifecycle,viewModel) {
        val observer=LifecycleEventObserver {_,event->if(event==Lifecycle.Event.ON_STOP && !latest.selecting && !latest.committing){phrase="";viewModel.cancel()}}
        lifecycle.lifecycle.addObserver(observer)
        onDispose {lifecycle.lifecycle.removeObserver(observer);viewModel.cancel()}
    }
    BackHandler(state.busy || state.committing){if(!state.committing)viewModel.cancel()}
    Surface(Modifier.fillMaxSize().testTag("screen_restore")) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
            TextButton(onClick=onBack,enabled=!state.busy && !state.committing,modifier=Modifier.testTag("restore_back")){Text(stringResource(R.string.action_back))}
            Text(stringResource(R.string.restore_title),style=MaterialTheme.typography.titleLarge,modifier=Modifier.semantics{heading()})
            if(state.committing) {
                Text(stringResource(R.string.restore_committing),modifier=Modifier.testTag("restore_committing").semantics{liveRegion=LiveRegionMode.Polite})
                if(!state.busy) Button(onClick=viewModel::resumeCommit,modifier=Modifier.testTag("restore_resume")){Text(stringResource(R.string.restore_continue))}
            } else {
                Button(onClick={viewModel.selecting();external.allow();picker.launch(arrayOf("application/octet-stream","application/zip","*/*"))},enabled=!state.busy,modifier=Modifier.testTag("restore_pick")){
                    Text(stringResource(R.string.restore_pick))
                }
                state.fileName?.let {Text(it,modifier=Modifier.testTag("restore_file_name"))}
                state.createdAt?.let {Text(stringResource(R.string.restore_created,Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).toLocalDate().toString()),modifier=Modifier.testTag("restore_date"))}
                val manifest=state.manifest
                if(manifest==null && state.createdAt!=null && !state.busy) {
                    OutlinedTextField(phrase,{phrase=it},label={Text(stringResource(R.string.backup_passphrase))},visualTransformation=PasswordVisualTransformation(),modifier=Modifier.fillMaxWidth().testTag("restore_phrase"))
                    Button(onClick={viewModel.inspect(phrase);phrase=""},enabled=phrase.isNotEmpty(),modifier=Modifier.testTag("restore_inspect")){Text(stringResource(R.string.restore_inspect))}
                }
                if(state.busy) {
                    val label=when(state.phase){RestorePhase.VALIDATING_DATA->R.string.restore_validating;RestorePhase.VALIDATING_ATTACHMENTS->R.string.restore_documents;else->R.string.restore_decrypting}
                    Text(stringResource(label),modifier=Modifier.testTag("restore_progress").semantics{liveRegion=LiveRegionMode.Polite})
                    TextButton(onClick=viewModel::cancel,modifier=Modifier.testTag("restore_cancel")){Text(stringResource(R.string.action_cancel))}
                }
                if(manifest!=null) {
                    Text(stringResource(R.string.restore_summary,manifest.table("money_movement")!!.rows,manifest.table("debt")!!.rows,
                        manifest.table("check_instrument")!!.rows,manifest.table("document")!!.rows),modifier=Modifier.testTag("restore_summary"))
                    if(state.replaceExisting) {
                        Text(stringResource(R.string.restore_replace_warning),color=MaterialTheme.colorScheme.error,modifier=Modifier.testTag("restore_warning").semantics{heading()})
                        if(onExport!=null) TextButton(onClick=onExport,modifier=Modifier.testTag("restore_export_first")){Text(stringResource(R.string.restore_export_first))}
                        OutlinedTextField(confirmation,{confirmation=it},label={Text(stringResource(R.string.restore_type_replace))},modifier=Modifier.fillMaxWidth().testTag("restore_confirmation"))
                    }
                    Button(onClick={viewModel.commit(confirmation)},enabled=!state.busy && (!state.replaceExisting || confirmation=="استبدل"),modifier=Modifier.testTag("restore_commit")){
                        Text(stringResource(R.string.restore_action))
                    }
                }
            }
            state.message?.let {Text(stringResource(it),modifier=Modifier.testTag("restore_message").semantics{liveRegion=LiveRegionMode.Polite})}
        }
    }
}
