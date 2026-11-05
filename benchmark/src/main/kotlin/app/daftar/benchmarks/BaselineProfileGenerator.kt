package app.daftar.benchmarks

import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BaselineProfileGenerator {
    @get:Rule val profile = BaselineProfileRule()
    @Before fun fixture() = prepareFixture()
    @Test fun coldStart() = profile.collect(packageName = TARGET, includeInStartupProfile = true) {
        killProcess()
        startActivityAndWait()
        waitTag("screen_pin_UNLOCK")
    }
    @Test fun criticalJourneys() = profile.collect(packageName = TARGET, includeInStartupProfile = false) {
        killProcess()
        startActivityAndWait()
        unlock()
        openTransactions()
        scrollTransactions()
    }
}
