package app.daftar.work

import android.content.Context
import androidx.work.*
import app.daftar.root.LedgerGraph
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.flow.first
import java.io.File
import java.util.concurrent.TimeUnit

@EntryPoint @InstallIn(SingletonComponent::class)
interface DocumentMaintenanceEntryPoint { fun ledgerGraph():LedgerGraph; fun appDataController():app.daftar.root.AppDataController }
class MaintenanceWorker(context:Context,params:WorkerParameters):CoroutineWorker(context,params) {
    override suspend fun doWork():Result = try {
        DocumentMaintenance.clearTemporary(applicationContext,false)
        // Do not create a database or unlock any UI as a side effect of maintenance.
        val entry=EntryPointAccessors.fromApplication(applicationContext,DocumentMaintenanceEntryPoint::class.java)
        if(!applicationContext.getDatabasePath(app.daftar.data.db.AppDatabase.FILE_NAME).exists()) return Result.success()
        val data=entry.appDataController()
        data.ensureOpen()
        val state=kotlinx.coroutines.withTimeoutOrNull(30_000) {data.state.first {it!=app.daftar.data.db.DatabaseState.Opening}}
        if(state !is app.daftar.data.db.DatabaseState.Ready) return Result.retry()
        val graph=entry.ledgerGraph()
        graph.documentStore()?.let {app.daftar.data.attachment.DocumentFiles(it,applicationContext.cacheDir).maintain(graph.db,graph.clock.now().toEpochMilli())}
        Result.success()
    }catch(_:Exception){Result.retry()}
}
class ShareCleanupWorker(context:Context,params:WorkerParameters):CoroutineWorker(context,params) {
    override suspend fun doWork():Result {DocumentMaintenance.clearTemporary(applicationContext,false);return Result.success()}
}
object DocumentMaintenance {
    fun clearTemporary(context:Context,startup:Boolean) {
        val now=System.currentTimeMillis()
        for(name in listOf("share","render")) File(context.cacheDir,name).listFiles().orEmpty().filter {startup || now-it.lastModified()>=3_600_000L}.forEach {it.delete()}
    }
    fun start(context:Context) {
        clearTemporary(context,true)
        runCatching { WorkManager.getInstance(context).enqueueUniquePeriodicWork("document-maintenance",ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<MaintenanceWorker>(7,TimeUnit.DAYS).setConstraints(Constraints.Builder().setRequiresCharging(true).setRequiresDeviceIdle(true).build()).build()) }.onFailure { app.daftar.data.logging.SafeLog.e("DocumentMaintenance","MAINTENANCE_SETUP_FAILED",it) }
    }
    fun scheduleShareCleanup(context:Context) {
        WorkManager.getInstance(context).enqueueUniqueWork("document-share-${java.util.UUID.randomUUID()}",ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<ShareCleanupWorker>().setInitialDelay(1,TimeUnit.HOURS).build())
    }
}
