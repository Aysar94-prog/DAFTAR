package app.daftar

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import app.daftar.navigation.PendingDestination
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Activity-level pending external destination. It is persisted in [SavedStateHandle] (not the
 * Intent) so it survives process recreation, is consumed exactly once after unlock, and is
 * discarded if the user cancels the lock screen (05 §8).
 */
class AppViewModel(private val savedState: SavedStateHandle) : ViewModel() {

    private val _pendingDestination = MutableStateFlow(
        savedState.get<String>(KEY_PENDING)?.let { name -> PendingDestination.entries.firstOrNull { it.name == name } },
    )
    val pendingDestination: StateFlow<PendingDestination?> = _pendingDestination.asStateFlow()

    /** Records a whitelisted external request; anything unknown is ignored. */
    val pendingCheckId: String? get() = savedState["pending_check_id"]
    fun onExternalRequest(intentValue: String?, checkId: String? = null) {
        val destination = PendingDestination.fromIntentValue(intentValue) ?: return
        if (destination == PendingDestination.CHECK_DETAIL && (checkId == null || !checkId.matches(Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")))) return
        savedState["pending_check_id"] = if (destination == PendingDestination.CHECK_DETAIL) checkId else null
        savedState[KEY_PENDING] = destination.name
        _pendingDestination.value = destination
    }

    /** Returns the pending destination once and clears it. */
    fun consumePendingDestination(): PendingDestination? {
        val value = _pendingDestination.value ?: return null
        discardPendingDestination()
        return value
    }

    /** Drops any pending destination (lock screen cancelled or unlock abandoned). */
    fun discardPendingDestination() {
        savedState["pending_check_id"] = null
        savedState[KEY_PENDING] = null
        _pendingDestination.value = null
    }

    private companion object {
        const val KEY_PENDING = "pending_destination"
    }
}
