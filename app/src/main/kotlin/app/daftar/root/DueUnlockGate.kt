package app.daftar.root

import app.daftar.data.logging.SafeLog
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicInteger

/** Await at most 500 ms; the financial transaction lives in the process scope, not the UI timeout. */
class DueUnlockGate(private val scope: CoroutineScope) {
    private val mutex = Mutex()
    private val active = AtomicInteger()
    private val _pending = MutableStateFlow(false)
    val pending: StateFlow<Boolean> = _pending.asStateFlow()
    suspend fun prepare(reconcile: suspend () -> Unit) {
        active.incrementAndGet()
        val pass = scope.async {
            val success = try {
                mutex.withLock { reconcile() }; true
            } catch (e: CancellationException) { throw e }
              catch (e: Exception) { SafeLog.e("DueUnlockGate", "DUE_UNLOCK_FAILED", e); false }
            finally { active.decrementAndGet() }
            if (success && active.get() == 0) _pending.value = false
            success
        }
        val result = withTimeoutOrNull(500L) { pass.await() }
        _pending.value = result != true || active.get() > 0
        if (result == null) scope.launch { if (pass.await() && active.get() == 0) _pending.value = false }
    }
}
