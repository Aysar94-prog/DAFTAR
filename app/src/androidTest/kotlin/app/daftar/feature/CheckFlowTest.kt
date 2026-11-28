package app.daftar.feature

import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.printToLog
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertContentDescriptionEquals
import java.time.LocalDate
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.daftar.MainActivity
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** M04-P04: review, drafts, duplicate review, relationships and status changes through the real UI. */
@RunWith(AndroidJUnit4::class)
class CheckFlowTest {
    @org.junit.Before fun enableFrameworkAccessibilityChecks() { compose.enableAccessibilityChecks() }


    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    private val pin = "482916"

    private fun waitFor(tag: String, timeoutMs: Long = 20_000) {
        try {
            compose.waitUntil(timeoutMs) { compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty() }
        } catch (failure: Throwable) {
            runCatching { compose.onRoot(useUnmergedTree = true).printToLog("CheckFlowTimeout") }
                .onFailure { android.util.Log.e("CheckFlowTimeout", "Could not capture UI after waiting for $tag", it) }
            throw failure
        }
    }

    private fun waitForCount(prefix: String, count: Int, timeoutMs: Long = 20_000) = compose.waitUntil(timeoutMs) {
        compose.onAllNodes(SemanticsMatcher("testTag starts with $prefix") {
            it.config.getOrElseNullable(SemanticsProperties.TestTag) { null }?.startsWith(prefix) == true
        }).fetchSemanticsNodes().size == count
    }

    private fun type(digits: String) = digits.forEach { compose.onNodeWithTag("key_$it").performClick() }

    private fun onboard() {
        waitFor("screen_intro")
        compose.onNode(hasText("ابدأ")).performClick()
        waitFor("screen_pin_SETUP_ENTER"); type(pin)
        waitFor("screen_pin_SETUP_CONFIRM"); type(pin)
        app.daftar.test.chooseNewBook(compose,compose::waitUntil); waitFor("screen_currency_setup")
        compose.onNodeWithTag("currency_JOD").performClick()
        compose.onNodeWithTag("setup_finish").performClick()
        waitFor("screen_HOME")
    }

    private fun firstTag(prefix: String): String = compose.onAllNodes(SemanticsMatcher("prefix $prefix") {
        it.config.getOrElseNullable(SemanticsProperties.TestTag) { null }?.startsWith(prefix) == true
    }).fetchSemanticsNodes().first().config[SemanticsProperties.TestTag]
    private fun waitPrefix(prefix: String) = compose.waitUntil(20_000) { compose.onAllNodes(SemanticsMatcher("prefix $prefix") {
        it.config.getOrElseNullable(SemanticsProperties.TestTag) { null }?.startsWith(prefix) == true
    }).fetchSemanticsNodes().isNotEmpty() }
    private fun back() = compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
    private fun click(tag: String) = compose.onNodeWithTag(tag).performScrollTo().performClick()
    private fun add() {
        compose.onNodeWithTag("fab_quick_add").performClick(); waitFor("quick_check")
        compose.onNodeWithTag("quick_check").performClick(); waitFor("check_currency_JOD")
    }
    private fun fill(number: String = "00012") {
        compose.onNodeWithTag("check_amount").performScrollTo().performTextInput("٦٠")
        click("check_due_tomorrow")
        compose.onNodeWithTag("check_number").performScrollTo().performTextInput(number)
    }

