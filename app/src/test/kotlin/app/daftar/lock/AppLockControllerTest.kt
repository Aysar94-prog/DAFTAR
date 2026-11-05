package app.daftar.lock

import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import app.daftar.data.security.PinOptOut
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AppLockControllerTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val owner = object : LifecycleOwner {
        override val lifecycle = LifecycleRegistry.createUnsafe(this)
    }
    private val clock = TestLockClock()

    private fun enrolledController(timeoutMs: Long = 0): AppLockController {
        val file = File(tmp.root, "pin")
        testVerifier(file).enroll("482916".toCharArray())
        return AppLockController(testVerifier(file), clock, timeoutMs)
    }

    @Test
    fun firstRunNeedsEnrollmentAndEnrollmentUnlocks() {
        val c = AppLockController(testVerifier(File(tmp.root, "pin")), clock)
        assertEquals(LockState.NeedsEnrollment, c.state.value)
        c.onPinEnrolled()
        assertEquals(LockState.Unlocked, c.state.value)
    }

    // A new process (= new controller) always starts locked when a PIN exists.
    @Test
    fun newProcessStartsLocked() {
        assertEquals(LockState.Locked, enrolledController().state.value)
    }

    @Test
    fun immediateTimeoutRelocksOnReturnFromBackground() {
        val c = enrolledController().apply { onUnlocked() }
        c.onStop(owner)
        clock.advance(500)
        c.onStart(owner)
        assertEquals(LockState.Locked, c.state.value)
    }

    @Test
    fun withinTimeoutStaysUnlockedAfterItRelocks() {
        val c = enrolledController(timeoutMs = 60_000).apply { onUnlocked() }
        c.onStop(owner); clock.advance(59_000); c.onStart(owner)
        assertEquals(LockState.Unlocked, c.state.value)
        c.onStop(owner); clock.advance(60_000); c.onStart(owner)
        assertEquals(LockState.Locked, c.state.value)
    }

    @Test
    fun appInitiatedExternalActivitySkipsOneRelockOnly() {
        val c = enrolledController().apply { onUnlocked() }
        c.allowOneExternalActivity()
        c.onStop(owner); clock.advance(5_000); c.onStart(owner)
        assertEquals(LockState.Unlocked, c.state.value)
        c.onStop(owner); clock.advance(5_000); c.onStart(owner)
        assertEquals(LockState.Locked, c.state.value)
    }

    // The PIN is optional: skipping opens the app, never relocks, and later launches open directly.
    @Test
    fun skippedPinOpensAndNeverRelocks() {
        val optOut = PinOptOut(File(tmp.root, "pin_skipped"))
        val verifier = testVerifier(File(tmp.root, "pin"))
        val c = AppLockController(verifier, clock, optOut = optOut)
        c.onPinSkipped()
        assertEquals(LockState.Unlocked, c.state.value)
        c.onStop(owner); clock.advance(10_000); c.onStart(owner)
        c.lockNow()
        assertEquals(LockState.Unlocked, c.state.value)
        assertEquals(LockState.Unlocked, AppLockController(verifier, clock, optOut = PinOptOut(File(tmp.root, "pin_skipped"))).state.value)
    }

    @Test
    fun enablingPinLaterClearsSkipAndLocksAgain() {
        val optOut = PinOptOut(File(tmp.root, "pin_skipped"))
        val file = File(tmp.root, "pin")
        val c = AppLockController(testVerifier(file), clock, optOut = optOut)
        c.onPinSkipped()
        testVerifier(file).enroll("482916".toCharArray())
        c.onPinEnrolled()
        c.lockNow()
        assertEquals(LockState.Locked, c.state.value)
        assertEquals(false, optOut.isSkipped())
        assertEquals(LockState.Locked, AppLockController(testVerifier(file), clock, optOut = optOut).state.value)
    }

    @Test
    fun skipIsIgnoredOutsideFirstRun() {
        val c = enrolledController()
        c.onPinSkipped()
        assertEquals(LockState.Locked, c.state.value)
    }

    @Test
    fun startWithoutPriorStopDoesNotLock() {
        val c = enrolledController().apply { onUnlocked() }
        c.onStart(owner)
        assertEquals(LockState.Unlocked, c.state.value)
    }
}
