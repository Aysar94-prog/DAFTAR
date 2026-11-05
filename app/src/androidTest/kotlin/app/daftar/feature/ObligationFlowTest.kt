package app.daftar.feature

import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.printToString
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.daftar.MainActivity
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * M03-P02 end to end on a device: create a bill from "+", see it in Upcoming, pay it once,
 * find it in the archive and as one expense in Transactions. The orchestrator clears app data per test.
 */
@RunWith(AndroidJUnit4::class)
class ObligationFlowTest {
    @org.junit.Before fun enableFrameworkAccessibilityChecks() { compose.enableAccessibilityChecks() }


    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    private val pin = "482916"

    private fun waitFor(tag: String, timeoutMs: Long = 20_000) =
        compose.waitUntil(timeoutMs) { compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty() }

    private fun waitForCount(prefix: String, count: Int, timeoutMs: Long = 20_000) {
        try {
            compose.waitUntil(timeoutMs) { compose.onAllNodes(tagPrefix(prefix)).fetchSemanticsNodes().size == count }
        } catch (error: androidx.compose.ui.test.ComposeTimeoutException) {
            throw AssertionError("Expected $count nodes with prefix $prefix\n${compose.onAllNodes(androidx.compose.ui.test.isRoot()).fetchSemanticsNodes().indices.reversed().joinToString("\n") { compose.onAllNodes(androidx.compose.ui.test.isRoot())[it].printToString(maxDepth = 5) }}", error)
        }
    }

    private fun tagPrefix(prefix: String) = SemanticsMatcher("testTag starts with $prefix") {
        it.config.getOrElseNullable(SemanticsProperties.TestTag) { null }?.startsWith(prefix) == true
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

    private fun addBill(title: String, amount: String) {
        compose.onNodeWithTag("fab_quick_add").performClick()
        waitFor("quick_bill")
        compose.onNodeWithTag("quick_bill").performClick()
        waitFor("screen_obligation_form")
        waitFor("obl_category_sys.expense.bills")
        compose.onNodeWithTag("obl_title").performTextInput(title)
        compose.onNodeWithTag("obl_amount").performTextInput(amount)
        compose.onNodeWithTag("obl_save").performClick()
        waitFor("screen_UPCOMING")
        // API 33+ without notification permission: SCR-42 explains first (covered by ReminderFlowTest).
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            waitFor("notification_rationale")
            compose.onNodeWithTag("permission_later").performClick()
            compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag("notification_rationale")).fetchSemanticsNodes().isEmpty() }
        }
    }

    // T01 acceptance + TC-OBL-01 through the UI: paid once, gone from Upcoming, in the archive, one expense.
    @Test
    fun createPayArchive() {
        onboard()
        addBill("كهرباء", "45")
        waitForCount("upcoming_row_", 1)
        compose.onAllNodes(tagPrefix("upcoming_row_"))[0].performClick()
        waitFor("screen_obligation_detail")
        waitFor("obl_pay")
        compose.onNodeWithTag("obl_pay").performScrollTo().performClick()
        waitFor("obl_pay_confirm")
        compose.onNodeWithTag("obl_pay_confirm").performScrollTo().performClick()
        runCatching { compose.onNodeWithTag("obl_pay_confirm").performClick() } // double tap
        waitFor("obl_undo")
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        waitFor("screen_UPCOMING")
        waitForCount("upcoming_row_", 0)
        compose.onNodeWithTag("open_archive").performClick()
        waitFor("screen_obligation_archive")
        waitForCount("archive_row_", 1)
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        compose.onNodeWithTag("tab_TRANSACTIONS").performClick()
        waitFor("tx_list")
        waitForCount("tx_row_", 1)
        compose.onAllNodes(tagPrefix("tx_row_")).assertCountEquals(1)
    }

    // M03-P04: the same bill in the calendar (today's cell), the agenda, and the timeline above "today".
    @Test
    fun calendarAgendaAndTimelineViews() {
        onboard()
        addBill("هاتف", "12") // due today by default
        val today = java.time.LocalDate.now()
        compose.onNodeWithTag("view_CALENDAR").performClick()
        waitFor("calendar_day_$today")
        compose.onNodeWithTag("calendar_day_$today").performScrollTo().performClick()
        waitForCount("calendar_item_", 1)
        compose.onNodeWithTag("view_AGENDA").performClick()
        waitFor("agenda_day_$today")
        compose.onNodeWithTag("tab_TRANSACTIONS").performClick()
        waitFor("view_TIMELINE")
        compose.onNodeWithTag("view_TIMELINE").performClick()
        waitFor("timeline_today")
        waitForCount("timeline_expected_", 1)
    }

    // SCR-11 quick action: swiping a row opens the payment sheet.
    @Test
    fun swipeOpensPaymentSheet() {
        onboard()
        addBill("ماء", "9")
        waitForCount("upcoming_row_", 1)
        compose.onAllNodes(tagPrefix("upcoming_row_"))[0].performTouchInput { swipeLeft() }
        waitFor("obl_pay_sheet")
        waitFor("obl_pay_confirm")
    }
}
