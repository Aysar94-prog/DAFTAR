package app.daftar.lock

import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks

import android.app.KeyguardManager
import android.content.Context
import android.view.WindowManager
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.daftar.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * M06-P02-T01 gate (TC-LOCK-09, 11, 12): SCR-38/39 on the real app. The orchestrator clears app data
 * before each test. The system credential prompt of TC-LOCK-10 cannot be driven by instrumentation;
 * its logic is unit-tested and the prompt itself is a manual check (09 §3).
 */
@RunWith(AndroidJUnit4::class)
class SecuritySettingsFlowTest {
    @org.junit.Before fun enableFrameworkAccessibilityChecks() { compose.enableAccessibilityChecks() }


    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    private val pin = "482916"
    private val newPin = "739150"

    private fun waitFor(tag: String, timeoutMs: Long = 30_000) =
        compose.waitUntil(timeoutMs) { compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty() }

    private fun tap(tag: String) { waitFor(tag); compose.onNodeWithTag(tag).performScrollTo().performClick() }

    /** For screens that are not scrollable (PIN pad). */
    private fun click(tag: String) { waitFor(tag); compose.onNodeWithTag(tag).performClick() }

    private fun type(digits: String) = digits.forEach { compose.onNodeWithTag("key_$it").performClick() }

    private fun enrollAndOpenSecurity() {
        waitFor("screen_intro")
        compose.onNodeWithText("ابدأ").performClick()
        waitFor("screen_pin_SETUP_ENTER"); type(pin)
        waitFor("screen_pin_SETUP_CONFIRM"); type(pin)
        app.daftar.test.chooseNewBook(compose, compose::waitUntil)
        waitFor("screen_currency_setup")
        compose.onNodeWithTag("currency_JOD").performClick()
        compose.onNodeWithTag("setup_finish").performClick()
        tap("open_settings"); tap("settings_security"); waitFor("screen_security")
    }

    private fun sendToBackgroundAndBack() {
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        Thread.sleep(1_500) // ProcessLifecycleOwner dispatches ON_STOP ~700 ms after the last activity stops.
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
    }

    private fun waitForMessage(fragment: String) = compose.waitUntil(20_000) {
        compose.onAllNodes(hasTestTag("pin_message")).fetchSemanticsNodes().any { it.config.toString().contains(fragment) }
    }

    private fun isSecureFlagSet(): Boolean {
        var set = false
        compose.activityRule.scenario.onActivity { set = it.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0 }
        return set
    }

    // PIN is optional: skip at setup, enable it later from Settings; it then relocks and unlocks normally.
    @Test
    fun skippedPinCanBeEnabledLaterFromSettings() {
        waitFor("screen_intro")
        compose.onNodeWithText("ابدأ").performClick()
        waitFor("screen_pin_SETUP_ENTER"); click("pin_skip")
        app.daftar.test.chooseNewBook(compose, compose::waitUntil)
        waitFor("screen_currency_setup")
        compose.onNodeWithTag("currency_JOD").performClick()
        compose.onNodeWithTag("setup_finish").performClick()
        tap("open_settings"); tap("settings_security"); waitFor("screen_security")
        compose.onNodeWithTag("timeout_0").assertDoesNotExist()
        tap("security_change_pin")
        waitFor("screen_pin_CHANGE_ENTER"); type(pin)
        waitFor("screen_pin_CHANGE_CONFIRM"); type(pin)
        waitFor("screen_security")
        sendToBackgroundAndBack()
        waitFor("screen_pin_UNLOCK")
        type(pin)
        waitFor("open_settings")
    }

    // TC-LOCK-09: change PIN; the old PIN stops working after the next lock.
    @Test
    fun changePinReplacesTheOldPin() {
        enrollAndOpenSecurity()
        tap("security_change_pin")
        waitFor("screen_pin_CHANGE_CURRENT"); type(pin)
        waitFor("screen_pin_CHANGE_ENTER"); type(newPin)
        waitFor("screen_pin_CHANGE_CONFIRM"); type(newPin)
        waitFor("screen_security")
        sendToBackgroundAndBack()
        waitFor("screen_pin_UNLOCK")
        type(pin)
        waitForMessage("رمز غير صحيح")
        type(newPin)
        waitFor("open_settings") // unlocked: the new PIN works (the in-app stack restarts at Home after a relock)
    }

