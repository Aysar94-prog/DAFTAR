package app.daftar.lock

import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import app.daftar.data.security.LockClock
import app.daftar.data.security.PinOptOut
import app.daftar.data.security.PinVerifier
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Process-wide lock owner (M01-P02-T02). Observes the process lifecycle: when the app returns to
 * the foreground after [relockTimeoutMs] in the background it locks again. Because the controller
 * lives for the process, a new process (after being killed) always starts locked.
 *
 * Relock timeout default is immediate (OQ-12); configurable in M06-P02.
 */
class AppLockController(
    private val verifier: PinVerifier,
    private val clock: LockClock,
    var relockTimeoutMs: Long = 0,
    private val optOut: PinOptOut = PinOptOut(),
) : DefaultLifecycleObserver {

    // The PIN is optional: a user who skipped setup starts (and stays) unlocked until they enable one.
    private val _state = MutableStateFlow(
        when {
            verifier.isEnrolled() -> LockState.Locked
            optOut.isSkipped() -> LockState.Unlocked
            else -> LockState.NeedsEnrollment
        },
    )
    val state: StateFlow<LockState> = _state.asStateFlow()

    private var backgroundedAtElapsed: Long? = null
    private var skipNextRelock = false

    fun onPinEnrolled() {
        optOut.clear()
        _state.value = LockState.Unlocked
    }

    /** First-run "skip": no PIN, remembered so later launches open directly. */
    fun onPinSkipped() {
        if (_state.value != LockState.NeedsEnrollment) return
        optOut.skip()
        _state.value = LockState.Unlocked
    }

    fun onUnlocked() {
        if (_state.value == LockState.Locked) _state.value = LockState.Unlocked
    }

    fun lockNow() {
        if (_state.value == LockState.Unlocked && verifier.isEnrolled()) _state.value = LockState.Locked
    }

    /**
     * Call immediately before the app itself opens an external activity it will return from
     * (camera, document picker, system share), so that returning does not demand the PIN again.
     */
    fun allowOneExternalActivity() {
        skipNextRelock = true
    }

    override fun onStop(owner: LifecycleOwner) {
        backgroundedAtElapsed = clock.sample().elapsedMs
    }

    override fun onStart(owner: LifecycleOwner) {
        val since = backgroundedAtElapsed ?: return
        backgroundedAtElapsed = null
        if (skipNextRelock) {
            skipNextRelock = false
            return
        }
        if (clock.sample().elapsedMs - since >= relockTimeoutMs) lockNow()
    }
}
