package app.daftar.lock

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.daftar.designsystem.DaftarTheme
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** Layout regressions only; the official device accessibility framework is a separate gate. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], qualifiers = "ar-w320dp-h640dp")
class PinAccessibilityTest {
    @get:Rule val compose = createComposeRule()

    @Test fun arabicPinErrorIsNotClippedAtTwoHundredPercent() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
                DaftarTheme {
                    PinScreen(PinUiState(mode = PinMode.UNLOCK, error = PinError.STORAGE), {}, {})
                }
            }
        }
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithTag("pin_message").performSemanticsAction(SemanticsActions.GetTextLayoutResult) {
            assertTrue(it(layouts))
        }
        assertTrue("Arabic message must have a measured layout", layouts.isNotEmpty())
        val height = compose.onNodeWithTag("pin_message").fetchSemanticsNode().boundsInRoot.height
        layouts.forEach {
            assertFalse("PIN error overflow at 200%", it.hasVisualOverflow)
            assertTrue("PIN error last line exceeds visible height: ${it.getLineBottom(it.lineCount - 1)} > $height",
                it.getLineBottom(it.lineCount - 1) <= height + 1f)
        }
    }
}
