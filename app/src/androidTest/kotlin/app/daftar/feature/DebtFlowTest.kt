package app.daftar.feature

import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.daftar.MainActivity
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** M04-P02 end to end: lend money from "+", see the impact, collect it in full, find it closed. */
@RunWith(AndroidJUnit4::class)
class DebtFlowTest {
    @org.junit.Before fun enableFrameworkAccessibilityChecks() { compose.enableAccessibilityChecks() }


    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    private val pin = "482916"

    private fun waitFor(tag: String, timeoutMs: Long = 20_000) =
        compose.waitUntil(timeoutMs) { compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty() }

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

    // TC-DEBT-01/07 through the UI: lend 100 (impact: out as principal), collect the full remaining, closed.
    @Test
    fun lendCollectAndClose() {
        onboard()
        compose.onNodeWithTag("fab_quick_add").performClick()
        waitFor("quick_debt")
        compose.onNodeWithTag("quick_debt").performClick()
        waitFor("screen_debt_form")
        compose.onNodeWithTag("debt_type_CASH_LENT").performClick()
        compose.onNodeWithTag("debt_counterparty").performTextInput("سامي")
        compose.onNodeWithTag("debt_amount").performTextInput("100")
        waitFor("debt_impact_OUT_AS_PRINCIPAL")
        compose.onNodeWithTag("debt_save").performClick()
        waitFor("screen_debt_detail")
        waitFor("debt_settle")
        compose.onNodeWithTag("debt_settle").performScrollTo().performClick()
        waitFor("debt_full_remaining")
        compose.onNodeWithTag("debt_full_remaining").performClick()
        compose.onNodeWithTag("debt_settle_confirm").performScrollTo().performClick()
        compose.waitUntil(20_000) { compose.onAllNodes(hasTestTag("debt_settle")).fetchSemanticsNodes().isEmpty() } // closed: no more actions
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        compose.onNodeWithTag("tab_DEBTS").performClick()
        waitFor("screen_DEBTS")
        compose.onNodeWithTag("debt_filter_CLOSED").performClick()
        waitForCount("debt_row_", 1)
    }
}
