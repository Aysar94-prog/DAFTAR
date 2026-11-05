package app.daftar.designsystem

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.LayoutDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DesignSystemTest {

    private fun FinancialColors.statusTokens() = mapOf(
        "moneyIn" to moneyIn,
        "moneyOut" to moneyOut,
        "upcoming" to upcoming,
        "review" to review,
        "assumed" to assumed,
    )

    // M01-P01-T03 acceptance: every status token meets WCAG AA (4.5:1) on its surface, in both modes.
    @Test
    fun statusColorsMeetAaContrastInLightMode() = assertAa("light", LightFinancialColors)

    @Test
    fun statusColorsMeetAaContrastInDarkMode() = assertAa("dark", DarkFinancialColors)

    private fun assertAa(mode: String, colors: FinancialColors) {
        colors.statusTokens().forEach { (name, color) ->
            val ratio = contrastRatio(color, colors.surface)
            assertTrue("$mode $name contrast $ratio < $WCAG_AA_NORMAL_TEXT", ratio >= WCAG_AA_NORMAL_TEXT)
        }
    }

    @Test
    fun statusColorsAreDistinctWithinAMode() {
        assertEquals(5, LightFinancialColors.statusTokens().values.toSet().size)
        assertEquals(5, DarkFinancialColors.statusTokens().values.toSet().size)
    }

    @Test
    fun contrastRatioMatchesWcagReferenceValues() {
        assertEquals(21f, contrastRatio(Color.Black, Color.White), 0.01f)
        assertEquals(1f, contrastRatio(Color.White, Color.White), 0.0001f)
    }

    @Test
    fun arabicResourcesAreRtlAndOnlyExplicitLtrIsLtr() {
        assertEquals(LayoutDirection.Rtl, layoutDirectionOf("rtl"))
        assertEquals(LayoutDirection.Ltr, layoutDirectionOf(" LTR "))
        assertEquals(LayoutDirection.Rtl, layoutDirectionOf("unexpected")) // Arabic-first default
    }
}
