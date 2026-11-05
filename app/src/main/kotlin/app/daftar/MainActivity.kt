package app.daftar

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import app.daftar.lock.SecuritySettings
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.daftar.designsystem.DaftarTheme
import androidx.compose.runtime.LaunchedEffect
import app.daftar.lock.AppLockController
import app.daftar.lock.LockState
import app.daftar.root.AppDataController
import app.daftar.navigation.DaftarRoot
import app.daftar.navigation.PendingDestination
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId

/**
 * Single activity (launchMode singleTask). Every launch, including launcher shortcuts, passes
 * through [DaftarRoot]'s lock gate. Only whitelisted destination values are read from the Intent.
 */
@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject
    lateinit var appLockController: AppLockController

    @Inject
    lateinit var appDataController: AppDataController

    @Inject
    lateinit var securitySettings: SecuritySettings

    private lateinit var appViewModel: AppViewModel

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge() // dark/light system-bar icons follow the theme; content insets via Scaffold
        super.onCreate(savedInstanceState)
        // Prepare public crypto code while PIN is visible; secret material and financial reads
        // remain behind the existing unlock gate. Lifecycle ownership avoids a global job.
        lifecycleScope.launch(kotlinx.coroutines.Dispatchers.Default) {
            runCatching {
                app.daftar.data.db.DatabaseOpener.warmRuntime()
                app.daftar.data.attachment.AttachmentKeyset.registerPrimitives()
            }.onFailure { app.daftar.data.logging.SafeLog.w("Startup", "CRYPTO_RUNTIME_WARMUP_FAILED") }
        }
        applyScreenPrivacy(runBlocking { securitySettings.current() }.screenPrivacy)
        lifecycleScope.launch {
            securitySettings.prefs.collect {
                appLockController.relockTimeoutMs = it.relockTimeoutMs
                applyScreenPrivacy(it.screenPrivacy)
            }
        }
        appViewModel = ViewModelProvider(this)[AppViewModel::class.java]
        if (savedInstanceState == null) handleIntent(intent)
        setContent {
            DaftarTheme {
                val lockState by appLockController.state.collectAsStateWithLifecycle()
                val databaseState by appDataController.state.collectAsStateWithLifecycle()
                val duePending by appDataController.duePending.collectAsStateWithLifecycle()
                val gateScope = androidx.compose.runtime.rememberCoroutineScope()
                var prepared by androidx.compose.runtime.remember(lockState) { androidx.compose.runtime.mutableStateOf(false) }
                // The encrypted database is opened only after the first successful unlock.
                LaunchedEffect(lockState) {
                    prepared = false
                    if (lockState == LockState.Unlocked) { appDataController.prepareUnlock(); prepared = true }
                }
                androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.semantics { testTagsAsResourceId = true }) {
                DaftarRoot(
                    lockState = lockState,
                    databaseState = if (prepared) databaseState else app.daftar.data.db.DatabaseState.Opening,
                    duePending = duePending,
                    onCancelLock = {
                        appViewModel.discardPendingDestination()
                        finish()
                    },
                    onRetryDatabase = {
                        prepared = false
                        appDataController.retry()
                        gateScope.launch { appDataController.prepareUnlock(); prepared = true }
                    },
                    onExit = ::finish,
                )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // Pending navigation lives in SavedStateHandle, not a replacement launch Intent.
        // Retaining the original launch identity also keeps lifecycle tracking stable on re-entry.
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        appViewModel.onExternalRequest(intent?.getStringExtra(PendingDestination.EXTRA_DESTINATION), intent?.getStringExtra(PendingDestination.EXTRA_CHECK_ID))
    }

    /**
     * Blocks screenshots/screen recording and hides content in the recent-apps preview
     * (FR-SEC-04; default on per OQ-11, user toggle in SCR-38). Applied before setContent.
     */
    private fun applyScreenPrivacy(enabled: Boolean) {
        if (enabled) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE) else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) setRecentsScreenshotEnabled(!enabled)
    }
}
