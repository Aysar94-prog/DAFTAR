package app.daftar.feature.dashboard

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.daftar.data.repository.DashboardSnapshot
import app.daftar.domain.metrics.DashboardHorizon
import app.daftar.domain.money.Currency
import app.daftar.root.LedgerGraph
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/** 05 SCR-05: one immutable view state; the selected currency falls back to the default one. */
data class DashboardState(
    val snapshot: DashboardSnapshot? = null,
    val chosen: Currency? = null,
    val error: Boolean = false,
    /** Bumped by "إعادة المحاولة" to re-subscribe to the database flows. */
    val attempt: Int = 0,
) {
    val currency: Currency get() = chosen ?: snapshot?.defaultCurrency ?: Currency.JOD
}

@HiltViewModel
class DashboardViewModel @Inject constructor(private val graph: LedgerGraph, private val saved: SavedStateHandle) : ViewModel() {

    /** The dashboard's "today" (02 §14: never LocalDate.now() in UI code). */
    val today: java.time.LocalDate get() = graph.clock.today()

    val horizon: StateFlow<DashboardHorizon> = saved.getStateFlow(KEY_HORIZON, DashboardHorizon.MONTH_END.name)
        .map { runCatching { DashboardHorizon.valueOf(it) }.getOrDefault(DashboardHorizon.MONTH_END) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, DashboardHorizon.MONTH_END)
    val includeFutureInMonth: StateFlow<Boolean> = saved.getStateFlow(KEY_INCLUDE_FUTURE, false)

    private val chosen = MutableStateFlow(Currency.fromCode(saved.get<String>(KEY_CURRENCY).orEmpty()))
    private val attempt = MutableStateFlow(0)

    @OptIn(ExperimentalCoroutinesApi::class)
    val state: StateFlow<DashboardState> = combine(horizon, chosen, attempt) { horizon, currency, attempt ->
        Triple(horizon, currency, attempt)
    }.flatMapLatest { (horizon, currency, attempt) ->
        graph.dashboard.observe(horizon)
            .map { DashboardState(snapshot = it, chosen = currency, attempt = attempt) }
            .catch { emit(DashboardState(chosen = currency, error = true, attempt = attempt)) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DashboardState())

    fun setHorizon(value: DashboardHorizon) {
        saved[KEY_HORIZON] = value.name
    }

    fun setIncludeFutureInMonth(value: Boolean) { saved[KEY_INCLUDE_FUTURE] = value }

    fun chooseCurrency(code: String) {
        val currency = Currency.fromCode(code) ?: return
        saved[KEY_CURRENCY] = code
        chosen.value = currency
    }

    fun retry() {
        attempt.value += 1
    }

    private companion object {
        const val KEY_HORIZON = "dash_horizon"
        const val KEY_CURRENCY = "dash_currency"
        const val KEY_INCLUDE_FUTURE = "dash_include_future_month"
    }
}