    @Test fun requiredFieldsFocusAndConfirmPreservesLeadingZeros() {
        onboard(); add()
        compose.onNodeWithTag("check_confirm").assertIsNotEnabled()
        compose.onNodeWithTag("check_number").performScrollTo().performClick().performImeAction()
        waitFor("check_error_AMOUNT"); compose.onNodeWithTag("check_amount").assertIsFocused()
        fill(); compose.onNodeWithTag("check_confirm").performClick()
        waitFor("check_detail_number"); compose.onNodeWithTag("check_detail_number").assertTextContains("00012", substring = true)
        compose.onNodeWithTag("check_detail_status").assertContentDescriptionEquals("قادم")
        click("check_edit")
        waitFor("screen_check_form")
        compose.onNodeWithTag("check_number").performScrollTo().assertTextContains("00012")
        compose.onNodeWithTag("check_number").performTextReplacement("00013")
        compose.onNodeWithTag("check_amount").performScrollTo().performTextReplacement("75")
        compose.onNodeWithTag("check_confirm").performClick()
        compose.waitUntil(20_000) {
            compose.onAllNodes(hasTestTag("check_detail_number") and hasText("00013", substring = true))
                .fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("check_detail_status").assertContentDescriptionEquals("قادم")
        click("check_delete_recorded")
        compose.onNodeWithTag("check_delete_recorded_confirm").performClick()
        waitFor("screen_HOME")
        add()
        fill("00013")
        compose.onNodeWithTag("check_confirm").performClick()
        waitFor("check_detail_number")
        compose.onNodeWithTag("check_detail_number").assertTextContains("00013", substring = true)
    }

    @Test fun saveIncompleteDraftCompleteThenReviewDuplicate() {
        onboard(); add()
        compose.onNodeWithTag("check_number").performScrollTo().performTextInput("00012")
        click("check_save_draft"); waitFor("screen_checks"); waitPrefix("check_row_")
        compose.onNodeWithTag(firstTag("check_row_")).performClick(); waitFor("check_currency_JOD")
        compose.onNodeWithTag("check_amount").performTextInput("60"); click("check_due_tomorrow")
        compose.onNodeWithTag("check_confirm").performClick(); waitFor("check_detail_number"); back()
        waitFor("screen_checks"); compose.onNodeWithTag("check_add").performClick(); waitFor("check_currency_JOD")
        compose.onNodeWithTag("check_confirm").assertIsNotEnabled(); fill()
        compose.onNodeWithTag("check_confirm").performClick(); waitFor("check_duplicate_continue")
        val existing = firstTag("check_duplicate_existing_"); compose.onNodeWithTag(existing).performClick()
        waitFor("check_detail_number"); back(); waitFor("check_duplicate_continue")
        compose.onNodeWithTag("check_duplicate_continue").performClick(); waitFor("check_detail_number"); back()
        waitFor("screen_checks"); compose.onNodeWithTag("checks_records").performClick(); waitForCount("check_row_", 2)
        compose.onNodeWithTag("check_add").performClick(); waitFor("check_currency_JOD")
        compose.onNodeWithTag("check_number").performScrollTo().performTextInput("007"); click("check_save_draft")
        waitFor("screen_checks"); waitForCount("check_row_", 1); compose.onNodeWithTag(firstTag("check_row_")).performClick()
        waitFor("check_currency_JOD"); click("check_form_delete"); waitFor("check_form_delete_confirm")
        compose.onNodeWithTag("check_form_delete_confirm").performClick(); waitFor("screen_checks"); waitForCount("check_row_", 0)
    }

    @Test fun linkFromDebtThenPostponeCancelAndKeepDebtBalance() {
        onboard()
        compose.onNodeWithTag("fab_quick_add").performClick(); waitFor("quick_debt"); compose.onNodeWithTag("quick_debt").performClick()
        waitFor("screen_debt_form"); click("debt_type_CREDIT_PURCHASE")
        compose.waitUntil(20_000) {
            compose.onAllNodes(hasTestTag("debt_type_CREDIT_PURCHASE") and isSelected()).fetchSemanticsNodes().size == 1
        }
        compose.onNodeWithTag("debt_counterparty").performScrollTo().assertIsDisplayed().performTextInput("سامي")
        compose.onNodeWithTag("debt_amount").performTextInput("100"); click("debt_category_sys.expense.food")
        compose.onNodeWithTag("debt_save").performClick(); waitFor("debt_detail_remaining")
        val before = compose.onNodeWithTag("debt_detail_remaining").fetchSemanticsNode().config[SemanticsProperties.Text].joinToString { it.text }
        back(); waitFor("screen_HOME"); add(); fill(); compose.onNodeWithTag("check_confirm").assertIsEnabled().performClick()
        waitFor("check_detail_number"); back(); waitFor("screen_HOME")
        compose.onNodeWithTag("tab_DEBTS").performClick(); waitFor("screen_DEBTS"); compose.onNodeWithTag("view_PAYABLE").performClick()
        waitPrefix("debt_row_"); compose.onNodeWithTag(firstTag("debt_row_")).performClick(); waitFor("debt_detail_remaining")
        click("debt_link_check"); waitFor("screen_check_link"); waitPrefix("check_link_check_")
        click(firstTag("check_link_check_")); click("check_link_covers")
        compose.onNodeWithTag("check_link_amount").performScrollTo().performTextInput("60"); click("check_link_confirm")
        waitFor("screen_debt_detail"); waitPrefix("debt_check_"); click(firstTag("debt_check_")); waitFor("check_detail_number")
        click("check_action_POSTPONE"); waitFor("check_postpone_date")
        compose.onNodeWithTag("check_postpone_date").performTextReplacement(LocalDate.now().plusDays(10).toString())
        compose.onNodeWithTag("check_action_confirm").performClick(); waitFor("check_original_due")
        compose.onNodeWithTag("check_detail_status").assertContentDescriptionEquals("مؤجل")
        click("check_action_CANCEL"); waitFor("check_action_confirm"); compose.onNodeWithTag("check_action_confirm").performClick()
        compose.waitUntil(20_000) { compose.onAllNodes(hasTestTag("check_action_CANCEL")).fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithTag("check_detail_status").assertContentDescriptionEquals("ملغى")
        click(firstTag("check_debt_")); waitFor("debt_detail_remaining")
        val after = compose.onNodeWithTag("debt_detail_remaining").fetchSemanticsNode().config[SemanticsProperties.Text].joinToString { it.text }
        org.junit.Assert.assertEquals(before, after)
    }
}
