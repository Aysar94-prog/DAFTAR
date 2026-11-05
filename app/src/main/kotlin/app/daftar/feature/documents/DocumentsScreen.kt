package app.daftar.feature.documents

import android.content.ClipData
import android.content.Intent
import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.daftar.R
import app.daftar.data.db.DocumentEntity
import app.daftar.data.ops.DOCUMENT_KINDS
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val kindNames=listOf(R.string.doc_check,R.string.doc_bill,R.string.doc_receipt,R.string.doc_payment,R.string.doc_received,R.string.doc_contract,R.string.doc_image,R.string.doc_pdf,R.string.doc_other)
@Composable private fun kindName(kind:String)=stringResource(kindNames[DOCUMENT_KINDS.indexOf(kind).coerceAtLeast(0)])
@Composable private fun Message(vm:DocumentsViewModel) {
    val code by vm.message.collectAsStateWithLifecycle()
    code?.let { Text(stringResource(when(it){
        "SAVED"->R.string.saved_message;"DATE"->R.string.doc_date_error;"PROTECTED"->R.string.doc_protected
        "LOW_STORAGE"->R.string.doc_low_storage;"TOO_LARGE"->R.string.doc_too_large;"UNSUPPORTED_TYPE"->R.string.doc_unsupported
        "CORRUPT","SOURCE_UNREADABLE"->R.string.doc_corrupt;else->R.string.doc_interrupted
    }),modifier=Modifier.testTag("document_message")) }
}

@Composable fun DocumentsScreen(vm:DocumentsViewModel,onOpen:(String)->Unit,onImport:()->Unit) {
    val docs by vm.documents.collectAsStateWithLifecycle()
    val q by vm.query.collectAsStateWithLifecycle(); val kind by vm.kind.collectAsStateWithLifecycle()
    val from by vm.from.collectAsStateWithLifecycle();val until by vm.until.collectAsStateWithLifecycle();val unlinked by vm.unlinked.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize().padding(12.dp).testTag("screen_DOCUMENTS")) {
        Text(stringResource(R.string.tab_documents),style=MaterialTheme.typography.titleLarge)
        OutlinedTextField(q,{vm.filter("query",it)},label={Text(stringResource(R.string.doc_search))},modifier=Modifier.fillMaxWidth().testTag("document_search"))
        Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
            FilterChip(kind.isEmpty(),{vm.filter("kind","")},label={Text(stringResource(R.string.doc_all))},modifier=Modifier.testTag("document_kind_ALL"))
            DOCUMENT_KINDS.forEach { k->FilterChip(kind==k,{vm.filter("kind",k)},label={Text(kindName(k))},modifier=Modifier.testTag("document_kind_$k")) }
        }
        Row(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(from,{vm.filter("from",it)},label={Text(stringResource(R.string.doc_from))},singleLine=true,modifier=Modifier.weight(1f).testTag("document_from"))
            OutlinedTextField(until,{vm.filter("until",it)},label={Text(stringResource(R.string.doc_until))},singleLine=true,modifier=Modifier.weight(1f).testTag("document_until"))
        }
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            FilterChip(unlinked,{vm.toggleUnlinked()},label={Text(stringResource(R.string.doc_unlinked))},modifier=Modifier.testTag("document_unlinked"))
            TextButton(onClick=onImport,modifier=Modifier.testTag("document_import")){Text(stringResource(R.string.doc_import))}
        }
        if(docs.isEmpty()) Text(stringResource(R.string.doc_empty),modifier=Modifier.testTag("documents_empty"))
        LazyColumn(Modifier.weight(1f)) {items(docs,key={it.id}) { doc ->
            Row(Modifier.fillMaxWidth().clickable {onOpen(doc.id)}.padding(8.dp).testTag("document_${doc.id}"),horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                DocumentImage(vm,doc,0,true,Modifier.size(64.dp))
                Column {Text(doc.title.ifBlank {doc.docDate ?: ""});Text(kindName(doc.kind));Text(stringResource(R.string.doc_bytes,doc.sizeBytes))}
            }
        }}
        Text(stringResource(R.string.doc_limit),style=MaterialTheme.typography.bodySmall)
    }
}

