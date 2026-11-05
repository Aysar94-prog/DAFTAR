package app.daftar.navigation

import app.daftar.domain.movement.Direction
import app.daftar.navigation.TopLevelDestination.DEBTS
import app.daftar.navigation.TopLevelDestination.DOCUMENTS
import app.daftar.navigation.TopLevelDestination.HOME
import app.daftar.navigation.TopLevelDestination.TRANSACTIONS
import app.daftar.navigation.TopLevelDestination.UPCOMING
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NavigationPolicyTest {

    private fun tab(t: TopLevelDestination) = Route.Tab(t)

    @Test
    fun startsAtHome() {
        assertEquals(listOf(tab(HOME)), AppBackStack().entries)
    }

    // M01-P01-T04: Back from a tab returns to Home, then leaves the app.
    @Test
    fun backFromTabGoesHomeThenExits() {
        val stack = AppBackStack()
        stack.select(DEBTS)
        assertEquals(listOf(tab(HOME), tab(DEBTS)), stack.entries)
        assertTrue(stack.back())
        assertEquals(tab(HOME), stack.current)
        assertFalse(stack.back())
    }

    @Test
    fun switchingTabsNeverStacksMoreThanOneTabAboveHome() {
        val stack = AppBackStack()
        stack.select(UPCOMING); stack.select(DOCUMENTS); stack.select(DEBTS)
        assertEquals(listOf(tab(HOME), tab(DEBTS)), stack.entries)
        stack.select(HOME)
        assertEquals(listOf(tab(HOME)), stack.entries)
    }

    @Test
    fun pushedScreensPopBeforeTabsAndTabSwitchClearsThem() {
        val stack = AppBackStack()
        stack.select(TRANSACTIONS)
        stack.push(Route.MovementDetail("m1"))
        stack.push(Route.EditMovement("m1"))
        assertEquals(TRANSACTIONS, stack.currentTab)
        assertFalse(stack.isOnTab)
        assertTrue(stack.back())
        assertEquals(Route.MovementDetail("m1"), stack.current)
        stack.select(DEBTS)
        assertEquals(listOf(tab(HOME), tab(DEBTS)), stack.entries)
    }

    @Test
    fun pushingTheSameScreenTwiceDoesNotStack() {
        val stack = AppBackStack()
        stack.push(Route.AddMovement(Direction.OUT))
        stack.push(Route.AddMovement(Direction.OUT))
        assertEquals(2, stack.entries.size)
    }

    @Test fun shortcutReturnsHomeFromAnotherTabAndDoesNotStackRepeatedRequests() {
        val stack = AppBackStack()
        stack.select(TRANSACTIONS)
        repeat(3) { stack.openExpenseShortcut() }
        assertEquals(2, stack.entries.size)
        assertEquals(Direction.OUT, (stack.current as Route.AddMovement).direction)
        assertTrue(stack.back())
        assertEquals(tab(HOME), stack.current)
    }

    @Test fun shortcutReusesExpenseRouteUnderAnotherScreen() {
        val stack = AppBackStack()
        val expense = Route.AddMovement(Direction.OUT)
        stack.push(expense)
        stack.push(Route.DocumentDetail("attachment"))
        stack.openExpenseShortcut()
        assertEquals(listOf(tab(HOME), expense), stack.entries)
    }

    @Test
    fun restoredStackIsSanitized() {
        assertEquals(listOf(tab(HOME), tab(DOCUMENTS)), AppBackStack(listOf(tab(DOCUMENTS))).entries)
        assertEquals(listOf(tab(HOME)), AppBackStack(emptyList()).entries)
        assertEquals(listOf(tab(HOME), tab(TRANSACTIONS), Route.MovementDetail("x")),
            AppBackStack(listOf(tab(HOME), tab(TRANSACTIONS), Route.MovementDetail("x"))).entries)
    }

    // M01-P01-T04: an unknown destination value in an Intent is ignored.
    @Test
    fun onlyWhitelistedDestinationsAreAccepted() {
        assertEquals(PendingDestination.ADD_EXPENSE, PendingDestination.fromIntentValue("add_expense"))
        assertEquals(PendingDestination.ADD_EXPENSE, PendingDestination.fromIntentValue(" add_expense "))
        assertNull(PendingDestination.fromIntentValue("ADD_EXPENSE"))
        assertNull(PendingDestination.fromIntentValue("delete_all"))
        assertNull(PendingDestination.fromIntentValue("add_expense?amount=500"))
        assertNull(PendingDestination.fromIntentValue(null))
    }
}
