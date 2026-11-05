package app.daftar.lock

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.daftar.data.security.LockClock
import app.daftar.data.security.PinPolicy
import app.daftar.data.security.PinOptOut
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

/**
 * Change PIN from SCR-38 (TC-LOCK-09): the current PIN is verified through [PinVerifier] (so wrong
 * attempts count toward the same persisted lockout), then a new PIN is entered twice and
 * enrolled. The PIN is never held in state; only the digit count is.
 */
@HiltViewModel
class ChangePinViewModel internal constructor(
    private val verifier: PinVerifier,
    private val clock: LockClock,
    private val workDispatcher: CoroutineDispatcher,
    private val optOut: PinOptOut = PinOptOut(),
) : ViewModel() {

    @Inject
    constructor(verifier: PinVerifier, clock: LockClock, optOut: PinOptOut) : this(verifier, clock, Dispatchers.Default, optOut)

    /** With no PIN yet (skipped at setup) this screen enables one: no current PIN to verify. */
    private fun startMode() = if (verifier.isEnrolled()) PinMode.CHANGE_CURRENT else PinMode.CHANGE_ENTER

    private val _state = MutableStateFlow(PinUiState(mode = startMode()))
    val state: StateFlow<PinUiState> = _state.asStateFlow()

    private val _done = MutableStateFlow(false)
    val done: StateFlow<Boolean> = _done.asStateFlow()

    private val digits = StringBuilder()
    private var firstEntry: String? = null
    private var countdown: Job? = null

    init {
        refreshLockout()
    }

    fun onDigit(d: Char) {
        val s = _state.value
        if (s.busy || s.lockoutRemainingMs > 0 || _done.value || d !in '0'..'9' || digits.length >= PinPolicy.LENGTH) return
        digits.append(d)
        _state.update { it.copy(entered = digits.length, error = if (digits.length == 1) null else it.error) }
        if (digits.length == PinPolicy.LENGTH) submit()
    }

    fun onBackspace() {
        if (_state.value.busy || digits.isEmpty()) return
        digits.deleteCharAt(digits.lastIndex)
        _state.update { it.copy(entered = digits.length) }
    }

    /** Called when the screen leaves composition (also on relock): nothing verified survives. */
    fun reset() {
        digits.setLength(0)
        firstEntry = null
        _done.value = false
        _state.value = PinUiState(mode = startMode())
        refreshLockout()
    }

    private fun submit() {
        val pin = digits.toString()
        digits.setLength(0)
        _state.update { it.copy(entered = 0) }
        when (_state.value.mode) {
            PinMode.CHANGE_CURRENT -> verifyCurrent(pin)
            PinMode.CHANGE_ENTER -> onNew(pin)
            PinMode.CHANGE_CONFIRM -> onConfirm(pin)
            else -> Unit
        }
    }

    private fun verifyCurrent(pin: String) {
        _state.update { it.copy(busy = true) }
        viewModelScope.launch {
            when (val result = withContext(workDispatcher) { verifier.verify(pin.toCharArray(), clock.sample()) }) {
                PinVerifier.Result.Success -> _state.value = PinUiState(mode = PinMode.CHANGE_ENTER)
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

    private fun onNew(pin: String) {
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
        _state.update { it.copy(mode = PinMode.CHANGE_CONFIRM, error = null) }
    }

    private fun onConfirm(pin: String) {
        val first = firstEntry
        if (first == null || first != pin) {
            firstEntry = null
            _state.update { it.copy(mode = PinMode.CHANGE_ENTER, error = PinError.MISMATCH) }
            return
        }
        _state.update { it.copy(busy = true) }
        viewModelScope.launch {
            val result = withContext(workDispatcher) { verifier.enroll(pin.toCharArray()) }
            firstEntry = null
            if (result is SecureResult.Success) {
                optOut.clear()
                _state.value = PinUiState(mode = PinMode.CHANGE_CURRENT)
                _done.value = true
            } else {
                _state.update { it.copy(busy = false, mode = PinMode.CHANGE_ENTER, error = PinError.STORAGE) }
            }
        }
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
