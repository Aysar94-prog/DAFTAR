package app.daftar.lock

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import app.daftar.data.security.PinVerifier
import app.daftar.testing.MainDispatcherRule
import java.io.File
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** TC-LOCK-09..12 (logic part): change PIN, device-credential recovery, full-delete path, settings. */
@OptIn(ExperimentalCoroutinesApi::class)
class PinChangeRecoveryTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @get:Rule
    val main = MainDispatcherRule(UnconfinedTestDispatcher())

    private val clock = TestLockClock()
    private val oldPin = "482916"
    private val newPin = "739150"

    private fun verifier(): PinVerifier = testVerifier(File(tmp.root, "pin")).also { it.enroll(oldPin.toCharArray()) }

    private fun PinVerifier.accepts(pin: String) = verify(pin.toCharArray(), clock.sample()) == PinVerifier.Result.Success

    private fun ChangePinViewModel.type(pin: String) = pin.forEach(::onDigit)
    private fun LockViewModel.type(pin: String) = pin.forEach(::onDigit)

    private class FakeEraser(private val result: Boolean = true) : DataEraser {
        var calls = 0
        override fun erase(): Boolean { calls++; return result }
    }

    private fun lockVm(secure: Boolean, eraser: DataEraser = FakeEraser(), v: PinVerifier = verifier()): Triple<LockViewModel, AppLockController, PinVerifier> {
        val controller = AppLockController(v, clock)
        return Triple(LockViewModel(v, controller, clock, main.dispatcher, { secure }, eraser), controller, v)
    }

    // ---- TC-LOCK-09 -------------------------------------------------------------------------

    @Test
    fun changePinRequiresCurrentThenNewTwiceAndReplacesTheOldPin() = runTest(main.dispatcher) {
        val v = verifier()
        val vm = ChangePinViewModel(v, clock, main.dispatcher)
        assertEquals(PinMode.CHANGE_CURRENT, vm.state.value.mode)
        vm.type(oldPin); runCurrent()
        assertEquals(PinMode.CHANGE_ENTER, vm.state.value.mode)
        vm.type(newPin)
        assertEquals(PinMode.CHANGE_CONFIRM, vm.state.value.mode)
        vm.type(newPin); runCurrent()
        assertTrue(vm.done.value)
        assertTrue(v.accepts(newPin))
        assertFalse(v.accepts(oldPin))
    }

    @Test
    fun wrongCurrentPinDoesNotAdvanceAndCountsTowardLockout() = runTest(main.dispatcher) {
        val v = verifier()
        val vm = ChangePinViewModel(v, clock, main.dispatcher)
        vm.type("111112"); runCurrent()
        assertEquals(PinMode.CHANGE_CURRENT, vm.state.value.mode)
        assertEquals(PinError.WRONG, vm.state.value.error)
        assertEquals(4, vm.state.value.attemptsBeforeLockout)
        repeat(4) { vm.type("111112"); runCurrent() }
        assertTrue(vm.state.value.lockoutRemainingMs > 0)
        vm.type(oldPin)
        assertEquals(0, vm.state.value.entered)
        assertFalse(vm.done.value)
        assertTrue(v.remainingLockoutMs(clock.sample()) > 0)
        // Let the countdown ticker finish; runTest otherwise advances virtual time until it ends.
        clock.advance(3_600_000)
        advanceUntilIdle()
    }

    @Test
    fun weakOrMismatchedNewPinIsRejectedAndKeepsOldPin() = runTest(main.dispatcher) {
        val v = verifier()
        val vm = ChangePinViewModel(v, clock, main.dispatcher)
        vm.type(oldPin); runCurrent()
        vm.type("123456")
        assertEquals(PinError.WEAK_SEQUENCE, vm.state.value.error)
        assertEquals(PinMode.CHANGE_ENTER, vm.state.value.mode)
        vm.type(newPin)
        vm.type("739151")
        assertEquals(PinError.MISMATCH, vm.state.value.error)
        assertEquals(PinMode.CHANGE_ENTER, vm.state.value.mode)
        assertFalse(vm.done.value)
        assertTrue(v.accepts(oldPin))
    }

    @Test
    fun resetDropsEverythingVerified() = runTest(main.dispatcher) {
        val vm = ChangePinViewModel(verifier(), clock, main.dispatcher)
        vm.type(oldPin); runCurrent()
        assertEquals(PinMode.CHANGE_ENTER, vm.state.value.mode)
        vm.reset()
        assertEquals(PinMode.CHANGE_CURRENT, vm.state.value.mode)
        assertFalse(vm.done.value)
    }

    // ---- TC-LOCK-10: recovery through the device credential ---------------------------------

    @Test
    fun deviceCredentialSuccessLetsUserSetNewPinAndUnlocksWithoutDeletingAnything() = runTest(main.dispatcher) {
        val eraser = FakeEraser()
        val (vm, controller, v) = lockVm(secure = true, eraser = eraser)
        assertEquals(LockState.Locked, controller.state.value)
        vm.onForgot()
        assertEquals(PinMode.FORGOT, vm.state.value.mode)
        assertTrue(vm.state.value.deviceSecure)
        vm.onCredentialResult(true)
        assertEquals(PinMode.RECOVER_ENTER, vm.state.value.mode)
        vm.type(newPin)
        assertEquals(PinMode.RECOVER_CONFIRM, vm.state.value.mode)
        vm.type(newPin); runCurrent()
        assertEquals(LockState.Unlocked, controller.state.value)
        assertEquals(PinUiState(mode = PinMode.UNLOCK), vm.state.value)
        assertTrue(v.accepts(newPin))
        assertFalse(v.accepts(oldPin))
        assertEquals(0, eraser.calls)
    }

    @Test
    fun failedOrCancelledCredentialNeverReachesPinEntry() = runTest(main.dispatcher) {
        val (vm, controller, _) = lockVm(secure = true)
        vm.onForgot()
        vm.onCredentialResult(false)
        assertEquals(PinMode.FORGOT, vm.state.value.mode)
        assertTrue(vm.state.value.credentialFailed)
        vm.type(newPin)
        assertEquals(0, vm.state.value.entered)
        assertEquals(LockState.Locked, controller.state.value)
        vm.onCancelRecovery()
        assertEquals(PinMode.UNLOCK, vm.state.value.mode)
    }

    @Test
    fun credentialResultIsIgnoredUnlessRecoveryWasRequested() = runTest(main.dispatcher) {
        val (vm, controller, _) = lockVm(secure = true)
        vm.onCredentialResult(true) // arrives while still on the plain PIN screen
        assertEquals(PinMode.UNLOCK, vm.state.value.mode)
        assertEquals(LockState.Locked, controller.state.value)
    }

    @Test
    fun recoveryClearsLockoutFromTooManyWrongPins() = runTest(main.dispatcher) {
        val (vm, controller, v) = lockVm(secure = true)
        repeat(5) { vm.type("111112"); runCurrent() }
        assertTrue(v.remainingLockoutMs(clock.sample()) > 0)
        vm.onForgot()
        vm.onCredentialResult(true)
        vm.type(newPin); vm.type(newPin); runCurrent()
        assertEquals(LockState.Unlocked, controller.state.value)
        assertEquals(0L, v.remainingLockoutMs(clock.sample()))
    }

    // ---- TC-LOCK-11: no device lock => full delete with typed confirmation -------------------

    @Test
    fun deviceWithoutLockOffersOnlyTheTypedDeleteAndIgnoresCredentialResult() = runTest(main.dispatcher) {
        val (vm, controller, _) = lockVm(secure = false)
        vm.onForgot()
        assertFalse(vm.state.value.deviceSecure)
        vm.onCredentialResult(true)
        assertEquals(PinMode.FORGOT, vm.state.value.mode)
        assertEquals(LockState.Locked, controller.state.value)
    }

    @Test
    fun eraseRunsOnlyAfterTheExactWordIsTyped() = runTest(main.dispatcher) {
        val eraser = FakeEraser()
        val (vm, _, _) = lockVm(secure = false, eraser = eraser)
        vm.onForgot()
        vm.onEraseConfirmed("")
        vm.onEraseConfirmed("حذف")
        vm.onEraseConfirmed("delete")
        runCurrent()
        assertEquals(0, eraser.calls)
        vm.onEraseConfirmed(LockViewModel.ERASE_CONFIRMATION); runCurrent()
        assertEquals(1, eraser.calls)
    }

    @Test
    fun eraseIsNeverOfferedOnADeviceWithALockScreen() = runTest(main.dispatcher) {
        val eraser = FakeEraser()
        val (vm, _, _) = lockVm(secure = true, eraser = eraser)
        vm.onForgot()
        vm.onEraseConfirmed(LockViewModel.ERASE_CONFIRMATION); runCurrent()
        assertEquals(0, eraser.calls)
    }

    @Test
    fun failedEraseReportsAnErrorAndStaysOnTheScreen() = runTest(main.dispatcher) {
        val (vm, _, _) = lockVm(secure = false, eraser = FakeEraser(result = false))
        vm.onForgot()
        vm.onEraseConfirmed(LockViewModel.ERASE_CONFIRMATION); runCurrent()
        assertEquals(PinMode.FORGOT, vm.state.value.mode)
        assertEquals(PinError.STORAGE, vm.state.value.error)
        assertFalse(vm.state.value.busy)
    }

    @Test
    fun forgotIsOnlyReachableFromTheUnlockScreen() = runTest(main.dispatcher) {
        val controller = AppLockController(testVerifier(File(tmp.root, "none")), clock)
        val vm = LockViewModel(testVerifier(File(tmp.root, "none")), controller, clock, main.dispatcher, { false }, FakeEraser())
        vm.onForgot()
        assertEquals(PinMode.SETUP_ENTER, vm.state.value.mode)
    }

    // ---- TC-LOCK-12: timeout and screenshot key persist -------------------------------------

    @Test
    fun securitySettingsDefaultToImmediateRelockAndScreenPrivacyOn() = runTest(main.dispatcher) {
        val s = SecuritySettings(PreferenceDataStoreFactory.create(scope = backgroundScope) { File(tmp.root, "s.preferences_pb") })
        assertEquals(SecurityPrefs(relockTimeoutMs = 0, screenPrivacy = true), s.current())
    }

    // One write per DataStore file: DataStore cannot rename over an existing file on Windows hosts.
    @Test
    fun securitySettingsPersistTimeout() = runTest(main.dispatcher) {
        val s = SecuritySettings(PreferenceDataStoreFactory.create(scope = backgroundScope) { File(tmp.root, "s2.preferences_pb") })
        s.setRelockTimeout(SecurityPrefs.RELOCK_FIVE_MINUTES)
        assertEquals(SecurityPrefs(300_000, true), s.current())
    }

    @Test
    fun securitySettingsPersistScreenPrivacy() = runTest(main.dispatcher) {
        val s = SecuritySettings(PreferenceDataStoreFactory.create(scope = backgroundScope) { File(tmp.root, "s4.preferences_pb") })
        s.setScreenPrivacy(false)
        assertEquals(SecurityPrefs(0, false), s.current())
    }

    @Test
    fun arbitraryTimeoutValuesAreRejected() = runTest(main.dispatcher) {
        val s = SecuritySettings(PreferenceDataStoreFactory.create(scope = backgroundScope) { File(tmp.root, "s3.preferences_pb") })
        assertThrows(IllegalArgumentException::class.java) { kotlinx.coroutines.runBlocking { s.setRelockTimeout(12_345) } }
    }

    @Test
    fun controllerHonoursTheChosenTimeout() {
        val owner = object : androidx.lifecycle.LifecycleOwner {
            override val lifecycle = androidx.lifecycle.LifecycleRegistry.createUnsafe(this)
        }
        val controller = AppLockController(verifier(), clock).apply { onUnlocked(); relockTimeoutMs = SecurityPrefs.RELOCK_ONE_MINUTE }
        controller.onStop(owner); clock.advance(30_000); controller.onStart(owner)
        assertEquals(LockState.Unlocked, controller.state.value)
        controller.onStop(owner); clock.advance(60_000); controller.onStart(owner)
        assertEquals(LockState.Locked, controller.state.value)
    }
}
