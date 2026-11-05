package app.daftar.lock

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.daftar.data.security.LockClock
import app.daftar.data.security.PinPolicy
import app.daftar.data.security.PinVerifier
import app.daftar.data.security.SecureResult
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class PinMode {
    SETUP_ENTER, SETUP_CONFIRM, UNLOCK,
    /** SCR-39: forgotten PIN — device-credential or full-delete path, no keypad. */
    FORGOT,
    /** SCR-39 after the device lock was confirmed: choose a new PIN. */
    RECOVER_ENTER, RECOVER_CONFIRM,
    /** SCR-38 change PIN while unlocked: current PIN, then new PIN twice (see [ChangePinViewModel]). */
    CHANGE_CURRENT, CHANGE_ENTER, CHANGE_CONFIRM,
}

enum class PinError { WEAK_SEQUENCE, WEAK_REPEATED, WEAK_COMMON, MISMATCH, WRONG, STORAGE }

/** UI state never contains the PIN itself — only how many digits have been entered. */
data class PinUiState(
    val mode: PinMode,
    val entered: Int = 0,
    val error: PinError? = null,
    val attemptsBeforeLockout: Int? = null,
    val lockoutRemainingMs: Long = 0,
    val busy: Boolean = false,
    /** FORGOT only: the device has a secure lock screen, so recovery does not delete data. */
    val deviceSecure: Boolean = false,
    /** FORGOT only: the credential prompt failed or was cancelled. */
    val credentialFailed: Boolean = false,
)

/**
 * PIN enrollment and unlock (SCR-01, SCR-03). PBKDF2 runs off the main thread on
 * [workDispatcher]. Success hands control to [AppLockController]; this ViewModel holds no
 * financial data.
 */
