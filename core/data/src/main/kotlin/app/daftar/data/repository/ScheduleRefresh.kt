package app.daftar.data.repository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
/** A clock/zone/date change invalidates derived views even when no financial row changed. */
object ScheduleRefresh {
    private val revision = MutableStateFlow(0L)
    val changes = revision.asStateFlow()
    fun request() { revision.update { it + 1 } }
}
