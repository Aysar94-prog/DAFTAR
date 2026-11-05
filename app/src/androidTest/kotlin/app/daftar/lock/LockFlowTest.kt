package app.daftar.lock

import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks

import android.view.WindowManager
import androidx.compose.ui.test.SemanticsNodeInteractionsProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.daftar.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * M01-P02-T03 gate: the real PIN screen with the real Keystore-backed verifier. The orchestrator
 * clears app data before each test, so every test starts on first run.
 */
@RunWith(AndroidJUnit4::class)
class LockFlowTest {
    @org.junit.Before fun enableFrameworkAccessibilityChecks() { compose.enableAccessibilityChecks() }


    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    private val pin = "482916"

    private fun waitFor(tag: String, timeoutMs: Long = 30_000) =
        compose.waitUntil(timeoutMs) { compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty() }

    private fun waitForMessage(fragment: String, timeoutMs: Long = 20_000) = compose.waitUntil(timeoutMs) {
        compose.onAllNodes(hasTestTag("pin_message")).fetchSemanticsNodes()
            .any { it.config.toString().contains(fragment) }
    }

    private fun type(digits: String) = digits.forEach { compose.onNodeWithTag("key_$it").performClick() }

    private fun enroll() {
        waitFor("screen_intro")
        compose.onNodeWithText("ابدأ").performClick()
        waitFor("screen_pin_SETUP_ENTER")
        type(pin)
        waitFor("screen_pin_SETUP_CONFIRM")
        type(pin)
        app.daftar.test.chooseNewBook(compose,compose::waitUntil); waitFor("screen_currency_setup") // first screen after unlock on a fresh install (M02-P03)
    }

    private fun sendToBackgroundAndBack() {
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        Thread.sleep(1_500) // ProcessLifecycleOwner dispatches ON_STOP ~700 ms after the last activity stops.
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
    }

    private fun SemanticsNodeInteractionsProvider.assertNoFinancialScreen() {
        onNodeWithTag("screen_HOME").assertDoesNotExist()
        onNodeWithTag("screen_currency_setup").assertDoesNotExist()
        onNodeWithTag("tab_HOME").assertDoesNotExist()
    }

    // TC-LOCK-01: first-time setup, including rejection of a weak PIN.
    @Test
    fun firstTimeSetupRejectsWeakPinThenEnrolls() {
        waitFor("screen_intro")
        compose.assertNoFinancialScreen()
        compose.onNodeWithText("ابدأ").performClick()
        waitFor("screen_pin_SETUP_ENTER")
        type("123456")
        compose.onNodeWithText("الرمز متسلسل وسهل التخمين. اختر رمزاً آخر.").assertIsDisplayed()
        type(pin)
        waitFor("screen_pin_SETUP_CONFIRM")
        type(pin)
        app.daftar.test.chooseNewBook(compose,compose::waitUntil); waitFor("screen_currency_setup") // first screen after unlock on a fresh install (M02-P03)
    }

    // The PIN is optional: skip at setup opens the app and background/return does not ask for a PIN.
    @Test
    fun skippingPinSetupOpensAppAndNeverLocks() {
        waitFor("screen_intro")
        compose.onNodeWithText("ابدأ").performClick()
        waitFor("screen_pin_SETUP_ENTER")
        compose.onNodeWithTag("pin_skip").performClick()
        app.daftar.test.chooseNewBook(compose,compose::waitUntil); waitFor("screen_currency_setup")
        sendToBackgroundAndBack()
        waitFor("screen_currency_setup")
        compose.onNodeWithTag("screen_pin_UNLOCK").assertDoesNotExist()
    }

    // TC-LOCK-02, TC-LOCK-03, TC-LOCK-07: background relock, wrong PIN rejected, correct PIN unlocks.
    @Test
    fun relockAfterBackgroundThenWrongAndCorrectPin() {
        enroll()
        sendToBackgroundAndBack()
        waitFor("screen_pin_UNLOCK")
        compose.assertNoFinancialScreen()
        type("111112")
        waitForMessage("رمز غير صحيح")
        compose.assertNoFinancialScreen()
        type(pin)
        app.daftar.test.chooseNewBook(compose,compose::waitUntil); waitFor("screen_currency_setup") // first screen after unlock on a fresh install (M02-P03)
    }

    // TC-LOCK-04 (device part): five wrong PINs disable the keypad with a countdown.
    @Test
    fun fiveWrongPinsDisableKeypad() {
        enroll()
        sendToBackgroundAndBack()
        waitFor("screen_pin_UNLOCK")
        // Wait for each attempt's result (PBKDF2 is slow on emulators; input is ignored while busy).
        for (attempt in 1..4) {
            type("111112")
            waitForMessage("تبقى ${5 - attempt}")
        }
        type("111112")
        waitForMessage("حاول بعد")
        compose.onNodeWithTag("key_4").assertIsNotEnabled()
        compose.assertNoFinancialScreen()
    }

    // TC-LOCK-05: Back on the lock screen leaves the app without revealing anything.
    @Test
    fun backOnLockScreenFinishesActivity() {
        enroll()
        sendToBackgroundAndBack()
        waitFor("screen_pin_UNLOCK")
        // Dispatch Back the way the system does, to the OnBackPressedDispatcher the lock screen uses.
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        compose.waitUntil(10_000) { compose.activityRule.scenario.state == Lifecycle.State.DESTROYED }
    }

    // TC-LOCK-06 (device part): recreating the activity while locked keeps it locked.
    @Test
    fun recreationWhileLockedStaysLocked() {
        enroll()
        sendToBackgroundAndBack()
        waitFor("screen_pin_UNLOCK")
        compose.activityRule.scenario.recreate()
        waitFor("screen_pin_UNLOCK")
        compose.assertNoFinancialScreen()
    }

    // TC-LOCK-08: screenshots and recent-apps previews are blocked.
    @Test
    fun windowIsSecure() {
        waitFor("screen_intro")
        compose.activityRule.scenario.onActivity { activity ->
            val flags = activity.window.attributes.flags
            assertTrue(flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
        }
        assertEquals(Lifecycle.State.RESUMED, compose.activityRule.scenario.state)
    }
}
