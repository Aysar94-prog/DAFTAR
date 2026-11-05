package app.daftar.navigation

import android.content.Intent
import android.content.pm.ShortcutManager
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.AnnotatedString
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.daftar.AppViewModel
import app.daftar.MainActivity
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** M02-P04: launcher contract and external requests cross the production PIN gate. */
@RunWith(AndroidJUnit4::class)
class ShortcutFlowTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    @Before fun accessibility() { compose.enableAccessibilityChecks() }
    private val pin = "482916"
    private fun waitFor(tag: String) = compose.waitUntil(30_000) {
        compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
    }
    private fun digits(value: String = pin) = value.forEach { compose.onNodeWithTag("key_$it").performClick() }
    private fun onboard(skip: Boolean = false) {
        waitFor("screen_intro"); compose.onNodeWithText("ابدأ").performClick()
        waitFor("screen_pin_SETUP_ENTER")
        if (skip) compose.onNodeWithTag("pin_skip").performClick() else {
            digits(); waitFor("screen_pin_SETUP_CONFIRM"); digits()
        }
        app.daftar.test.chooseNewBook(compose, compose::waitUntil)
        waitFor("screen_currency_setup")
        compose.onNodeWithTag("currency_JOD").performClick()
        compose.onNodeWithTag("setup_finish").performClick(); waitFor("screen_HOME")
    }
    private fun request(value: String = "add_expense", forged: Boolean = false) {
        compose.activityRule.scenario.onActivity { activity ->
            activity.startActivity(Intent(activity, MainActivity::class.java).apply {
                action = Intent.ACTION_VIEW
                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                putExtra(PendingDestination.EXTRA_DESTINATION, value)
                if (forged) { putExtra("amount", "999999"); putExtra("direction", "IN"); putExtra("note", "untrusted") }
            })
        }
    }
    private fun lockAndRequest() {
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        Thread.sleep(1500) // Real ProcessLifecycleOwner's background dispatch.
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        waitFor("screen_pin_UNLOCK"); request()
    }
    private fun noFormBeforeUnlock() {
        compose.onNodeWithTag("screen_movement_form").assertDoesNotExist()
        compose.onNodeWithTag("amount_field").assertDoesNotExist()
        compose.onNodeWithTag("screen_HOME").assertDoesNotExist()
    }
    private fun expense() {
        waitFor("amount_field")
        compose.onNodeWithTag("direction_OUT").assertIsSelected()
        compose.onNodeWithTag("amount_field").assertIsFocused()
    }

    @Test fun installedLauncherShortcutTargetsThisVariantAndOpensExpenseWithoutPin() {
        onboard(skip = true)
        compose.activityRule.scenario.onActivity { activity ->
            val shortcut = activity.getSystemService(ShortcutManager::class.java).manifestShortcuts.single { it.id == "add_expense" }
            assertEquals("مصروف", shortcut.shortLabel.toString())
            assertEquals("إضافة مصروف", shortcut.longLabel.toString())
            val target = requireNotNull(shortcut.intents).single()
            assertEquals(activity.packageName, target.component!!.packageName)
            assertEquals(ExpenseShortcutActivity::class.java.name, target.component!!.className)
            assertEquals("add_expense", target.getStringExtra("destination"))
            assertFalse(target.hasExtra("amount"))
            activity.startActivity(Intent(target))
        }
        expense()
        compose.onNodeWithTag("form_close").performClick(); waitFor("screen_HOME")
    }

    @Test fun expiredSessionKeepsFormHiddenThroughWrongPinThenOpensOnce() {
        onboard(); lockAndRequest(); noFormBeforeUnlock()
        digits("111112")
        compose.waitUntil(30_000) { compose.onNodeWithTag("pin_message").fetchSemanticsNode().config.toString().contains("غير صحيح") }
        noFormBeforeUnlock(); digits(); expense()
        compose.onNodeWithTag("form_close").performClick(); waitFor("screen_HOME")
    }

    @Test fun repeatedWarmRequestsKeepEditsAndRefocusAmountWithoutStacking() {
        onboard(skip = true); request(); expense()
        compose.onNodeWithTag("amount_field").performTextInput("12.5")
        compose.onNodeWithTag("note_field").performScrollTo().performClick()
        repeat(3) { request() }
        waitFor("screen_movement_form")
        compose.onAllNodesWithTag("screen_movement_form").assertCountEquals(1)
        compose.onNodeWithTag("amount_field").assertTextContains("12.5").assertIsFocused()
        compose.onNodeWithTag("form_close").performClick(); waitFor("screen_HOME")
        request(); expense()
        compose.onNodeWithTag("amount_field").assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("")))
    }

    @Test fun pendingShortcutSurvivesRecreationWhileLockedAndIsConsumedOnce() {
        onboard(); lockAndRequest(); noFormBeforeUnlock()
        compose.activityRule.scenario.recreate(); waitFor("screen_pin_UNLOCK"); noFormBeforeUnlock()
        digits(); expense()
        compose.onNodeWithTag("form_close").performClick(); waitFor("screen_HOME")
        compose.activityRule.scenario.recreate(); waitFor("screen_HOME")
        compose.onNodeWithTag("screen_movement_form").assertDoesNotExist()
    }

    @Test fun cancellingPinDropsPendingDestination() {
        onboard(); lockAndRequest(); noFormBeforeUnlock()
        lateinit var external: AppViewModel
        compose.activityRule.scenario.onActivity {
            external = ViewModelProvider(it)[AppViewModel::class.java]
            it.onBackPressedDispatcher.onBackPressed()
        }
        compose.waitUntil(10_000) { compose.activityRule.scenario.state == Lifecycle.State.DESTROYED }
        assertNull(external.pendingDestination.value)
    }

    @Test fun forgedExtrasCannotPrefillMoneyOrChangeDirectionAndUnknownDestinationIsIgnored() {
        onboard(skip = true); request("delete_all", forged = true)
        compose.waitForIdle(); compose.onNodeWithTag("screen_HOME").assertExists()
        compose.onNodeWithTag("screen_movement_form").assertDoesNotExist()
        request(forged = true); expense()
        compose.onNodeWithTag("amount_field").assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("")))
        compose.onNodeWithTag("note_field").assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("")))
    }
}