@Composable private fun DocumentImage(vm:DocumentsViewModel,doc:DocumentEntity,page:Int,thumbnail:Boolean,modifier:Modifier) {
    var failed by remember(doc.id,page) {mutableStateOf(false)}
    val bitmap by produceState<Bitmap?>(null,doc.id,page) {
        value=withContext(Dispatchers.IO){try {vm.files()?.image(doc,page,if(thumbnail)192 else 2048).also {if(it==null)failed=true}}catch(_:Exception){failed=true;null}}
    }
    if(failed) Text(stringResource(R.string.doc_corrupt),modifier=modifier.testTag("document_corrupt"))
    else if(bitmap!=null) Image(bitmap!!.asImageBitmap(),contentDescription=doc.title,modifier=modifier.testTag("document_image"))
    else Box(modifier){CircularProgressIndicator(Modifier.size(24.dp))}
}

@Composable fun DocumentImportScreen(vm:DocumentsViewModel,onDone:(String)->Unit,onBack:()->Unit) {
    val busy by vm.busy.collectAsStateWithLifecycle();val phase by vm.phase.collectAsStateWithLifecycle();val item by vm.staged.collectAsStateWithLifecycle()
    val completed by vm.completed.collectAsStateWithLifecycle()
    LaunchedEffect(completed){completed?.let(onDone)}
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){it?.let {uri->vm.import(uri)}}
    val photo=rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()){it?.let {uri->vm.import(uri,app.daftar.data.attachment.ImportSource.PHOTO_PICKER)}}
    val camera=rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) {ok-> vm.captureResult(ok) }
    // The same one-external-activity lock allowance used by movement/check importers.
    val lock=androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel<app.daftar.attachment.DocumentExternalViewModel>()
    BackHandler {vm.cancelImport(onBack)}
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp).testTag("screen_document_import"),verticalArrangement=Arrangement.spacedBy(10.dp)) {
        TextButton({vm.cancelImport(onBack)},enabled=!busy,modifier=Modifier.testTag("document_import_back")){Text(stringResource(R.string.action_back))}
        Text(stringResource(R.string.doc_import),style=MaterialTheme.typography.titleLarge)
        Text(stringResource(R.string.doc_private_copy))
        Message(vm)
        if(busy){CircularProgressIndicator();Text(stringResource(if(phase=="VERIFYING")R.string.doc_verifying else R.string.doc_copying),Modifier.testTag("document_import_progress"))}
        if(item==null) {
            Button({lock.allow();picker.launch(arrayOf("image/*","application/pdf"))},enabled=!busy,modifier=Modifier.testTag("document_pick_file")){Text(stringResource(R.string.doc_pick))}
            OutlinedButton({lock.allow();photo.launch(androidx.activity.result.PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))},enabled=!busy,modifier=Modifier.testTag("document_pick_photo")){Text(stringResource(R.string.doc_photo))}
            OutlinedButton({lock.allow();camera.launch(vm.captureTarget())},enabled=!busy,modifier=Modifier.testTag("document_camera")){Text(stringResource(R.string.doc_camera))}
        } else {
            if(item!!.duplicateOfDocumentId!=null){
                Text(stringResource(R.string.doc_duplicate),Modifier.testTag("document_duplicate"))
                val added by produceState<String?>(null,item!!.duplicateOfDocumentId) {value=withContext(Dispatchers.IO){vm.graph.db.documentDao().find(item!!.duplicateOfDocumentId!!)?.let {java.time.Instant.ofEpochMilli(it.createdAt).atZone(vm.graph.clock.zone()).toLocalDate().toString()} }}
                added?.let {Text(stringResource(R.string.doc_added,it))}
                Button({vm.finishImport(true,onDone)},enabled=!busy,modifier=Modifier.testTag("document_use_existing")){Text(stringResource(R.string.doc_use_existing))}
            }
            Button({vm.finishImport(false,onDone)},enabled=!busy,modifier=Modifier.testTag("document_commit")){Text(stringResource(if(item!!.duplicateOfDocumentId!=null)R.string.doc_separate else R.string.doc_finish))}
            TextButton({vm.cancelImport(onBack)},enabled=!busy,modifier=Modifier.testTag("document_import_cancel")){Text(stringResource(R.string.action_cancel))}
        }
    }
}

