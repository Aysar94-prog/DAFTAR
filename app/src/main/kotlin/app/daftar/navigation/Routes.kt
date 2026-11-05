package app.daftar.navigation

import app.daftar.domain.movement.Direction

/** Every destination in the unlocked app (05 §4.1). Only fixed values — no financial data in routes. */
sealed interface Route {
    data class Tab(val tab: TopLevelDestination) : Route
    data class AddMovement(val direction: Direction, val instance: String = java.util.UUID.randomUUID().toString()) : Route
    data class EditMovement(val movementId: String) : Route
    data class MovementDetail(val movementId: String) : Route
    data object DeletedMovements : Route
    data object Export : Route
    data object Restore : Route
    data object Settings : Route
    data object Schedules : Route
    data object Currencies : Route
    data class DocumentDetail(val documentId:String) : Route
    data class DocumentImport(val instance:String=java.util.UUID.randomUUID().toString()) : Route
    data object Categories : Route
    data object AddObligation : Route
    /** [pay] opens the payment sheet straight away (swipe on SCR-11). */
    data class ObligationDetail(val obligationId: String, val pay: Boolean = false) : Route
    data object ObligationArchive : Route
    data object Reports : Route
    data class ReportReview(val start:String,val end:String,val currency:String) : Route
    data object CheckReview : Route
    data object ReminderSettings : Route
    data object Security : Route
    data object ChangePin : Route
    data object AddDebt : Route
    data class DebtDetail(val debtId: String, val apply: Boolean = false) : Route
    data class Checks(val drafts: Boolean = false) : Route
    data class CheckForm(val checkId: String? = null, val instance: String = java.util.UUID.randomUUID().toString()) : Route
    data class CheckDetail(val checkId: String) : Route
    data class CheckLink(val debtId: String? = null, val checkId: String? = null, val instance: String = java.util.UUID.randomUUID().toString()) : Route
}

/**
 * Back-stack policy: Home is always the root tab; selecting a tab shows it above Home and drops any
 * pushed screens; Back pops pushed screens first, then returns to Home, then leaves the app.
 * Pure Kotlin so it is unit-testable.
 */
class AppBackStack(initial: List<Route> = listOf(Route.Tab(TopLevelDestination.HOME))) {

    private val stack = ArrayDeque(sanitize(initial))

    val entries: List<Route> get() = stack.toList()
    val current: Route get() = stack.last()

    /** The tab under any pushed screens. */
    val currentTab: TopLevelDestination get() = stack.last { it is Route.Tab }.let { (it as Route.Tab).tab }

    val isOnTab: Boolean get() = current is Route.Tab

    fun select(tab: TopLevelDestination) {
        stack.clear()
        stack.addLast(Route.Tab(TopLevelDestination.HOME))
        if (tab != TopLevelDestination.HOME) stack.addLast(Route.Tab(tab))
    }

    /** Opens a screen above the current one; opening the screen that is already on top is a no-op. */
    fun push(route: Route) {
        require(route !is Route.Tab) { "use select() for tabs" }
        val current = stack.last()
        if (current is Route.AddMovement && route is Route.AddMovement && current.direction == route.direction) return
        if (stack.last() != route) stack.addLast(route)
    }

    /** Reuse an unfinished expense, otherwise open one above Home; shortcut Back always has a safe destination. */
    fun openExpenseShortcut() {
        val expense = stack.lastOrNull { it is Route.AddMovement && it.direction == Direction.OUT }
            ?: Route.AddMovement(Direction.OUT)
        select(TopLevelDestination.HOME)
        push(expense)
    }

    /** Replaces the top screen (e.g. form -> detail after saving). */
    fun replaceTop(route: Route) {
        if (stack.last() !is Route.Tab) stack.removeLast()
        push(route)
    }

    /** Returns true if Back was handled in-app; false means the activity should finish. */
    fun back(): Boolean {
        if (stack.size <= 1) return false
        stack.removeLast()
        return true
    }

    private companion object {
        fun sanitize(initial: List<Route>): List<Route> {
            val tab = initial.lastOrNull { it is Route.Tab } as Route.Tab?
            val base = if (tab == null || tab.tab == TopLevelDestination.HOME) listOf<Route>(Route.Tab(TopLevelDestination.HOME))
            else listOf(Route.Tab(TopLevelDestination.HOME), tab)
            return base + initial.dropWhile { it is Route.Tab }.filter { it !is Route.Tab }
        }
    }
}
