package app.daftar.designsystem

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import app.daftar.R

/**
 * Layout direction follows the language of the resources actually shown, not the device locale:
 * Arabic resources (the default) declare "rtl", so an Arabic UI is RTL even on an English phone.
 */
fun layoutDirectionOf(resourceValue: String): LayoutDirection =
    if (resourceValue.trim().equals("ltr", ignoreCase = true)) LayoutDirection.Ltr else LayoutDirection.Rtl

// Tajawal (SIL OFL, license in assets/fonts/tajawal-OFL.txt): a bundled Arabic font so the app's
// look does not depend on the device vendor's Arabic typeface. Generous line heights keep Arabic
// diacritics and descenders from clipping at 200% font scale.
private val Arabic = FontFamily(
    Font(R.font.tajawal_regular, FontWeight.Normal),
    Font(R.font.tajawal_medium, FontWeight.Medium),
    Font(R.font.tajawal_bold, FontWeight.SemiBold),
    Font(R.font.tajawal_bold, FontWeight.Bold),
)

internal val DaftarTypography = Typography(
    displaySmall = TextStyle(fontFamily = Arabic, fontWeight = FontWeight.SemiBold, fontSize = 34.sp, lineHeight = 48.sp),
    headlineLarge = TextStyle(fontFamily = Arabic, fontWeight = FontWeight.SemiBold, fontSize = 30.sp, lineHeight = 42.sp),
    headlineMedium = TextStyle(fontFamily = Arabic, fontWeight = FontWeight.SemiBold, fontSize = 26.sp, lineHeight = 36.sp),
    titleLarge = TextStyle(fontFamily = Arabic, fontWeight = FontWeight.SemiBold, fontSize = 22.sp, lineHeight = 32.sp),
    titleMedium = TextStyle(fontFamily = Arabic, fontWeight = FontWeight.Medium, fontSize = 17.sp, lineHeight = 26.sp),
    bodyLarge = TextStyle(fontFamily = Arabic, fontSize = 17.sp, lineHeight = 28.sp),
    bodyMedium = TextStyle(fontFamily = Arabic, fontSize = 15.sp, lineHeight = 24.sp),
    labelLarge = TextStyle(fontFamily = Arabic, fontWeight = FontWeight.Medium, fontSize = 15.sp, lineHeight = 22.sp),
    labelMedium = TextStyle(fontFamily = Arabic, fontWeight = FontWeight.Medium, fontSize = 13.sp, lineHeight = 20.sp),
)

@Composable
fun DaftarTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val financialColors = if (darkTheme) DarkFinancialColors else LightFinancialColors
    val direction = layoutDirectionOf(stringResource(R.string.layout_direction))
    CompositionLocalProvider(
        LocalFinancialColors provides financialColors,
        LocalLayoutDirection provides direction,
    ) {
        MaterialTheme(
            colorScheme = if (darkTheme) DaftarDarkScheme else DaftarLightScheme,
            typography = DaftarTypography,
            content = content,
        )
    }
}

object DaftarThemeTokens {
    val financial: FinancialColors
        @Composable get() = LocalFinancialColors.current
}
