package app.daftar

import androidx.lifecycle.SavedStateHandle
import app.daftar.navigation.PendingDestination
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AppViewModelTest {

    @Test fun cancellingPendingShortcutDoesNotRestoreItIntoAnotherProcess() {
        val handle = SavedStateHandle()
        val vm = AppViewModel(handle)
        vm.onExternalRequest("add_expense")
        vm.discardPendingDestination()
        assertNull(AppViewModel(handle).pendingDestination.value)
    }

    @Test
    fun pendingDestinationIsConsumedExactlyOnce() {
        val vm = AppViewModel(SavedStateHandle())
        vm.onExternalRequest("add_expense")
        assertEquals(PendingDestination.ADD_EXPENSE, vm.consumePendingDestination())
        assertNull(vm.consumePendingDestination())
    }

    @Test
    fun unknownRequestsAreIgnored() {
        val vm = AppViewModel(SavedStateHandle())
        vm.onExternalRequest("wipe_data")
        assertNull(vm.pendingDestination.value)
    }

    @Test
    fun pendingDestinationSurvivesProcessRecreation() {
        val handle = SavedStateHandle()
        AppViewModel(handle).onExternalRequest("add_expense")
        val restored = AppViewModel(handle)
        assertEquals(PendingDestination.ADD_EXPENSE, restored.consumePendingDestination())
        assertNull(AppViewModel(handle).pendingDestination.value)
    }
}
