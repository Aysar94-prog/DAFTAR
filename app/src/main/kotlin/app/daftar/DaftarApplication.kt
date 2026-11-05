package app.daftar

import android.app.Application
import androidx.lifecycle.ProcessLifecycleOwner
import app.daftar.lock.AppLockController
import app.daftar.work.ReminderCoordinator
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

@HiltAndroidApp
class DaftarApplication : Application() {

    @Inject
    lateinit var appLockController: AppLockController

    @Inject
    lateinit var reminders: ReminderCoordinator

    @Inject lateinit var dueChecks: app.daftar.work.DueCheckCoordinator
    @Inject lateinit var scheduledIncome: app.daftar.work.ScheduledIncomeCoordinator
    @Inject lateinit var restore: app.daftar.feature.backup.RestoreStartupGate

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
        dueChecks.start()
        scheduledIncome.start()
        reminders.start() // reminders are rebuilt from saved state on every start (02 §15)
    }
}
