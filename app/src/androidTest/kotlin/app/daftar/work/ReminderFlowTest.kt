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

/**
 * M03-P03 on a device: the real WorkManager worker, NotificationManager and permission flow.
 * The orchestrator clears app data (and runtime permissions) before each test.
 */
@RunWith(AndroidJUnit4::class)
class ReminderFlowTest {
    @org.junit.Before fun enableFrameworkAccessibilityChecks() { compose.enableAccessibilityChecks() }


    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val pin = "482916"
    private val entry get() = EntryPointAccessors.fromApplication(context, ReminderEntryPoint::class.java)

    private fun waitFor(tag: String, timeoutMs: Long = 20_000) =
        compose.waitUntil(timeoutMs) { compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty() }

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

    private fun activeIds(): List<Int> =
        context.getSystemService(NotificationManager::class.java).activeNotifications.map { it.id }

    private fun eventually(timeoutMs: Long = 20_000, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            if (condition()) return
            Thread.sleep(200)
        }
        throw AssertionError("condition not met within $timeoutMs ms")
    }

    // TC-NTF-01/02/04 + TC-NTF-08 wiring: one notification per reminder, never duplicated by another
    // worker run, withdrawn once paid; the daily periodic work is registered at start.
    @Test
    fun reminderIsPostedOnceAndWithdrawnWhenPaid() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            InstrumentationRegistry.getInstrumentation().uiAutomation
                .grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        onboard()
        val wm = WorkManager.getInstance(context)
        assertEquals(1, wm.getWorkInfosForUniqueWork(ReminderScheduler.WORK_DAILY).get().count { it.state == WorkInfo.State.ENQUEUED })

        val graph = entry.ledgerGraph()
        val id = runBlocking {
            entry.reminderSettings().setTime(LocalTime.MIDNIGHT) // so "1 day before" is due right now
            val due = graph.clock.today().plusDays(1)
            val r = graph.ops.createObligation("UI:${UUID.randomUUID()}", NewObligation(ObligationType.BILL, "فاتورة اختبار",
                Money(1_000, Currency.JOD), "sys.expense.bills", due, reminderOffsets = ReminderPlanner.maskOf(setOf(1))))
            (r as Outcome.Ok).value.value
        }
        val notificationId = ReminderPlanner.notificationId(ReminderKey(ReminderTargetType.OBLIGATION, id, 0, 1))

        // The running app reconciles after the change; the worker then runs too and must not duplicate.
        eventually { notificationId in activeIds() }
        entry.reminderScheduler().runNow()
        eventually { wm.getWorkInfosForUniqueWork(ReminderScheduler.WORK_NOW).get().all { it.state == WorkInfo.State.SUCCEEDED } }
        assertEquals(1, activeIds().count { it == notificationId })
        assertEquals(1, runBlocking { graph.db.reminderLogDao().all() }.size)

        runBlocking {
            val o = graph.db.obligationDao().find(id)!!
            graph.ops.payObligation(id, o.dueRevision, o.version, Money(1_000, Currency.JOD), graph.clock.today())
        }
        eventually { notificationId !in activeIds() }
    }

    // TC-NTF-06 + SCR-42: without permission, saving the first bill with reminders explains and asks;
    // "Later" leaves a persistent "reminders off" badge in Upcoming.
    @Test
    fun deniedPermissionShowsRationaleThenBadge() {
        assumeTrue("POST_NOTIFICATIONS is a runtime permission from API 33", Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
        onboard()
        compose.onNodeWithTag("fab_quick_add").performClick()
        waitFor("quick_bill")
        compose.onNodeWithTag("quick_bill").performClick()
        waitFor("screen_obligation_form")
        waitFor("obl_category_sys.expense.bills")
        compose.onNodeWithTag("obl_title").performTextInput("إنترنت")
        compose.onNodeWithTag("obl_amount").performTextInput("20")
        compose.onNodeWithTag("obl_save").performClick()
        waitFor("notification_rationale")
        compose.onNodeWithTag("permission_later").performClick()
        waitFor("screen_UPCOMING")
        waitFor("reminders_off_badge")
    }
}
