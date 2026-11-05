package app.daftar.feature

import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks

import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.printToString
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.daftar.MainActivity
import app.daftar.navigation.TopLevelDestination
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * M02-P03 end to end on a device: real lock, encrypted database, Hilt graph and UI.
 * The orchestrator clears app data before each test, so each test starts from first run.
 */
@RunWith(AndroidJUnit4::class)
class LedgerFlowTest {
    @org.junit.Before fun enableFrameworkAccessibilityChecks() { compose.enableAccessibilityChecks() }


    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    private val pin = "482916"

    private fun waitFor(tag: String, timeoutMs: Long = 20_000) {
        try {
            compose.waitUntil(timeoutMs) { compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty() }
        } catch (error: androidx.compose.ui.test.ComposeTimeoutException) {
            throw AssertionError("Expected $tag\n${compose.onAllNodes(androidx.compose.ui.test.isRoot()).fetchSemanticsNodes().indices.joinToString("\n") { compose.onAllNodes(androidx.compose.ui.test.isRoot())[it].printToString() }}", error)
        }
    }

    private fun waitForText(text: String, timeoutMs: Long = 20_000) =
        compose.waitUntil(timeoutMs) { compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty() }

    private fun tagPrefix(prefix: String) = SemanticsMatcher("testTag starts with $prefix") {
        it.config.getOrElseNullable(SemanticsProperties.TestTag) { null }?.startsWith(prefix) == true
    }

    private fun type(digits: String) = digits.forEach { compose.onNodeWithTag("key_$it").performClick() }

    /** PIN enrollment, then SCR-04 with JOD and an opening balance of 100. */
    private fun onboard() {
        waitFor("screen_intro")
        compose.onNodeWithText("ابدأ").performClick()
        waitFor("screen_pin_SETUP_ENTER"); type(pin)
        waitFor("screen_pin_SETUP_CONFIRM"); type(pin)
        app.daftar.test.chooseNewBook(compose,compose::waitUntil); waitFor("screen_currency_setup")
        compose.onNodeWithTag("currency_JOD").performClick()
        compose.onNodeWithTag("opening_amount").performScrollTo().performTextInput("100")
        compose.onNodeWithTag("opening_amount").performImeAction()
        try {
            compose.onNodeWithTag("setup_finish").performClick()
        } catch (error: com.google.android.apps.common.testing.accessibility.framework.integrations.espresso.AccessibilityViewCheckException) {
            throw AssertionError("Currency setup with opening amount\n${compose.onAllNodes(androidx.compose.ui.test.isRoot()).fetchSemanticsNodes().indices.joinToString("\n") { compose.onAllNodes(androidx.compose.ui.test.isRoot())[it].printToString() }}", error)
        }
        waitFor("screen_HOME")
    }

    private fun addExpense(amount: String, categoryId: String = "sys.expense.food", doubleTapSave: Boolean = false) {
        compose.onNodeWithTag("fab_quick_add").performClick()
        waitFor("quick_expense")
        compose.onNodeWithTag("quick_expense").performClick()
        waitFor("screen_movement_form")
        compose.onNodeWithTag("amount_field").performTextInput(amount)
        compose.onNodeWithTag("category_$categoryId").performScrollTo().performClick()
        compose.onNodeWithTag("form_save").performClick()
        if (doubleTapSave) runCatching { compose.onNodeWithTag("form_save").performClick() }
        compose.waitUntil(20_000) { compose.onAllNodes(hasTestTag("screen_movement_form")).fetchSemanticsNodes().isEmpty() }
    }

    /** The save snackbar overlays the lower dashboard for a few seconds; accessibility checks run on every action, so let it leave first. */
    private fun waitSnackbarGone() =
        compose.waitUntil(20_000) { compose.onAllNodes(hasText("تم الحفظ", substring = true)).fetchSemanticsNodes().isEmpty() }

    private fun androidx.compose.ui.test.junit4.ComposeTestRule.onNodeWithText(text: String) =
        onNode(hasText(text))

    // First run cannot reach Home without a currency; tabs all render afterwards.
    @Test
    fun onboardingThenAllTabsRender() {
        onboard()
        TopLevelDestination.entries.forEach { tab ->
            compose.onNodeWithTag("tab_${tab.name}").performClick()
            waitFor("screen_${tab.name}")
        }
    }

    // TC-TXN-01/08: record, list, delete (= reversal), restore.
    @Test
    fun recordListDeleteRestore() {
        onboard()
        addExpense("12.5")
        waitForText("تم الحفظ") // undo snackbar shown after saving
        waitSnackbarGone()
        compose.onNodeWithTag("tab_TRANSACTIONS").performClick()
        waitFor("tx_list")
        compose.onAllNodes(tagPrefix("tx_row_")).assertCountEquals(1)
        compose.onAllNodes(tagPrefix("tx_row_"))[0].performClick()
        waitFor("screen_movement_detail")
        waitFor("detail_delete") // the movement loads asynchronously after the screen appears
        compose.onNodeWithTag("detail_delete").performClick()
        waitFor("confirm_delete")
        compose.onNodeWithTag("confirm_delete").performClick()
        waitFor("screen_TRANSACTIONS")
        compose.waitUntil(10_000) { compose.onAllNodes(tagPrefix("tx_row_")).fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithTag("open_deleted").performClick()
        waitFor("screen_deleted")
        compose.onAllNodes(tagPrefix("restore_"))[0].performClick()
        compose.waitUntil(10_000) { compose.onAllNodes(tagPrefix("restore_")).fetchSemanticsNodes().isEmpty() }
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        waitFor("tx_list")
        compose.onAllNodes(tagPrefix("tx_row_")).assertCountEquals(1)
    }

    // TC-TXN-02 through the real UI: a double-tapped save posts once.
    @Test
    fun doubleTappedSaveRecordsOnce() {
        onboard()
        addExpense("7", doubleTapSave = true)
        waitSnackbarGone()
        compose.onNodeWithTag("tab_TRANSACTIONS").performClick()
        waitFor("tx_list")
        compose.onAllNodes(tagPrefix("tx_row_")).assertCountEquals(1)
    }

    // TC-CAT-01 through the UI: a used category cannot be deleted; the app suggests archiving.
    @Test
    fun usedCategoryDeleteIsRefused() {
        onboard()
        addExpense("3")
        waitSnackbarGone()
        compose.onNodeWithTag("open_settings").performClick()
        waitFor("screen_settings")
        compose.onNodeWithTag("settings_categories").performClick()
        waitFor("screen_categories")
        // Lazy list: on small screens the row is not composed until scrolled to.
        waitFor("categories_list")
        compose.onNodeWithTag("categories_list").performScrollToNode(hasTestTag("category_row_sys.expense.food"))
        compose.onNodeWithTag("category_row_sys.expense.food").performClick()
        waitFor("cat_delete")
        compose.onNodeWithTag("cat_delete").performClick()
        waitFor("category_message")
        compose.onAllNodesWithText("لا يمكن حذفها", substring = true).assertCountEquals(1)
    }
}
