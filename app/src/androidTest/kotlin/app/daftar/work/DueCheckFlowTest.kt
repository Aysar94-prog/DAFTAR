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

@RunWith(AndroidJUnit4::class)
class DueCheckFlowTest {
    @org.junit.Before fun enableFrameworkAccessibilityChecks() { compose.enableAccessibilityChecks() }

    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val entry get() = EntryPointAccessors.fromApplication(context, ReminderEntryPoint::class.java)
    private fun waitFor(tag: String) = compose.waitUntil(30_000) { compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty() }
    private fun type() = "482916".forEach { compose.onNodeWithTag("key_$it").performClick() }
    @Test fun notificationOnlyNavigatesThroughLockAndReviewReclassificationKeepsOneMovement() {
        if (Build.VERSION.SDK_INT >= 33) InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        waitFor("screen_intro"); compose.onNode(hasText("ابدأ")).performClick()
        waitFor("screen_pin_SETUP_ENTER"); type(); waitFor("screen_pin_SETUP_CONFIRM"); type()
        app.daftar.test.chooseNewBook(compose,compose::waitUntil); waitFor("screen_currency_setup"); compose.onNodeWithTag("currency_JOD").performClick(); compose.onNodeWithTag("setup_finish").performClick(); waitFor("screen_HOME")
        val graph=entry.ledgerGraph()
        val id=runBlocking {
            val draft=(graph.ops.createCheckDraft("UI:${UUID.randomUUID()}") as Outcome.Ok).value.value
            val f=CheckFields("flow",Money(60000,Currency.JOD),graph.clock.today(),CheckPurpose.OTHER_PAYMENT,CheckPurpose.OTHER_PAYMENT.classification)
            graph.ops.activateCheck("UI:${UUID.randomUUID()}",draft,1,f)
            draft
        }
        val wm=WorkManager.getInstance(context)
        val due=EntryPointAccessors.fromApplication(context,DueCheckEntryPoint::class.java)
        due.dueCheckScheduler().runNow()
        compose.waitUntil(30_000) { context.getSystemService(NotificationManager::class.java).activeNotifications.any { it.tag==AssumedPaymentNotifier.tag(id,0) } }
        val notice=context.getSystemService(NotificationManager::class.java).activeNotifications.single { it.tag==AssumedPaymentNotifier.tag(id,0) }.notification
        assertEquals(2,notice.actions.size)
        val activity = compose.activity
        val originalIntent = android.content.Intent(activity.intent)
        activity.appLockController.lockNow(); waitFor("screen_pin_UNLOCK")
        try {
        notice.actions[0].actionIntent.send()
        waitFor("screen_pin_UNLOCK")
        assertEquals("AUTO_ASSUMED",runBlocking { graph.db.movementDao().all().single().provenance })
        type(); waitFor("screen_check_detail")
        waitFor("check_confirm_payment"); compose.onNodeWithTag("check_confirm_payment").performClick()
        compose.waitUntil(20_000) { runBlocking { graph.db.movementDao().all().single().provenance=="USER_CONFIRMED" } }
        assertEquals(1,runBlocking { graph.db.movementDao().all().size })
        compose.onNodeWithTag("check_detail_back").performClick(); waitFor("screen_HOME")
        compose.onNodeWithTag("open_check_review").performClick(); waitFor("screen_check_review")
        waitFor("review_expense_$id"); compose.onNodeWithTag("review_expense_$id").performClick(); waitFor("review_category_sys.expense.food")
        compose.onNodeWithTag("review_category_sys.expense.food").performClick(); waitFor("review_changed")
        assertEquals("EXPENSE",runBlocking { graph.db.movementDao().all().single().classification })
        assertEquals(1,runBlocking { graph.db.movementDao().all().size })
        assertTrue(wm.getWorkInfosForUniqueWork(DueCheckScheduler.WORK_PERIODIC).get().isNotEmpty())
        } finally {
            // ActivityScenario tracks its original launch Intent; a real notification changes it.
            InstrumentationRegistry.getInstrumentation().runOnMainSync { activity.intent = originalIntent }
        }
    }
}
