package app.daftar.navigation

import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.daftar.designsystem.DaftarTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Compose UI test on the JVM via Robolectric (no emulator). Tab switching through the real app
 * (Hilt + encrypted database) is covered end to end by the instrumented LedgerFlowTest.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class TabNavigationRobolectricTest {

    @get:Rule
    val compose = createComposeRule()

    // RTL is enforced by the theme even when the device locale is English.
    @Test
    @Config(qualifiers = "en")
    fun themeIsRightToLeftOnAnEnglishDevice() {
        var direction: LayoutDirection? = null
        compose.setContent { DaftarTheme { direction = LocalLayoutDirection.current } }
        compose.waitForIdle()
        assertEquals(LayoutDirection.Rtl, direction)
    }
}
