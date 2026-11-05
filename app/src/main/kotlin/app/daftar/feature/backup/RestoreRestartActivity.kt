package app.daftar.feature.backup

import android.app.Activity
import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Process
import android.view.WindowManager
import android.widget.TextView
import app.daftar.MainActivity
import app.daftar.R

/** Private short-lived process: drains ALL old writers by terminating the old process before
 * starting a fresh main process. Files are switched only by the fresh startup recovery gate.
 */
class RestoreRestartActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        setContentView(TextView(this).apply { setText(R.string.restore_committing) })
        val pid = intent.getIntExtra("old_process", -1)
        if (pid <= 0 || pid == Process.myPid()) { finish(); return }
        val manager = getSystemService(ActivityManager::class.java)
        val old = manager.runningAppProcesses?.firstOrNull { it.pid == pid }
        if (old != null && old.processName != packageName) { finish(); return }
        if (old != null) Process.killProcess(pid)
        Thread {
            var stopped = false
            for(attempt in 0 until 100) {
                if (manager.runningAppProcesses.orEmpty().none { process -> process.pid == pid }) { stopped = true; break }
                Thread.sleep(50)
            }
            runOnUiThread {
                if (stopped) {
                    startActivity(Intent.makeRestartActivityTask(ComponentName(this,MainActivity::class.java)))
                    finish()
                    Process.killProcess(Process.myPid())
                } else (findViewById<android.view.View>(android.R.id.content) as android.view.ViewGroup)
                    .addView(TextView(this).apply { setText(R.string.restore_failed) })
            }
        }.start()
    }
    companion object {
        fun isHelper(context: Context): Boolean {
            val name=if(android.os.Build.VERSION.SDK_INT>=28) android.app.Application.getProcessName()
                else java.io.File("/proc/self/cmdline").readText().substringBefore('\u0000')
            // Fail closed for any non-main process: it must not open/recover the live files.
            return name!=context.packageName
        }
        fun launch(context: Context) = context.startActivity(Intent(context,RestoreRestartActivity::class.java)
            .putExtra("old_process",Process.myPid()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
