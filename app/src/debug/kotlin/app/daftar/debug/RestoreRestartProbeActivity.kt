package app.daftar.debug

import android.app.Activity
import android.os.Bundle
import android.os.Process
import app.daftar.feature.backup.RestoreRestartActivity
import java.io.File
import java.io.FileOutputStream

/** Only the debug APK includes this host entry point. The private production helper remains
 * unexported. A normal foreground Activity launch exercises Android's actual process/task rules.
 */
class RestoreRestartProbeActivity : Activity() {
    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        FileOutputStream(File(cacheDir,"restore-helper-proof")).use {
            it.write(Process.myPid().toString().toByteArray());it.fd.sync()
        }
        RestoreRestartActivity.launch(this)
    }
}
