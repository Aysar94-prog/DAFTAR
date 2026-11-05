package app.daftar.benchmarks

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** External-process proof: the test runner survives the target's real process death. */
@RunWith(AndroidJUnit4::class)
class ShortcutProcessTest {
    @Test fun coldShortcutAndPendingPinSurviveRealProcessDeathAndAreConsumedOnce() {
        prepareFixture() // isolated synthetic book, real enrolled verifier, then force-stop
        assertTrue(pid().isEmpty())
        device.executeShellCommand("am start -W -n $TARGET/app.daftar.navigation.ExpenseShortcutActivity -f 0x10008000")
        waitTag("screen_pin_UNLOCK")
        assertFalse(device.hasObject(By.res("amount_field")))
        killInBackground()
        resumeMain()
        waitTag("screen_pin_UNLOCK")
        assertFalse(device.hasObject(By.res("amount_field")))
        "482916".forEach { tap("key_$it") }
        waitTag("amount_field")
        assertTrue("Shortcut amount must receive input focus",
            device.wait(Until.hasObject(By.res("amount_field").focused(true)), 10_000))
        tap("form_close")
        waitTag("screen_HOME")
        // A consumed request must not replay after another real process death.
        killInBackground()
        resumeMain()
        unlock()
        assertFalse(device.hasObject(By.res("amount_field")))
        android.util.Log.i("DaftarShortcutProcess", "coldEnrolled=true;pendingSurvivedProcessDeath=true;consumedOnce=true")
    }

    private fun pid() = device.executeShellCommand("pidof $TARGET").trim()
    private fun resumeMain() {
        device.executeShellCommand("am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n $TARGET/app.daftar.MainActivity")
    }
    private fun killInBackground() {
        assertTrue("Target process must exist before kill", pid().isNotEmpty())
        device.pressHome()
        device.waitForIdle()
        SystemClock.sleep(1_500) // allow Activity saved state / ProcessLifecycleOwner ON_STOP
        val deadline = SystemClock.elapsedRealtime() + 10_000
        while (pid().isNotEmpty() && SystemClock.elapsedRealtime() < deadline) {
            device.executeShellCommand("am kill $TARGET")
            SystemClock.sleep(200)
        }
        assertTrue("am kill must actually terminate the target process", pid().isEmpty())
    }
}
