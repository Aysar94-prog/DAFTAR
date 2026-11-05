package app.daftar.lock

import app.daftar.testing.MainDispatcherRule
import java.io.File
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class LockViewModelTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @get:Rule
    val main = MainDispatcherRule(UnconfinedTestDispatcher())

    private val clock = TestLockClock()

    private fun setup(enrolledPin: String? = null): Pair<LockViewModel, AppLockController> {
        val file = File(tmp.root, "pin")
        if (enrolledPin != null) testVerifier(file).enroll(enrolledPin.toCharArray())
        val verifier = testVerifier(file)
        val controller = AppLockController(verifier, clock)
        return LockViewModel(verifier, controller, clock, main.dispatcher) to controller
    }

    private fun LockViewModel.type(pin: String) = pin.forEach(::onDigit)

    @Test
    fun weakPinIsRejectedAtSetup() = runTest(main.dispatcher) {
        val (vm, _) = setup()
        vm.type("123456")
        assertEquals(PinError.WEAK_SEQUENCE, vm.state.value.error)
        assertEquals(PinMode.SETUP_ENTER, vm.state.value.mode)
        vm.type("000000")
        assertEquals(PinError.WEAK_REPEATED, vm.state.value.error)
    }

    @Test
    fun mismatchedConfirmationRestartsSetup() = runTest(main.dispatcher) {
        val (vm, controller) = setup()
        vm.type("482916")
        assertEquals(PinMode.SETUP_CONFIRM, vm.state.value.mode)
        vm.type("482917")
        assertEquals(PinMode.SETUP_ENTER, vm.state.value.mode)
        assertEquals(PinError.MISMATCH, vm.state.value.error)
        assertEquals(LockState.NeedsEnrollment, controller.state.value)
    }

    // TC-LOCK-01: first-time setup enrolls and unlocks.
    @Test
    fun matchingConfirmationEnrollsAndUnlocks() = runTest(main.dispatcher) {
        val (vm, controller) = setup()
        vm.type("482916"); vm.type("482916")
        runCurrent()
        assertEquals(LockState.Unlocked, controller.state.value)
    }

    // Regression (found on device): the activity-scoped ViewModel must show UNLOCK on the next lock.
    @Test
    fun afterEnrollmentAndAfterUnlockTheNextLockShowsUnlockMode() = runTest(main.dispatcher) {
        val (vm, controller) = setup()
        vm.type("482916"); vm.type("482916")
        runCurrent()
        assertEquals(PinMode.UNLOCK, vm.state.value.mode)
        controller.lockNow()
        vm.type("111112"); runCurrent()
        vm.type("482916"); runCurrent()
        assertEquals(LockState.Unlocked, controller.state.value)
        assertEquals(PinUiState(mode = PinMode.UNLOCK), vm.state.value)
    }

    // TC-LOCK-02 / 03
    @Test
    fun unlockWithCorrectAndWrongPin() = runTest(main.dispatcher) {
        val (vm, controller) = setup(enrolledPin = "482916")
        assertEquals(PinMode.UNLOCK, vm.state.value.mode)
        vm.type("111112")
        runCurrent()
        assertEquals(PinError.WRONG, vm.state.value.error)
        assertEquals(4, vm.state.value.attemptsBeforeLockout)
        assertEquals(LockState.Locked, controller.state.value)
        vm.type("482916")
        runCurrent()
        assertEquals(LockState.Unlocked, controller.state.value)
    }

    // TC-LOCK-04 (unit part): five failures block input with a countdown.
    @Test
    fun fiveFailuresBlockInput() = runTest(main.dispatcher) {
        val (vm, controller) = setup(enrolledPin = "482916")
        repeat(5) { vm.type("111112"); runCurrent() }
        assertTrue(vm.state.value.lockoutRemainingMs > 0)
        vm.type("482916")
        assertEquals(0, vm.state.value.entered)
        assertEquals(LockState.Locked, controller.state.value)
        // End the countdown: move past the 30 s lockout so the ticker loop finishes.
        clock.advance(31_000)
        advanceTimeBy(2_000)
        assertEquals(0L, vm.state.value.lockoutRemainingMs)
    }

    @Test
    fun uiStateNeverContainsThePin() = runTest(main.dispatcher) {
        val (vm, _) = setup(enrolledPin = "482916")
        vm.type("4829")
        val rendered = vm.state.value.toString()
        assertFalse(rendered.contains("4829"))
        assertEquals(4, vm.state.value.entered)
        vm.onBackspace()
        assertEquals(3, vm.state.value.entered)
        assertNull(vm.state.value.error)
    }
}