    // TC-LOCK-09: a wrong current PIN does not open the new-PIN step.
    @Test
    fun changePinRejectsWrongCurrentPin() {
        enrollAndOpenSecurity()
        tap("security_change_pin")
        waitFor("screen_pin_CHANGE_CURRENT"); type("111112")
        waitForMessage("رمز غير صحيح")
        compose.onNodeWithTag("screen_pin_CHANGE_ENTER").assertDoesNotExist()
    }

    // TC-LOCK-11 (and the device-lock branch of TC-LOCK-10): SCR-39 offers the path that matches the device.
    @Test
    fun forgotPinOffersTheRecoveryPathForThisDevice() {
        waitFor("screen_intro")
        compose.onNodeWithText("ابدأ").performClick()
        waitFor("screen_pin_SETUP_ENTER"); type(pin)
        waitFor("screen_pin_SETUP_CONFIRM"); type(pin)
        app.daftar.test.chooseNewBook(compose, compose::waitUntil)
        waitFor("screen_currency_setup")
        sendToBackgroundAndBack()
        waitFor("screen_pin_UNLOCK")
        click("forgot_pin")
        waitFor("screen_pin_FORGOT")
        val secure = (compose.activity.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager).isDeviceSecure
        if (secure) {
            waitFor("recover_device")
            compose.onNodeWithTag("erase_confirmation").assertDoesNotExist()
        } else {
            waitFor("erase_confirmation")
            compose.onNodeWithTag("recover_device").assertDoesNotExist()
            compose.onNodeWithTag("erase_confirm").assertIsNotEnabled()
            compose.onNodeWithTag("erase_confirmation").performTextInput("حذف")
            compose.onNodeWithTag("erase_confirm").assertIsNotEnabled()
        }
        // Back returns to the PIN screen with nothing deleted: the old PIN still unlocks.
        tap("recover_back")
        waitFor("screen_pin_UNLOCK"); type(pin)
        app.daftar.test.chooseNewBook(compose, compose::waitUntil) // a relock restarts the first-run choice
        waitFor("screen_currency_setup")
    }

    // TC-LOCK-11: the exact typed word is required to enable the delete button (never pressed here).
    @Test
    fun deleteButtonNeedsTheExactConfirmationWord() {
        waitFor("screen_intro")
        compose.onNodeWithText("ابدأ").performClick()
        waitFor("screen_pin_SETUP_ENTER"); type(pin)
        waitFor("screen_pin_SETUP_CONFIRM"); type(pin)
        app.daftar.test.chooseNewBook(compose, compose::waitUntil)
        waitFor("screen_currency_setup")
        sendToBackgroundAndBack()
        waitFor("screen_pin_UNLOCK")
        click("forgot_pin")
        waitFor("screen_pin_FORGOT")
        val secure = (compose.activity.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager).isDeviceSecure
        if (!secure) {
            waitFor("erase_confirmation")
            compose.onNodeWithTag("erase_confirmation").performTextInput(LockViewModel.ERASE_CONFIRMATION)
            compose.onNodeWithTag("erase_confirm").assertIsEnabled()
        } else {
            waitFor("recover_device")
        }
    }

    // TC-LOCK-12: lock timeout.
    @Test
    fun lockTimeoutChangesWhenTheAppRelocks() {
        enrollAndOpenSecurity()
        compose.onNodeWithTag("timeout_60000").performScrollTo().performClick()
        Thread.sleep(1_000) // DataStore write + collector hand the value to the lock controller
        sendToBackgroundAndBack()
        waitFor("screen_security") // within one minute: still unlocked
        compose.onNodeWithTag("timeout_0").performScrollTo().performClick()
        Thread.sleep(1_000)
        sendToBackgroundAndBack()
        waitFor("screen_pin_UNLOCK")
    }

    // TC-LOCK-12: screenshot / recents privacy key (OQ-11).
    @Test
    fun screenPrivacySwitchTogglesFlagSecure() {
        enrollAndOpenSecurity()
        assertTrue(isSecureFlagSet())
        tap("screen_privacy")
        compose.waitUntil(10_000) { !isSecureFlagSet() }
        tap("screen_privacy")
        compose.waitUntil(10_000) { isSecureFlagSet() }
        assertEquals(Lifecycle.State.RESUMED, compose.activityRule.scenario.state)
    }
}