@HiltViewModel
class LockViewModel internal constructor(
    private val verifier: PinVerifier,
    private val controller: AppLockController,
    private val clock: LockClock,
    private val workDispatcher: CoroutineDispatcher,
    private val deviceSecurity: DeviceSecurity = DeviceSecurity { false },
    private val eraser: DataEraser = DataEraser { false },
) : ViewModel() {

    @Inject
    constructor(
        verifier: PinVerifier,
        controller: AppLockController,
        clock: LockClock,
        deviceSecurity: DeviceSecurity,
        eraser: DataEraser,
    ) : this(verifier, controller, clock, Dispatchers.Default, deviceSecurity, eraser)

    private val _state = MutableStateFlow(
        PinUiState(mode = if (verifier.isEnrolled()) PinMode.UNLOCK else PinMode.SETUP_ENTER),
    )
    val state: StateFlow<PinUiState> = _state.asStateFlow()

    private val digits = StringBuilder()
    private var firstEntry: String? = null
    private var countdown: Job? = null

    init {
        if (_state.value.mode == PinMode.UNLOCK) refreshLockout()
    }

    fun onDigit(d: Char) {
        val s = _state.value
        if (s.busy || s.mode == PinMode.FORGOT || s.mode in CHANGE_MODES || s.lockoutRemainingMs > 0 || d !in '0'..'9' || digits.length >= PinPolicy.LENGTH) return
        digits.append(d)
        _state.update { it.copy(entered = digits.length, error = if (digits.length == 1) null else it.error) }
        if (digits.length == PinPolicy.LENGTH) submit()
    }

    fun onBackspace() {
        if (_state.value.busy || digits.isEmpty()) return
        digits.deleteCharAt(digits.lastIndex)
        _state.update { it.copy(entered = digits.length) }
    }

    private fun takeDigits(): String = digits.toString().also {
        digits.setLength(0)
        _state.update { s -> s.copy(entered = 0) }
    }

    private fun submit() {
        val pin = takeDigits()
        when (_state.value.mode) {
            PinMode.SETUP_ENTER -> onSetupEnter(pin, PinMode.SETUP_CONFIRM)
            PinMode.SETUP_CONFIRM -> onSetupConfirm(pin, PinMode.SETUP_ENTER)
            PinMode.RECOVER_ENTER -> onSetupEnter(pin, PinMode.RECOVER_CONFIRM)
            PinMode.RECOVER_CONFIRM -> onSetupConfirm(pin, PinMode.RECOVER_ENTER)
            PinMode.UNLOCK -> onUnlock(pin)
            PinMode.FORGOT, PinMode.CHANGE_CURRENT, PinMode.CHANGE_ENTER, PinMode.CHANGE_CONFIRM -> Unit
        }
    }

    /**
     * The lock screen was opened while a PIN exists but this ViewModel still shows a setup mode
     * (the PIN was skipped at first run and enabled later from Settings): show UNLOCK.
     */
    fun syncWithEnrollment() {
        val s = _state.value
        if (s.busy || s.mode !in SETUP_MODES || !verifier.isEnrolled()) return
        digits.setLength(0)
        firstEntry = null
        _state.value = PinUiState(mode = PinMode.UNLOCK)
        refreshLockout()
    }

    /** First-run "skip" (PIN is optional): only from the very first PIN screen, never during recovery. */
    fun onSkip() {
        val s = _state.value
        if (s.mode != PinMode.SETUP_ENTER || s.busy || verifier.isEnrolled()) return
        digits.setLength(0)
        firstEntry = null
        controller.onPinSkipped()
    }

    /** "Forgot PIN" (SCR-39). Nothing here is persisted: a process restart returns to the PIN screen. */
    fun onForgot() {
        if (_state.value.mode != PinMode.UNLOCK || _state.value.busy) return
        digits.setLength(0)
        countdown?.cancel()
        _state.value = PinUiState(mode = PinMode.FORGOT, deviceSecure = deviceSecurity.isSecure())
    }

    fun onCancelRecovery() {
        if (_state.value.mode !in RECOVERY_MODES || _state.value.busy) return
        digits.setLength(0)
        firstEntry = null
        _state.value = PinUiState(mode = PinMode.UNLOCK)
        refreshLockout()
    }

    /** Result of the device-credential prompt; only an explicit success opens the new-PIN step. */
    fun onCredentialResult(success: Boolean) {
        if (_state.value.mode != PinMode.FORGOT || !_state.value.deviceSecure) return
        _state.value = if (success) PinUiState(mode = PinMode.RECOVER_ENTER) else _state.value.copy(credentialFailed = true)
    }

    /** Full delete for a device without a lock screen; requires the exact typed word (OQ-03). */
    fun onEraseConfirmed(typed: String) {
        val s = _state.value
        if (s.mode != PinMode.FORGOT || s.deviceSecure || s.busy || typed.trim() != ERASE_CONFIRMATION) return
        _state.update { it.copy(busy = true) }
        viewModelScope.launch {
            val ok = withContext(workDispatcher) { eraser.erase() }
            if (!ok) _state.update { it.copy(busy = false, error = PinError.STORAGE) }
        }
    }

    private fun onSetupEnter(pin: String, confirmMode: PinMode) {
        val weakness = PinPolicy.weakness(pin)
        if (weakness != null) {
            _state.update {
                it.copy(
                    error = when (weakness) {
                        PinPolicy.Weakness.ALL_SAME -> PinError.WEAK_REPEATED
                        PinPolicy.Weakness.SEQUENCE -> PinError.WEAK_SEQUENCE
                        else -> PinError.WEAK_COMMON
                    },
                )
            }
            return
        }
        firstEntry = pin
        _state.update { it.copy(mode = confirmMode, error = null) }
    }

    private fun onSetupConfirm(pin: String, enterMode: PinMode) {
        val first = firstEntry
        if (first == null || first != pin) {
            firstEntry = null
            _state.update { it.copy(mode = enterMode, error = PinError.MISMATCH) }
            return
        }
        _state.update { it.copy(busy = true) }
        viewModelScope.launch {
            val result = withContext(workDispatcher) { verifier.enroll(pin.toCharArray()) }
            firstEntry = null
            if (result is SecureResult.Success) {
                // This ViewModel outlives the unlock (activity scope): the next lock must show UNLOCK.
                _state.value = PinUiState(mode = PinMode.UNLOCK)
                controller.onPinEnrolled()
            } else {
                _state.update { it.copy(busy = false, mode = enterMode, error = PinError.STORAGE) }
            }
        }
    }

    private fun onUnlock(pin: String) {
        _state.update { it.copy(busy = true) }
        viewModelScope.launch {
            val result = withContext(workDispatcher) {
                val tracing = android.os.Build.VERSION.SDK_INT >= 29 && android.os.Trace.isEnabled()
                if (tracing) android.os.Trace.beginSection("daftar_pin_verify")
                try { verifier.verify(pin.toCharArray(), clock.sample()) }
                finally { if (tracing) android.os.Trace.endSection() }
            }
            when (result) {
                PinVerifier.Result.Success -> {
                    app.daftar.performance.PerformanceTrace.beginUnlock()
                    _state.value = PinUiState(mode = PinMode.UNLOCK) // clean state for the next relock
                    controller.onUnlocked()
                }
                is PinVerifier.Result.Wrong -> {
                    _state.update {
                        it.copy(busy = false, error = PinError.WRONG, attemptsBeforeLockout = result.attemptsBeforeLockout)
                    }
                    if (result.lockoutMs > 0) refreshLockout()
                }
                is PinVerifier.Result.LockedOut -> {
                    _state.update { it.copy(busy = false) }
                    refreshLockout()
                }
                is PinVerifier.Result.Error -> _state.update { it.copy(busy = false, error = PinError.STORAGE) }
            }
        }
    }

    companion object {
        /** The word the user types to confirm deleting everything (SCR-39). */
        const val ERASE_CONFIRMATION = "احذف"
        private val SETUP_MODES = setOf(PinMode.SETUP_ENTER, PinMode.SETUP_CONFIRM)
        private val CHANGE_MODES = setOf(PinMode.CHANGE_CURRENT, PinMode.CHANGE_ENTER, PinMode.CHANGE_CONFIRM)
        private val RECOVERY_MODES = setOf(PinMode.FORGOT, PinMode.RECOVER_ENTER, PinMode.RECOVER_CONFIRM)
    }

    private fun refreshLockout() {
        countdown?.cancel()
        countdown = viewModelScope.launch {
            while (isActive) {
                val remaining = verifier.remainingLockoutMs(clock.sample())
                _state.update { it.copy(lockoutRemainingMs = remaining) }
                if (remaining <= 0) break
                delay(minOf(1_000L, remaining))
            }
        }
    }
}
