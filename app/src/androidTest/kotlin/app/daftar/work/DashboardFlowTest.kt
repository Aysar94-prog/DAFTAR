package app.daftar.work

import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks

import android.content.Context
import android.view.WindowManager
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.daftar.MainActivity
import app.daftar.data.ops.NewMovement
import app.daftar.data.ops.NewObligation
import app.daftar.domain.Outcome
import app.daftar.domain.money.Currency
import app.daftar.domain.money.Money
import app.daftar.domain.movement.Classification
import app.daftar.domain.movement.Direction
import app.daftar.domain.obligation.ObligationType
import app.daftar.root.LedgerGraph
import app.daftar.ui.formatMoney
import dagger.hilt.android.EntryPointAccessors
import java.time.temporal.TemporalAdjusters
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** M05-P03-T01 through the real UI: SCR-05 answers the three questions and links to its sections. */
@RunWith(AndroidJUnit4::class)
class DashboardFlowTest {
    @org.junit.Before fun enableFrameworkAccessibilityChecks() { compose.enableAccessibilityChecks() }

    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val context: Context = ApplicationProvider.getApplicationContext()
    private fun key() = "UI:${UUID.randomUUID()}"
    private fun waitFor(tag: String) = compose.waitUntil(30_000) {
        compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
    }
    private fun tap(tag: String) { waitFor(tag); compose.onNodeWithTag(tag).performScrollTo().performClick() }
    /** The bottom navigation has no scrollable ancestor, so performScrollTo would fail there. */
    private fun tapTab(tag: String) { waitFor(tag); compose.onNodeWithTag(tag).performClick() }
    /** Bring the horizon card into view before selecting a chip in its wrapping row. */
    private fun tapChip(tag: String) {
        waitFor("dashboard_upcoming_card")
        compose.onNodeWithTag("dashboard_upcoming_card").performScrollTo()
        waitFor(tag)
        compose.onNodeWithTag(tag).performScrollTo().performClick()
    }
    private fun amount(tag: String, n: Long, c: Currency = Currency.JOD) {
        val text = formatMoney(Money(n, c))
        // Substring matching: some rows prefix the amount with an Arabic label ("بعد الالتزامات: 75.000 JOD").
        compose.waitUntil(30_000) { compose.onAllNodes(hasTestTag(tag) and hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag(tag).performScrollTo().assertTextContains(text, substring = true)
    }
    private fun setup(): LedgerGraph {
        compose.activityRule.scenario.onActivity {
            it.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        waitFor("screen_intro"); compose.onNode(hasText("ابدأ")).performClick()
        waitFor("screen_pin_SETUP_ENTER"); "482916".forEach { compose.onNodeWithTag("key_$it").performClick() }
        waitFor("screen_pin_SETUP_CONFIRM"); "482916".forEach { compose.onNodeWithTag("key_$it").performClick() }
        app.daftar.test.chooseNewBook(compose,compose::waitUntil); waitFor("screen_currency_setup"); compose.onNodeWithTag("currency_JOD").performClick(); compose.onNodeWithTag("setup_finish").performClick(); waitFor("screen_HOME")
        return EntryPointAccessors.fromApplication(context, ReminderEntryPoint::class.java).ledgerGraph()
    }
    private suspend fun movement(graph: LedgerGraph, type: Classification, n: Long): String =
        (graph.ops.recordMovement(key(), NewMovement(type.direction, type, when (type) {
            Classification.INCOME -> "sys.income.salary"; Classification.EXPENSE -> "sys.expense.food"; else -> null
        }, Money(n, Currency.JOD), graph.clock.today())) as Outcome.Ok).value.value

    @Test fun emptyDashboardThenFiguresAndSectionLinks() {
        val graph = setup()
        // A fresh ledger shows the empty state instead of invented numbers (SCR-05).
        waitFor("dashboard_empty")

        val bill = runBlocking {
            val review = movement(graph, Classification.OTHER_OUTFLOW, 60_000)
            movement(graph, Classification.INCOME, 100_000)
            movement(graph, Classification.EXPENSE, 25_000)
            // Due in the next month: outside "until the end of the month", inside 90 days.
            val due = graph.clock.today().with(TemporalAdjusters.lastDayOfMonth()).plusDays(5)
            val id = (graph.ops.createObligation(key(), NewObligation(ObligationType.BILL, "قسط", Money(45_000, Currency.JOD), "sys.expense.bills", due)) as Outcome.Ok).value.value
            review to id
        }

        // FR-DASH-01: recorded balance (+100 income -25 expense -60 review outflow), clearly not a bank balance.
        amount("dashboard_balance_JOD", 15_000)
        // FR-DASH-02/03: total in with income, prominent total out with the narrower expense part.
        amount("dashboard_month_in", 100_000); tap("dashboard_month_details_toggle"); amount("dashboard_month_income", 100_000)
        amount("dashboard_month_out", 85_000); amount("dashboard_month_expense", 25_000); amount("dashboard_month_principal", 0)
        // FR-DASH-09 + TC-DASH-05: the review card and its amount.
        waitFor("dashboard_review"); waitFor("dashboard_review_payments"); amount("dashboard_review_amount_JOD", 60_000)
        // FR-DASH-04/05/06: the horizon default excludes next month; debts are zero; the projection is the balance.
        amount("dashboard_upcoming_total", 0)
        amount("dashboard_projected", 15_000)
        amount("dashboard_receivable", 0)
        amount("dashboard_debts_receivable", 0); amount("dashboard_debts_payable", 0)
        // FR-DASH-07: the last movements list the newest record.
        waitFor("dashboard_recent_${bill.first}")

        // TC-DASH-02: the horizon chip pulls the next month's bill in and updates the projection.
        tapChip("dashboard_horizon_DAYS_90")
        amount("dashboard_upcoming_total", 45_000)
        waitFor("dashboard_nearest_BILL_${bill.second}")
        amount("dashboard_projected", -30_000)

        // Section links: the tabs and the review/reports/settings screens are reachable from the dashboard.
        tap("dashboard_open_upcoming"); waitFor("screen_UPCOMING")
        tapTab("tab_HOME"); waitFor("screen_HOME")
        tap("dashboard_open_transactions"); waitFor("screen_TRANSACTIONS")
        tapTab("tab_HOME"); waitFor("screen_HOME")
        tap("dashboard_open_debts"); waitFor("screen_DEBTS")
        tapTab("tab_HOME"); waitFor("screen_HOME")
        val drafts = runBlocking {
            List(3) {
                (graph.ops.createCheckDraft(key(), draftCurrency = Currency.JOD) as Outcome.Ok).value.value
            }
        }
        tapTab("fab_quick_add")
        tapTab("quick_check")
        waitFor("screen_check_form")
        compose.onNodeWithTag("check_number").performScrollTo().performTextInput("00042")
        tap("check_save_draft")
        waitFor("screen_checks")
        tapTab("checks_back")
        compose.waitUntil(30_000) {
            compose.onAllNodes(hasTestTag("open_check_review") and hasText("قائمة المراجعة (5)"))
                .fetchSemanticsNodes().isNotEmpty()
        }
        tap("open_check_review"); waitFor("review_count_drafts")
        compose.onNodeWithTag("review_count_drafts").assertTextEquals("عدد المسودات: 4")
        compose.onNodeWithTag("review_empty").assertDoesNotExist()
        drafts.forEach { waitFor("review_draft_$it") }
        compose.onNode(hasText("00042")).performScrollTo().performClick()
        waitFor("screen_check_form")
        compose.onNodeWithTag("check_number").assertTextContains("00042")
        compose.onNodeWithTag("check_form_close").performClick()
        waitFor("review_count_drafts")
        tap("review_back"); waitFor("screen_HOME")
        tap("open_reports"); waitFor("screen_reports")
        tap("reports_back"); waitFor("screen_HOME")
        tap("open_settings"); waitFor("screen_settings")
    }
}
