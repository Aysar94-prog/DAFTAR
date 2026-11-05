package app.daftar.work

import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkInfo
import androidx.work.WorkManager
import app.daftar.MainActivity
import app.daftar.data.ops.NewObligation
import app.daftar.domain.Outcome
import app.daftar.domain.money.Currency
import app.daftar.domain.money.Money
import app.daftar.domain.obligation.ObligationType
import app.daftar.domain.reminder.ReminderKey
import app.daftar.domain.reminder.ReminderPlanner
import app.daftar.domain.reminder.ReminderTargetType
import dagger.hilt.android.EntryPointAccessors
import java.time.LocalTime
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.Assert.assertTrue
import app.daftar.domain.check.*
import app.daftar.data.ops.NewDebt
import app.daftar.domain.debt.OriginationType
import androidx.compose.ui.test.performScrollTo

@RunWith(AndroidJUnit4::class)
class ScheduleFlowTest {
    @org.junit.Before fun enableFrameworkAccessibilityChecks() { compose.enableAccessibilityChecks() }

    @get:Rule val compose=createAndroidComposeRule<MainActivity>()
    private val context:Context=ApplicationProvider.getApplicationContext()
    private fun waitFor(tag:String)=compose.waitUntil(30_000) { compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty() }
    private fun type()="482916".forEach { compose.onNodeWithTag("key_$it").performClick() }
    @Test fun filtersCalendarAgendaAndTimelineOpenTheCorrectCheckOrDebt() {
        waitFor("screen_intro"); compose.onNode(hasText("ابدأ")).performClick()
        waitFor("screen_pin_SETUP_ENTER");type();waitFor("screen_pin_SETUP_CONFIRM");type()
        app.daftar.test.chooseNewBook(compose,compose::waitUntil); waitFor("screen_currency_setup");compose.onNodeWithTag("currency_JOD").performClick();compose.onNodeWithTag("setup_finish").performClick();waitFor("screen_HOME")
        val graph=EntryPointAccessors.fromApplication(context,ReminderEntryPoint::class.java).ledgerGraph()
        val due=graph.clock.today().plusDays(1)
        val ids=runBlocking {
            val c=(graph.ops.createCheckDraft("UI:${UUID.randomUUID()}") as Outcome.Ok).value.value
            val f=CheckFields("schedule",Money(60000,Currency.JOD),due,CheckPurpose.OTHER_PAYMENT,CheckPurpose.OTHER_PAYMENT.classification)
            graph.ops.activateCheck("UI:${UUID.randomUUID()}",c,1,f)
            val d=(graph.ops.createDebt("UI:${UUID.randomUUID()}",NewDebt(OriginationType.CREDIT_PURCHASE,"person",Money(100000,Currency.JOD),graph.clock.today(),dueDate=due,categoryId="sys.expense.food")) as Outcome.Ok).value.value
            graph.ops.linkDebtCheck("UI:${UUID.randomUUID()}",d,c,CheckLinkType.COVERS,Money(60000,Currency.JOD))
            c to d
        }
        compose.onNodeWithTag("tab_UPCOMING").performClick();waitFor("upcoming_filter_CHECK")
        compose.onNodeWithTag("upcoming_filter_CHECK").performClick();waitFor("upcoming_row_${ids.first}")
        compose.onNodeWithTag("upcoming_row_${ids.first}").performClick();waitFor("check_detail_number");compose.onNodeWithTag("check_detail_back").performClick()
        waitFor("upcoming_filter_DEBT");compose.onNodeWithTag("upcoming_filter_DEBT").performClick();waitFor("upcoming_row_${ids.second}")
        compose.onNodeWithTag("upcoming_row_${ids.second}").performClick();waitFor("debt_detail_back");compose.onNodeWithTag("debt_detail_back").performClick()
        waitFor("upcoming_filter_ALL");compose.onNodeWithTag("upcoming_filter_ALL").performClick()
        compose.onNodeWithTag("view_CALENDAR").performClick();waitFor("calendar_day_$due")
        compose.onNodeWithTag("calendar_day_$due").performScrollTo().performClick();waitFor("calendar_item_${ids.first}")
        compose.onNodeWithTag("calendar_item_${ids.first}").performScrollTo().performClick();waitFor("check_detail_number");compose.onNodeWithTag("check_detail_back").performClick()
        waitFor("view_AGENDA")
        compose.onNodeWithTag("view_AGENDA").performClick()
        waitFor("calendar_item_${ids.second}")
        compose.onNodeWithTag("tab_TRANSACTIONS").performClick();waitFor("view_TIMELINE");compose.onNodeWithTag("view_TIMELINE").performClick()
        waitFor("timeline_filter_DEBTS");compose.onNodeWithTag("timeline_filter_DEBTS").performClick();waitFor("timeline_expected_${ids.second}")
        compose.onNodeWithTag("timeline_expected_${ids.second}").performClick();waitFor("screen_debt_detail")
        assertEquals(100000L,runBlocking { graph.db.debtDao().find(ids.second)!!.remainingCachedMinor })
        assertTrue(runBlocking { graph.db.movementDao().all() }.isEmpty())
        val movement = runBlocking {
            val c=graph.db.checkDao().find(ids.first)!!
            graph.ops.payCheckManually("UI:${UUID.randomUUID()}",c.id,c.version,graph.clock.today())
            val m=graph.db.checkDao().liveSettlement(c.id)!!.movementId
            graph.ops.applyMovementToDebt("UI:${UUID.randomUUID()}",ids.second,graph.db.debtDao().find(ids.second)!!.version,m,Money(60000,Currency.JOD),confirmReclassification=true)
            m
        }
        compose.onNodeWithTag("debt_detail_back").performClick(); waitFor("timeline_actual_$movement")
        val description=compose.onNodeWithTag("timeline_actual_$movement").fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.ContentDescription].joinToString()
        assertTrue(description.contains(context.getString(app.daftar.R.string.badge_source_check)))
        assertTrue(description.contains(context.getString(app.daftar.R.string.badge_source_debt)))
        compose.onNodeWithTag("timeline_filter_CHECKS").performClick();waitFor("timeline_actual_$movement")
        assertEquals(1,compose.onAllNodes(hasTestTag("timeline_actual_$movement")).fetchSemanticsNodes().size)
    }
}
