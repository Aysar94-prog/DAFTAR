package app.daftar.benchmarks

import android.content.ComponentName
import android.content.Intent
import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Assert.assertTrue
import org.json.JSONObject

internal const val TARGET = "app.daftar.benchmark"
internal val device: UiDevice get() = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
internal fun waitTag(tag: String, timeout: Long = 30_000) {
    assertTrue("Missing UI tag $tag", device.wait(Until.hasObject(By.res(tag)), timeout))
}
internal fun tap(tag: String) { waitTag(tag); device.findObject(By.res(tag)).click() }
internal fun prepareFixture() {
    device.wakeUp()
    device.executeShellCommand("wm dismiss-keyguard")
    val context = InstrumentationRegistry.getInstrumentation().context
    context.startActivity(Intent().setComponent(ComponentName(TARGET, "app.daftar.benchmark.PerformanceFixtureActivity"))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
    assertTrue("Synthetic fixture failed/not ready", device.wait(Until.hasObject(By.text("BENCHMARK_FIXTURE_READY")), 300_000))
    val proofText = device.executeShellCommand("cat /sdcard/Android/data/$TARGET/files/benchmark-fixture.json").trim()
    val proof = JSONObject(proofText)
    assertTrue(proof.getBoolean("ready") && proof.getBoolean("synthetic") && proof.getBoolean("ocrSmokePassed") &&
        proof.getInt("movements") == 10_000 && proof.getInt("documents") == 500 && proof.getInt("links") == 500)
    android.util.Log.i("DaftarBenchmarkFixture", proofText)
    device.executeShellCommand("am force-stop $TARGET")
}
internal fun unlock() {
    waitTag("screen_pin_UNLOCK")
    "482916".forEach { tap("key_$it") }
    waitTag("dashboard_balance_JOD")
    device.waitForIdle()
}
internal fun MacrobenchmarkScope.openLocked() {
    startActivityAndWait()
    waitTag("screen_pin_UNLOCK")
}
internal fun openTransactions() {
    tap("tab_TRANSACTIONS"); waitTag("tx_list")
    device.waitForIdle()
}
internal fun scrollTransactions() {
    val width = device.displayWidth; val height = device.displayHeight
    repeat(6) {
        device.swipe(width / 2, height * 3 / 4, width / 2, height / 3, 20)
    }
}
