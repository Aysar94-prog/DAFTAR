package app.daftar.work

import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks

import android.content.Context
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.daftar.MainActivity
import app.daftar.R
import app.daftar.data.ops.*
import app.daftar.domain.Outcome
import app.daftar.domain.money.*
import app.daftar.domain.movement.*
import app.daftar.domain.check.*
import app.daftar.domain.debt.OriginationType
import app.daftar.root.LedgerGraph
import app.daftar.ui.formatMoney
import app.daftar.ui.formatSignedMoney
import dagger.hilt.android.EntryPointAccessors
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReportFlowTest {
    @org.junit.Before fun enableFrameworkAccessibilityChecks() { compose.enableAccessibilityChecks() }

    @get:Rule val compose=createAndroidComposeRule<MainActivity>()
    private val context:Context=ApplicationProvider.getApplicationContext()
    private fun key()="UI:${UUID.randomUUID()}"
    private fun waitFor(tag:String)=compose.waitUntil(30_000){compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()}
    private fun tap(tag:String){waitFor(tag);compose.onNodeWithTag(tag).performScrollTo().performClick()}
    private fun amount(tag:String,n:Long,c:Currency=Currency.JOD) {
        val money=Money(n,c)
        val text=if(tag in setOf("report_net","report_upcoming_net")) formatSignedMoney(money) else formatMoney(money)
        try {
            compose.waitUntil(30_000){compose.onAllNodes(hasTestTag(tag) and hasText(text)).fetchSemanticsNodes().isNotEmpty()}
        } catch (error: androidx.compose.ui.test.ComposeTimeoutException) {
            throw AssertionError("Expected $tag to contain $text\n${compose.onRoot().printToString()}", error)
        }
        compose.onNodeWithTag(tag).performScrollTo().assertTextContains(text)
    }
    private fun setup():LedgerGraph {
        waitFor("screen_intro");compose.onNode(hasText("ابدأ")).performClick()
        waitFor("screen_pin_SETUP_ENTER");"482916".forEach {compose.onNodeWithTag("key_$it").performClick()}
        waitFor("screen_pin_SETUP_CONFIRM");"482916".forEach {compose.onNodeWithTag("key_$it").performClick()}
        app.daftar.test.chooseNewBook(compose,compose::waitUntil); waitFor("screen_currency_setup");compose.onNodeWithTag("currency_JOD").performClick();compose.onNodeWithTag("setup_finish").performClick();waitFor("screen_HOME")
        return EntryPointAccessors.fromApplication(context,ReminderEntryPoint::class.java).ledgerGraph()
    }
    private suspend fun movement(graph:LedgerGraph,type:Classification,n:Long,c:Currency=Currency.JOD,old:Boolean=false):String {
        val date=if(old)graph.clock.today().minusMonths(1) else graph.clock.today()
        return (graph.ops.recordMovement(key(),NewMovement(type.direction,type,when(type){Classification.INCOME->"sys.income.salary";Classification.EXPENSE->"sys.expense.food";else->null},Money(n,c),date)) as Outcome.Ok).value.value
    }
    @Test fun sharedPeriodCurrencyReviewAndCategoryReportsStayConsistentAfterReclassification() {
        val graph=setup()
        val ids=runBlocking {
            graph.ops.enableCurrency(Currency.USD,false)
            movement(graph,Classification.INCOME,100000);movement(graph,Classification.PRINCIPAL_IN,20000)
            movement(graph,Classification.EXPENSE,30000);movement(graph,Classification.PRINCIPAL_OUT,10000)
            val review=movement(graph,Classification.OTHER_OUTFLOW,40000)
            val old=movement(graph,Classification.OTHER_OUTFLOW,20000,old=true)
            movement(graph,Classification.INCOME,9000,Currency.USD)
            val foreign=movement(graph,Classification.OTHER_OUTFLOW,2000,Currency.USD)
            Triple(review,old,foreign)
        }
        compose.onNodeWithTag("open_reports").performClick();tap("report_open_SUMMARY")
        amount("report_total_in",120000);amount("report_total_out",80000);amount("report_net",40000)
        amount("report_expense",30000);amount("report_review_amount",40000)
        tap("report_open_review");waitFor("review_movement_${ids.first}")
        compose.onNodeWithTag("review_movement_${ids.second}").assertDoesNotExist();compose.onNodeWithTag("review_movement_${ids.third}").assertDoesNotExist()
        tap("review_movement_${ids.first}");waitFor("screen_movement_detail")
        compose.onNodeWithText(context.getString(R.string.class_principal_out)).performScrollTo().performClick()
        compose.waitUntil(30_000){runBlocking {graph.db.movementDao().find(ids.first)!!.classification=="PRINCIPAL_OUT"}}
        tap("movement_detail_back");tap("review_back")
        amount("report_review_amount",0);amount("report_principal_out",50000);amount("report_total_out",80000)
        tap("report_currency_USD");compose.onNodeWithTag("report_currency_USD").assertIsSelected()
        amount("report_total_in",9000,Currency.USD);amount("report_net",7000,Currency.USD)
        tap("report_month_previous");amount("report_net",0,Currency.USD)
        tap("report_month_next");amount("report_net",7000,Currency.USD)
        tap("reports_back");tap("report_open_INCOME");amount("report_category_total",9000,Currency.USD)
        tap("reports_back");tap("report_open_EXPENSE");amount("report_category_total",0,Currency.USD)
        tap("reports_back");tap("report_open_CATEGORIES");tap("report_category_income");amount("report_category_total",9000,Currency.USD)
    }
    @Test fun upcomingCoverageAndPersonDebtReportsUseCorrectRecordsAndAmounts() {
        val graph=setup()
        val pair=runBlocking {
            val date=graph.clock.today();val due=java.time.YearMonth.from(date).atEndOfMonth()
            val debt=(graph.ops.createDebt(key(),NewDebt(OriginationType.CREDIT_PURCHASE,"person",Money(100000,Currency.JOD),date,dueDate=due,categoryId="sys.expense.food")) as Outcome.Ok).value.value
            graph.ops.createDebt(key(),NewDebt(OriginationType.CREDIT_SALE,"person",Money(40000,Currency.JOD),date,dueDate=due,categoryId="sys.income.sales"))
            val check=(graph.ops.createCheckDraft(key()) as Outcome.Ok).value.value
            val purpose=CheckPurpose.OTHER_PAYMENT
            graph.ops.activateCheck(key(),check,1,CheckFields("report",Money(60000,Currency.JOD),due,purpose,purpose.classification))
            graph.ops.linkDebtCheck(key(),debt,check,CheckLinkType.COVERS,Money(60000,Currency.JOD))
            debt to check
        }
        compose.onNodeWithTag("open_reports").performClick();tap("report_open_SUMMARY")
        waitFor("report_month_commitments")
        amount("report_month_commitment_CHECK",60000)
        waitFor("report_month_commitment_item_CHECK_${pair.second}")
        tap("reports_back")
        tap("report_open_UPCOMING")
        amount("report_upcoming_total",100000)
        tap("report_bucket_MONTH");amount("report_upcoming_total",100000)
        tap("report_expected_DEBT_${pair.first}");waitFor("screen_debt_detail");tap("debt_detail_back")
        tap("report_expected_CHECK_${pair.second}");waitFor("screen_check_detail");tap("check_detail_back")
        tap("reports_back");tap("report_open_DEBTS")
        amount("report_debt_total_PAYABLE",100000);amount("report_debt_total_RECEIVABLE",40000)
        tap("report_debt_${pair.first}");waitFor("screen_debt_detail")
        assertEquals(100000L,runBlocking {graph.db.debtDao().find(pair.first)!!.remainingCachedMinor})
        assertEquals(0,runBlocking {graph.db.movementDao().count()})
    }
}
