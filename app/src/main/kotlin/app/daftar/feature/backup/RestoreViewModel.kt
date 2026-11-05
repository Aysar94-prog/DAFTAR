package app.daftar.feature.backup

import android.content.Context
import android.database.sqlite.SQLiteFullException
import android.net.Uri
import android.os.StatFs
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.daftar.R
import app.daftar.data.backup.*
import app.daftar.data.db.DatabaseState
import app.daftar.domain.time.AppClock
import app.daftar.root.AppDataController
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

data class RestoreState(val busy:Boolean=false,val committing:Boolean=false,val selecting:Boolean=false,
    val fileName:String?=null,val createdAt:Long?=null,val message:Int?=null,val phase:RestorePhase?=null,
    val manifest:BackupManifest?=null,val replaceExisting:Boolean=true)

@HiltViewModel
class RestoreViewModel @Inject constructor(@ApplicationContext private val context:Context,
    private val data:AppDataController,private val clock:AppClock,private val saved:SavedStateHandle):ViewModel() {
    private val mutable=MutableStateFlow(RestoreState())
    val state=mutable.asStateFlow()
    private val cancelled=AtomicBoolean(false)
    private var prepared:PreparedRestore?=null
    private val activation=RestoreFileCommit.forContext(context)
    init {
        if(saved.get<String>("restore_operation")==null) saved["restore_operation"]=UUID.randomUUID().toString()
        viewModelScope.launch { mutable.value=mutable.value.copy(replaceExisting=withContext(Dispatchers.IO){hasData()}) }
    }
    fun selecting() { mutable.value=mutable.value.copy(selecting=true) }
    fun selected(uri:Uri?) {
        mutable.value=mutable.value.copy(selecting=false)
        if(uri==null || mutable.value.busy || mutable.value.committing)return
        saved["restore_uri"]=uri.toString()
        cancelled.set(false)
        mutable.value=mutable.value.copy(busy=true,message=null,manifest=null,fileName=null,createdAt=null)
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    prepared?.close(); prepared=null
                    val document=SafExportDocument(context.contentResolver,uri)
                    val header=document.openInput().use {BackupHeader.readFrom(it)}
                    if(!cancelled.get()) mutable.value=mutable.value.copy(fileName=document.displayName(),createdAt=header.createdAtMillis)
                }
            } catch(e:Exception) {mutable.value=mutable.value.copy(message=error(e));saved.remove<String>("restore_uri")}
            finally {mutable.value=mutable.value.copy(busy=false)}
        }
    }
    fun inspect(phrase:String) {
        val uri=saved.get<String>("restore_uri") ?: return
        if(mutable.value.busy || mutable.value.committing || phrase.isEmpty())return
        cancelled.set(false)
        mutable.value=mutable.value.copy(busy=true,message=null,manifest=null,phase=RestorePhase.DECRYPTING)
        viewModelScope.launch {
            val secret=phrase.toCharArray()
            var candidate:PreparedRestore?=null
            var kept=false
            try {
                withContext(Dispatchers.IO) {
                    prepared?.close();prepared=null
                    if(StatFs(context.filesDir.path).availableBytes<32L*1024*1024)throw NoSpace()
                    candidate=RestorePreparation(context).prepare(SafExportDocument(context.contentResolver,Uri.parse(uri)).openInput(),
                        secret,clock.today(),{cancelled.get()},onPhase={phase->mutable.value=mutable.value.copy(phase=phase)})
                    restoredReminderPrefs(checkNotNull(candidate).settings)
                }
                val existing=withContext(Dispatchers.IO){hasData()}
                if(cancelled.get())throw BackupCancelledException()
                prepared=checkNotNull(candidate);kept=true
                mutable.value=mutable.value.copy(manifest=prepared!!.manifest,replaceExisting=existing)
            }catch(e:Exception){mutable.value=mutable.value.copy(message=error(e))}
            finally {
                secret.fill('\u0000')
                if(!kept) dispose(candidate)
                mutable.value=mutable.value.copy(busy=false,phase=null)
            }
        }
    }
    fun commit(confirmation:String) {
        val candidate=prepared ?: return
        if(mutable.value.busy || mutable.value.committing)return
        cancelled.set(false)
        mutable.value=mutable.value.copy(busy=true,message=null)
        viewModelScope.launch {
            try {
                val existing=withContext(Dispatchers.IO){hasData()}
                if(cancelled.get())throw BackupCancelledException()
                if(existing && confirmation!="استبدل") {
                    mutable.value=mutable.value.copy(replaceExisting=true,busy=false);return@launch
                }
                mutable.value=mutable.value.copy(committing=true)
                withContext(Dispatchers.IO){activation.request(candidate)}
                resumeCommit()
            } catch(e:Exception) {
                if(activation.pending){mutable.value=mutable.value.copy(committing=true);resumeCommit()}
                else mutable.value=mutable.value.copy(busy=false,committing=false,message=error(e))
            }
        }
    }
    fun resumeCommit() {
        runCatching {RestoreRestartActivity.launch(context)}.onFailure {
            mutable.value=mutable.value.copy(busy=false,message=R.string.restore_restart_pending)
        }
    }
    fun cancel() {
        if(mutable.value.committing)return
        cancelled.set(true)
        if(!mutable.value.busy) {
            val candidate=prepared;prepared=null
            mutable.value=mutable.value.copy(manifest=null)
            viewModelScope.launch {dispose(candidate)}
        }
    }
    private fun hasData():Boolean {
        val ready=data.state.value as? DatabaseState.Ready
            ?: return context.getDatabasePath(app.daftar.data.db.AppDatabase.FILE_NAME).exists()
        return ready.database.openHelper.readableDatabase.query("SELECT (SELECT COUNT(*) FROM money_movement)+(SELECT COUNT(*) FROM debt)+"+
            "(SELECT COUNT(*) FROM check_instrument)+(SELECT COUNT(*) FROM document)+(SELECT COUNT(*) FROM obligation)+(SELECT COUNT(*) FROM opening_balance)")
            .use {it.moveToFirst();it.getLong(0)>0}
    }
    private class NoSpace:Exception()
    private suspend fun dispose(candidate:PreparedRestore?) {
        withContext(NonCancellable+Dispatchers.IO) {
            runCatching {candidate?.close()}.onFailure {
                app.daftar.data.logging.SafeLog.w("Restore","CANDIDATE_CLEANUP_PENDING")
                mutable.value=mutable.value.copy(message=R.string.restore_cleanup_pending)
            }
        }
    }
    private fun error(e:Exception):Int=when {
        e is BackupCancelledException || e is CancellationException->R.string.backup_cancelled
        e is BackupException && e.error==BackupError.UNSUPPORTED_VERSION->R.string.restore_newer
        e is BackupException && e.error!=BackupError.IO_FAILURE->R.string.backup_invalid
        generateSequence<Throwable>(e){it.cause}.any{it is SQLiteFullException || it is NoSpace}->R.string.restore_space
        e is RestoreValidationException->R.string.restore_integrity_failed
        else->R.string.restore_failed
    }
    override fun onCleared() {
        cancelled.set(true)
        val candidate=prepared;prepared=null
        CoroutineScope(SupervisorJob()+Dispatchers.IO).launch {dispose(candidate)}
    }
}
