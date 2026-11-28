package app.daftar.lock

import android.annotation.SuppressLint
import android.app.Activity
import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.Context
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import app.daftar.data.security.KeystoreWrapper

/** Whether the device has a secure lock screen (PIN, pattern, password) — decides the SCR-39 path. */
fun interface DeviceSecurity {
    fun isSecure(): Boolean
}

class AndroidDeviceSecurity(private val context: Context) : DeviceSecurity {
    override fun isSecure(): Boolean =
        (context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager)?.isDeviceSecure == true
}

/** Full local reset for a forgotten PIN on a device without a lock screen (FR-SEC-10, OQ-03). */
fun interface DataEraser {
    /** Returns false if the system refused; on success the process is killed and never returns. */
    fun erase(): Boolean
}

/**
 * Deletes the Keystore keys the app owns, cancels notifications, then asks the system to clear all
 * app data (database, attachments, wrapped keys, PIN verifier, preferences, work queue). The
 * database is never open here: this is only reachable from the lock screen.
 */
class AndroidDataEraser(private val context: Context, private val keystore: KeystoreWrapper) : DataEraser {
    override fun erase(): Boolean {
        runCatching {
            keystore.deleteKey(KeystoreWrapper.ALIAS_DB_PASSPHRASE)
            keystore.deleteKey(KeystoreWrapper.ALIAS_ATTACHMENTS_MASTER)
            keystore.deleteKey(KeystoreWrapper.ALIAS_PIN_HMAC)
            keystore.deleteKey(KeystoreWrapper.ALIAS_OCR_SPACE_API)
            keystore.deleteKey(KeystoreWrapper.ALIAS_AUTO_BACKUP)
            keystore.deleteKey(KeystoreWrapper.ALIAS_AUTO_BACKUP_MAIL)
        }
        runCatching { (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancelAll() }
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        return manager.clearApplicationUserData()
    }
}

/**
 * Asks the user to confirm the device lock (PIN/pattern/password). API 30+: system
 * [BiometricPrompt] restricted to DEVICE_CREDENTIAL; API 26–29: the confirm-credential activity.
 * Returns a launcher; [onResult] receives true only for an explicit success. No dependency needed.
 */
@SuppressLint("MissingPermission") // USE_BIOMETRIC is declared in the manifest; lint still flags the API-30 branch.
@Composable
fun rememberDeviceCredentialPrompt(title: String, description: String, onResult: (Boolean) -> Unit): () -> Unit {
    val context = LocalContext.current
    val latest = rememberUpdatedState(onResult)
    val legacy = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        latest.value(result.resultCode == Activity.RESULT_OK)
    }
    val signal = remember { arrayOfNulls<CancellationSignal>(1) }
    DisposableEffect(Unit) { onDispose { signal[0]?.cancel() } }
    return {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val cancel = CancellationSignal().also { signal[0] = it }
            val prompt = BiometricPrompt.Builder(context)
                .setTitle(title)
                .setDescription(description)
                .setAllowedAuthenticators(android.hardware.biometrics.BiometricManager.Authenticators.DEVICE_CREDENTIAL)
                .build()
            prompt.authenticate(cancel, context.mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) = latest.value(true)
                override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) = latest.value(false)
            })
        } else {
            @Suppress("DEPRECATION")
            val intent = (context.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager)
                .createConfirmDeviceCredentialIntent(title, description)
            if (intent == null) latest.value(false) else legacy.launch(intent)
        }
    }
}
