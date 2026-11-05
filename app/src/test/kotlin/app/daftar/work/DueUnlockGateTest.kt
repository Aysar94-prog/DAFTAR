package app.daftar.work
import app.daftar.root.DueUnlockGate
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test
@OptIn(ExperimentalCoroutinesApi::class)
class DueUnlockGateTest {
    @Test fun timeoutShowsPendingButDoesNotCancelFinancialWork() = runTest {
        val gate=DueUnlockGate(backgroundScope); var committed=false
        val opened=async { gate.prepare { delay(1000); committed=true } }
        runCurrent(); advanceTimeBy(500); runCurrent()
        assertTrue(opened.isCompleted); assertTrue(gate.pending.value); assertFalse(committed)
        advanceTimeBy(500); runCurrent()
        assertTrue(committed); assertFalse(gate.pending.value)
    }
    @Test fun fastReconciliationFinishesBeforeTotalsWithoutPending() = runTest {
        val gate=DueUnlockGate(backgroundScope); var committed=false
        val opened=async { gate.prepare { delay(100); committed=true } }
        runCurrent(); advanceTimeBy(100); runCurrent()
        assertTrue(opened.isCompleted); assertTrue(committed); assertFalse(gate.pending.value)
    }
}
