package app.daftar

import androidx.lifecycle.SavedStateHandle
import app.cash.turbine.test
import app.daftar.navigation.PendingDestination
import app.daftar.testing.MainDispatcherRule
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

/** Example ViewModel flow test with Turbine + MainDispatcherRule (M01-P01-T05 pattern). */
class AppViewModelFlowTest {

    @get:Rule
    val mainDispatcher = MainDispatcherRule()

    @Test
    fun pendingDestinationFlowEmitsSetThenCleared() = runTest {
        val vm = AppViewModel(SavedStateHandle())
        vm.pendingDestination.test {
            assertNull(awaitItem())
            vm.onExternalRequest("add_expense")
            assertEquals(PendingDestination.ADD_EXPENSE, awaitItem())
            vm.consumePendingDestination()
            assertNull(awaitItem())
        }
    }
}
