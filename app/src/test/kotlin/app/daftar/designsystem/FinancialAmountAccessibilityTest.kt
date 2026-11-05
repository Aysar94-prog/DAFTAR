package app.daftar.designsystem

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.daftar.R
import app.daftar.domain.money.Currency
import app.daftar.domain.money.Money
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], qualifiers = "ar-w320dp-h640dp")
class FinancialAmountAccessibilityTest {
    @get:Rule val compose = createComposeRule()

    @Test fun dashboardKeepsLabelVisibleWithLargeAmountAtTwoHundredPercent() = checkRow(false)
    @Test fun reportsKeepLabelVisibleWithLargeAmountAtTwoHundredPercent() = checkRow(true)

    private fun checkRow(report: Boolean) {
        var label = ""
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
                DaftarTheme {
                    label = stringResource(R.string.rpt_total_in)
                    Box(Modifier.width(272.dp)) {
                        val amount = Money(Money.maxFor(Currency.JOD), Currency.JOD)
                        if (report) app.daftar.feature.reports.AmountRow(R.string.rpt_total_in, amount, "amount", true)
                        else app.daftar.feature.dashboard.AmountRow(R.string.rpt_total_in, amount, "amount", true)
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText(label, useUnmergedTree = true).assertIsDisplayed()
    }
}
