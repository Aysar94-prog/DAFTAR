package app.daftar.lock

import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.tryPerformAccessibilityChecks
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.platform.testTag
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.daftar.designsystem.DaftarTheme
import app.daftar.designsystem.AccessibleSheetDragHandle
import org.junit.Rule
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith

/** Real framework checks; manual Arabic TalkBack is still required for QA acceptance. */
@RunWith(AndroidJUnit4::class)
class LockAccessibilityTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @OptIn(ExperimentalMaterial3Api::class)
    @Test fun sheetHandleMeetsTouchTargetRequirement() {
        compose.enableAccessibilityChecks()
        compose.setContent {
            DaftarTheme {
                ModalBottomSheet(onDismissRequest = {},
                    dragHandle = { AccessibleSheetDragHandle(Modifier.testTag("sheet_drag_handle")) }) {
                    Text("إضافة سريعة")
                }
            }
        }
        compose.onNodeWithTag("sheet_drag_handle", useUnmergedTree = true).assertWidthIsAtLeast(48.dp)
        compose.onRoot().tryPerformAccessibilityChecks()
    }

    @Test fun frameworkRejectsAnUnlabelledTouchTarget() {
        compose.enableAccessibilityChecks()
        compose.setContent { DaftarTheme { Box(Modifier.size(10.dp).clickable {}) } }
        assertThrows(
            com.google.android.apps.common.testing.accessibility.framework.integrations.espresso.AccessibilityViewCheckException::class.java,
        ) { compose.onRoot().tryPerformAccessibilityChecks() }
    }

    @Test fun introAndPinStatesInBothThemesAndFontScales() {
        val dark = mutableStateOf(false)
        val scale = mutableStateOf(1f)
        val state = mutableStateOf<PinUiState?>(null)
        compose.enableAccessibilityChecks()
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, scale.value)) {
                DaftarTheme(darkTheme = dark.value) {
                    state.value?.let { PinScreen(it, {}, {}, {}, onSkip = {}) } ?: IntroScreen {}
                }
            }
        }
        for (night in listOf(false, true)) for (font in listOf(1f, 2f)) {
            for (pin in listOf(null,
                PinUiState(PinMode.SETUP_ENTER),
                PinUiState(PinMode.UNLOCK),
                PinUiState(PinMode.SETUP_ENTER, error = PinError.WEAK_SEQUENCE),
                PinUiState(PinMode.UNLOCK, error = PinError.WRONG, attemptsBeforeLockout = 4),
                PinUiState(PinMode.UNLOCK, lockoutRemainingMs = 60_000))) {
                compose.runOnIdle { dark.value = night; scale.value = font; state.value = pin }
                compose.onRoot().tryPerformAccessibilityChecks()
            }
        }
    }
}