@Composable fun DocumentDetailScreen(vm:DocumentsViewModel,id:String,onBack:()->Unit,onTarget:(String,String)->Unit) {
    LaunchedEffect(id){vm.load(id)}
    val doc by vm.current.collectAsStateWithLifecycle();val links by vm.links.collectAsStateWithLifecycle();val targets by vm.targets.collectAsStateWithLifecycle();val busy by vm.busy.collectAsStateWithLifecycle()
    var page by rememberSaveable(id){mutableIntStateOf(0)};var zoom by remember(id){mutableFloatStateOf(1f)}
    var pan by remember(id){mutableStateOf(Offset.Zero)}
    var edit by rememberSaveable(id){mutableStateOf(false)};var deleting by rememberSaveable(id){mutableStateOf(false)};var sharing by remember {mutableStateOf(false)}
    var exporting by remember {mutableStateOf(false)}
    val scope=rememberCoroutineScope()
    val external=androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel<app.daftar.attachment.DocumentExternalViewModel>()
    val export=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(doc?.mediaType ?: "application/octet-stream")){uri->
        if(uri!=null)scope.launch {withContext(Dispatchers.IO){try {
            val d=doc ?: return@withContext;val file=File(vm.context.cacheDir,"share/${UUID.randomUUID()}").also {it.parentFile!!.mkdirs()}
            try {vm.files()!!.copyVerified(d,file);vm.context.contentResolver.openOutputStream(uri,"w")!!.use {out->file.inputStream().use {it.copyTo(out)}}}finally{file.delete()}
        }catch(_:Exception){vm.message.value="CORRUPT"}}}
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp).testTag("screen_document_detail"),verticalArrangement=Arrangement.spacedBy(8.dp)) {
        TextButton(onBack,modifier=Modifier.testTag("document_detail_back")){Text(stringResource(R.string.action_back))}
        Message(vm)
        doc?.let {d ->
            Text(d.title.ifBlank {kindName(d.kind)},style=MaterialTheme.typography.titleLarge)
            Text(kindName(d.kind));Text(stringResource(R.string.doc_bytes,d.sizeBytes));Text(d.docDate ?: "")
            val transform=rememberTransformableState {change,delta,_->zoom=(zoom*change).coerceIn(1f,5f);pan=if(zoom==1f)Offset.Zero else Offset((pan.x+delta.x).coerceIn(-800f*zoom,800f*zoom),(pan.y+delta.y).coerceIn(-800f*zoom,800f*zoom))}
            Box(Modifier.fillMaxWidth().height(320.dp).clipToBounds().transformable(transform)) {DocumentImage(vm,d,page,false,Modifier.fillMaxSize().graphicsLayer(scaleX=zoom,scaleY=zoom,translationX=pan.x,translationY=pan.y))}
            if((d.pageCount ?: 1)>1)Row {
                TextButton({page--},enabled=page>0,modifier=Modifier.testTag("document_page_previous")){Text(stringResource(R.string.doc_previous))}
                Text(stringResource(R.string.doc_page,page+1,d.pageCount!!))
                TextButton({page++},enabled=page<d.pageCount!!-1,modifier=Modifier.testTag("document_page_next")){Text(stringResource(R.string.doc_next))}
            }
            TextButton({edit=!edit},modifier=Modifier.testTag("document_edit")){Text(stringResource(R.string.doc_edit))}
            if(edit)DocumentEditor(vm,d)
            Text(stringResource(R.string.doc_links),style=MaterialTheme.typography.titleMedium)
            links.forEach {link-> val target=targets.find {it.type==link.type && it.targetId==link.targetId}
                TextButton({onTarget(link.type,link.targetId)},modifier=Modifier.testTag("document_link_${link.type}_${link.targetId}")){Text(target?.label?.ifBlank {link.targetId} ?: link.targetId)}
            }
            TextButton({sharing=true;exporting=false},modifier=Modifier.testTag("document_share")){Text(stringResource(R.string.doc_share))}
            TextButton({sharing=true;exporting=true},modifier=Modifier.testTag("document_export")){Text(stringResource(R.string.doc_export))}
            TextButton({deleting=true},enabled=!busy,modifier=Modifier.testTag("document_delete")){Text(stringResource(R.string.doc_delete))}
        }
    }
    if(deleting)AlertDialog(onDismissRequest={deleting=false},title={Text(stringResource(R.string.doc_delete))},text={Column {Text(stringResource(R.string.doc_delete_confirm));links.forEach {link->Text(targets.find {it.type==link.type && it.targetId==link.targetId}?.label ?: link.targetId)}}},confirmButton={TextButton({deleting=false;vm.delete(id,onBack)},modifier=Modifier.testTag("document_delete_confirm")){Text(stringResource(R.string.doc_delete))}},dismissButton={TextButton({deleting=false}){Text(stringResource(R.string.action_cancel))}})
    if(sharing)AlertDialog(onDismissRequest={sharing=false},text={Text(stringResource(R.string.doc_share_confirm))},confirmButton={TextButton({
        sharing=false
        val d=doc ?: return@TextButton
        if(exporting){external.allow();export.launch("document.${documentExtension(d.mediaType)}")}
        else scope.launch {try {
            val file=withContext(Dispatchers.IO){File(vm.context.cacheDir,"share/${UUID.randomUUID()}.${documentExtension(d.mediaType)}").also {it.parentFile!!.mkdirs();vm.files()!!.copyVerified(d,it)}}
            app.daftar.work.DocumentMaintenance.scheduleShareCleanup(vm.context)
            val uri=FileProvider.getUriForFile(vm.context,"${vm.context.packageName}.files",file)
            val intent=Intent(Intent.ACTION_SEND).setType(d.mediaType).putExtra(Intent.EXTRA_STREAM,uri).apply {clipData=ClipData.newRawUri("document",uri)}.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            external.allow();vm.context.startActivity(Intent.createChooser(intent,vm.context.getString(R.string.doc_share)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }catch(_:Exception){vm.message.value="CORRUPT"}}
    },modifier=Modifier.testTag("document_share_confirm")){Text(stringResource(R.string.doc_continue))}},dismissButton={TextButton({sharing=false}){Text(stringResource(R.string.action_cancel))}})
}

@Composable private fun DocumentEditor(vm:DocumentsViewModel,d:DocumentEntity) {
    var title by rememberSaveable(d.id){mutableStateOf(d.title)};var date by rememberSaveable(d.id){mutableStateOf(d.docDate ?: "")};var note by rememberSaveable(d.id){mutableStateOf(d.note ?: "")};var kind by rememberSaveable(d.id){mutableStateOf(d.kind)}
    val targets by vm.targets.collectAsStateWithLifecycle();val links by vm.links.collectAsStateWithLifecycle();val busy by vm.busy.collectAsStateWithLifecycle()
    OutlinedTextField(title,{title=it},label={Text(stringResource(R.string.doc_title))},modifier=Modifier.testTag("document_title"))
    OutlinedTextField(date,{date=it},label={Text(stringResource(R.string.doc_date))},modifier=Modifier.testTag("document_date"))
    OutlinedTextField(note,{note=it},label={Text(stringResource(R.string.doc_note))},modifier=Modifier.testTag("document_note"))
    Row(Modifier.horizontalScroll(rememberScrollState())){DOCUMENT_KINDS.forEach {k->FilterChip(kind==k,{kind=k},label={Text(kindName(k))},modifier=Modifier.testTag("document_edit_kind_$k"))}}
    Button({vm.save(d.id,kind,title,date,note)},enabled=!busy,modifier=Modifier.testTag("document_save")){Text(stringResource(R.string.doc_save))}
    var search by rememberSaveable {mutableStateOf("")}
    OutlinedTextField(search,{search=it},label={Text(stringResource(R.string.doc_find_record))},modifier=Modifier.testTag("document_target_search"))
    targets.filter {it.label.contains(search,true)||it.targetId==search}.take(50).forEach {t ->
        val attached=links.any {it.type==t.type && it.targetId==t.targetId}
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            Checkbox(attached,{vm.link(d.id,t,it)},enabled=!busy,modifier=Modifier.testTag("document_attach_${t.type}_${t.targetId}"))
            Text(t.label.ifBlank {t.targetId})
        }
    }
}

@Composable fun RecordDocumentLinks(documents:List<DocumentEntity>,onOpen:(String)->Unit) {
    documents.forEach {doc -> TextButton({onOpen(doc.id)},modifier=Modifier.testTag("record_document_${doc.id}")){Text(doc.title.ifBlank {kindName(doc.kind)})} }
}

private fun documentExtension(mime:String)=when(mime){"application/pdf"->"pdf";"image/png"->"png";"image/webp"->"webp";else->"jpg"}
