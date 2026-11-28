package app.daftar

import android.app.Application
import androidx.lifecycle.ProcessLifecycleOwner
import app.daftar.lock.AppLockController
import app.daftar.work.ReminderCoordinator
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

@HiltAndroidApp
class DaftarApplication : Application() {

    @Inject
    lateinit var appLockController: AppLockController

    @Inject
    lateinit var reminders: ReminderCoordinator

    @Inject lateinit var dueChecks: app.daftar.work.DueCheckCoordinator
    @Inject lateinit var scheduledIncome: app.daftar.work.ScheduledIncomeCoordinator
    @Inject lateinit var restore: app.daftar.feature.backup.RestoreStartupGate
    @Inject internal lateinit var automaticBackup: app.daftar.feature.backup.AutomaticBackupCoordinator

    override fun onCreate() {
        super.onCreate()
        app.daftar.data.ocr.OcrEngine.initialize(this)
        if (app.daftar.feature.backup.RestoreRestartActivity.isHelper(this)) return
        // Gate is also enforced by DatabaseOpener if a worker races Application startup.
        runCatching { restore.recover() }.onFailure {
            app.daftar.data.logging.SafeLog.w("Restore", "STARTUP_RECOVERY_PENDING")
        }
        app.daftar.work.DocumentMaintenance.start(this)
        ProcessLifecycleOwner.get().lifecycle.addObserver(appLockController)
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : androidx.lifecycle.DefaultLifecycleObserver {
            // Refresh the home-screen widget whenever the app goes to the background.
            override fun onStop(owner: androidx.lifecycle.LifecycleOwner) {
                CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                    runCatching { app.daftar.widget.DaftarWidget.refresh(this@DaftarApplication) }
                }
            }
        })
        dueChecks.start()
        scheduledIncome.start()
        reminders.start() // reminders are rebuilt from saved state on every start (02 §15)
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            runCatching { automaticBackup.start() }.onFailure {
                app.daftar.data.logging.SafeLog.w("AutomaticBackup", "SCHEDULE_SETUP_FAILED")
            }
        }
    }
}
