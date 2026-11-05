package app.daftar.feature.documents

import android.content.Context
import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.daftar.attachment.ContentSource
import app.daftar.data.attachment.*
import app.daftar.data.db.*
import app.daftar.data.ops.DOCUMENT_KINDS
import app.daftar.domain.Outcome
import app.daftar.root.LedgerGraph
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

@HiltViewModel
class DocumentsViewModel @Inject constructor(val graph:LedgerGraph,private val saved:SavedStateHandle,
    @ApplicationContext val context:Context):ViewModel() {
    val query=saved.getStateFlow("query","")
    val kind=saved.getStateFlow("kind","")
    val from=saved.getStateFlow("from","")
    val until=saved.getStateFlow("until","")
    val unlinked=saved.getStateFlow("unlinked",false)
    val message=MutableStateFlow<String?>(null)
    val busy=MutableStateFlow(false)
    val phase=MutableStateFlow("IDLE")
    val staged=MutableStateFlow<StagedImport?>(null)
    val completed=MutableStateFlow<String?>(null)
    val current=MutableStateFlow<DocumentEntity?>(null)
    val links=MutableStateFlow<List<DocumentLink>>(emptyList())
    val targets=MutableStateFlow<List<DocumentTarget>>(emptyList())
    val used=MutableStateFlow(0L)
    val all=graph.db.documentDao().observeAll().stateIn(viewModelScope,SharingStarted.Eagerly,emptyList())
    @OptIn(ExperimentalCoroutinesApi::class)
    val documents=combine(query,kind,from,until,unlinked) { q,k,f,u,n -> Filter(q,k,f,u,n) }.flatMapLatest { filter ->
        val term="%"+filter.query.replace("\\","\\\\").replace("%","\\%").replace("_","\\_")+"%"
        graph.db.documentDao().search(term,filter.kind,filter.from,filter.until,filter.unlinked)
    }.stateIn(viewModelScope,SharingStarted.WhileSubscribed(5000),emptyList())
    init {
        viewModelScope.launch(Dispatchers.IO) {
            used.value=listOf(context.filesDir,context.noBackupFilesDir,context.cacheDir,context.getDatabasePath(AppDatabase.FILE_NAME).parentFile!!).sumOf {root->root.walkTopDown().filter {it.isFile}.sumOf {it.length()} }
            val job=saved.get<String>("import_job")?.let { graph.db.importJobDao().find(it) }
            if(job?.state=="VERIFIED") {
                staged.value=StagedImport(job.id,DocumentMediaType.entries.first { it.mime==job.detectedMediaType },job.sizeBytes!!,job.sha256!!,job.pageCount,graph.db.documentDao().findLiveBySha256(job.sha256!!)?.id)
                phase.value="READY"
            } else if(job?.state=="COMMITTED") {
                completed.value=job.privateFileId?.let {graph.db.documentDao().findByPrivateFileId(it)?.id}
                phase.value="COMMITTED"
            } else if(job!=null && job.state !in listOf("DISCARDED","COMMITTED")) message.value="IO_INTERRUPTED"
        }
    }
    fun filter(key:String,value:String) { saved[key]=value }
    fun toggleUnlinked(){saved["unlinked"]=!unlinked.value}
    private fun key(name:String):String=saved.get<String>(name) ?: "UI:${UUID.randomUUID()}".also { saved[name]=it }
    fun load(id:String) { viewModelScope.launch(Dispatchers.IO) {
        current.value=graph.db.documentDao().find(id)?.takeIf { it.deletedAt==null }
        links.value=graph.db.documentDao().links(id);targets.value=graph.db.documentDao().targets()
    } }
    fun import(uri:Uri, sourceKind:ImportSource=ImportSource.DOCUMENT_PICKER, cleanup:(()->Unit)?=null) {
        if(busy.value)return
        busy.value=true;message.value=null;phase.value="COPYING"
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val source=ContentSource(context.contentResolver,uri)
                val service=graph.attachments() ?: error("KEY_UNAVAILABLE")
                when(val result=service.stage(source::open,source.declaredSize,source.declaredMediaType,"IMAGE",sourceKind,
                    onJobCreated={saved["import_job"]=it},onVerifying={phase.value="VERIFYING"})) {
                    is ImportOutcome.Failed -> {message.value=result.error.name;phase.value="ERROR"}
                    is ImportOutcome.Staged -> {staged.value=result.staged;phase.value="READY"}
                }
            } catch(e:CancellationException){throw e} catch(_:Exception){message.value="SOURCE_UNREADABLE";phase.value="ERROR"}
            finally {cleanup?.invoke();busy.value=false}
        }
    }
    fun captureTarget():Uri {
        val target=app.daftar.attachment.CaptureTarget.create(context)
        saved["capture_name"]=target.file.name
        return target.uri
    }
    fun captureResult(ok:Boolean) {
        val name=saved.remove<String>("capture_name") ?: return
        if(name!=java.io.File(name).name)return
        val file=File(context.filesDir,"attachments/capture/$name")
        if(ok && file.exists())import(androidx.core.content.FileProvider.getUriForFile(context,"${context.packageName}.files",file),ImportSource.CAMERA){file.delete()} else file.delete()
    }
    fun finishImport(existing:Boolean,done:(String)->Unit) {
        val item=staged.value ?: return
        if(busy.value)return
        busy.value=true
        viewModelScope.launch {
            try {
                val id=withContext(Dispatchers.IO) {
                    val service=graph.attachments() ?: error("KEY_UNAVAILABLE")
                    if(existing) {val id=requireNotNull(item.duplicateOfDocumentId);service.discard(item.jobId);id}
                    else requireNotNull(service.commit(item.jobId,"",if(item.mediaType==DocumentMediaType.PDF) "PDF" else "IMAGE"))
                }
                staged.value=null;saved.remove<String>("import_job");phase.value="COMMITTED";android.widget.Toast.makeText(context,app.daftar.R.string.doc_imported,android.widget.Toast.LENGTH_SHORT).show();done(id)
            } catch(_:Exception){message.value="IO_INTERRUPTED"}finally{busy.value=false}
        }
    }
    fun cancelImport(done:()->Unit) {
        if(busy.value)return
        viewModelScope.launch {withContext(Dispatchers.IO){saved.get<String>("import_job")?.let { graph.attachments()?.discard(it) }};saved.remove<String>("import_job");staged.value=null;done()}
    }
    fun save(id:String,k:String,title:String,date:String,note:String) {
        if(busy.value)return
        if(date.isNotBlank() && runCatching {java.time.LocalDate.parse(date)}.isFailure){message.value="DATE";return}
        busy.value=true
        viewModelScope.launch {try {
            when(withContext(Dispatchers.IO){graph.ops.updateDocument(key("metadata_$id"),id,k,title,date.ifBlank {null},note.ifBlank {null})}){
                is Outcome.Ok->{saved.remove<String>("metadata_$id");load(id);message.value="SAVED"}
                is Outcome.Err->message.value="ERROR"
            }
        }finally{busy.value=false}}
    }
    fun link(id:String,target:DocumentTarget,attach:Boolean) {
        if(busy.value)return
        busy.value=true
        viewModelScope.launch {try {
            val operation="link_${id}_${target.type}_${target.targetId}_$attach"
            val result=withContext(Dispatchers.IO){graph.ops.linkDocument(key(operation),id,target.type,target.targetId,attach)}
            if(result is Outcome.Ok){saved.remove<String>(operation);load(id)}else message.value="PROTECTED"
        }finally{busy.value=false}}
    }
    fun delete(id:String,done:()->Unit) {
        if(busy.value)return
        busy.value=true
        viewModelScope.launch {try {
            val result=withContext(Dispatchers.IO){graph.ops.deleteDocument(key("delete_$id"),id)}
            if(result is Outcome.Ok){withContext(Dispatchers.IO){graph.attachments()?.cleanupDeletedCopies()};done()}else message.value="PROTECTED"
        }finally{busy.value=false}}
    }
    fun files()=graph.documentStore()?.let { DocumentFiles(it,context.cacheDir) }
    data class Filter(val query:String,val kind:String,val from:String,val until:String,val unlinked:Boolean)
}
