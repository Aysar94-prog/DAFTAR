package app.daftar.di

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import app.daftar.data.security.KeystoreWrapper
import app.daftar.data.security.LockClock
import app.daftar.data.security.LockClockSample
import app.daftar.data.security.PinOptOut
import app.daftar.data.security.PinVerifier
import app.daftar.data.security.SecureDirs
import app.daftar.lock.AndroidDataEraser
import app.daftar.lock.AndroidDeviceSecurity
import app.daftar.lock.AppLockController
import app.daftar.lock.DataEraser
import app.daftar.lock.DeviceSecurity
import app.daftar.lock.SecuritySettings
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object SecurityModule {

    @Provides
    @Singleton
    fun keystore(): KeystoreWrapper = KeystoreWrapper()

    @Provides
    @Singleton
    fun secureDirs(@ApplicationContext context: Context): SecureDirs = SecureDirs(context)

    @Provides
    fun lockClock(@ApplicationContext context: Context): LockClock = LockClock {
        LockClockSample(
            wallMs = System.currentTimeMillis(),
            elapsedMs = SystemClock.elapsedRealtime(),
            bootCount = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1),
        )
    }

    @Provides
    @Singleton
    fun pinVerifier(dirs: SecureDirs, keystore: KeystoreWrapper): PinVerifier =
        PinVerifier(dirs.pinVerifierFile(), { data -> keystore.hmac(KeystoreWrapper.ALIAS_PIN_HMAC, data) })

    @Provides
    @Singleton
    fun pinOptOut(dirs: SecureDirs): PinOptOut = PinOptOut(dirs.pinSkippedFile())

    @Provides
    @Singleton
    fun securitySettings(@ApplicationContext context: Context): SecuritySettings = SecuritySettings(context)

    @Provides
    fun deviceSecurity(@ApplicationContext context: Context): DeviceSecurity = AndroidDeviceSecurity(context)

    @Provides
    fun dataEraser(@ApplicationContext context: Context, keystore: KeystoreWrapper): DataEraser =
        AndroidDataEraser(context, keystore)

    @Provides
    @Singleton
    fun appLockController(verifier: PinVerifier, clock: LockClock, optOut: PinOptOut): AppLockController =
        AppLockController(verifier, clock, optOut = optOut)
}
