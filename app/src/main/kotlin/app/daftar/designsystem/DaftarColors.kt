package app.daftar.designsystem

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * Semantic financial status colours (05 §1.4, §7). Colour is never the only carrier of meaning:
 * every status is paired with an icon and a text label at the call site.
 */
@Immutable
data class FinancialColors(
    val moneyIn: Color,
    val moneyOut: Color,
    val upcoming: Color,
    val review: Color,
    val assumed: Color,
    val surface: Color,
)

val LightFinancialColors = FinancialColors(
    moneyIn = Color(0xFF1B6B3A),
    moneyOut = Color(0xFF8C3D46),
    upcoming = Color(0xFF3A5F8F),
    review = Color(0xFF8A5100),
    assumed = Color(0xFF6A4C93),
    surface = Color(0xFFFAF9F6),
)

val DarkFinancialColors = FinancialColors(
    moneyIn = Color(0xFF7BD89A),
    moneyOut = Color(0xFFFFB4AB),
    upcoming = Color(0xFFA8C8FF),
    review = Color(0xFFFFB86C),
    assumed = Color(0xFFD0BCFF),
    surface = Color(0xFF121316),
)

val LocalFinancialColors = staticCompositionLocalOf { LightFinancialColors }

// Dynamic colour is disabled by default so financial status colours stay stable (05 §1.6).
internal val DaftarLightScheme: ColorScheme = lightColorScheme(
    primary = Color(0xFF2C465D),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFDCE6ED),
    onPrimaryContainer = Color(0xFF183247),
    surfaceTint = Color(0xFF2C465D),
    background = LightFinancialColors.surface,
    surface = LightFinancialColors.surface,
    onSurface = Color(0xFF1A1C1E),
    secondary = Color(0xFF56646B),
    secondaryContainer = Color(0xFFE1E7E8),
    onSecondaryContainer = Color(0xFF24343D),
    surfaceVariant = Color(0xFFE7E8E5),
    onSurfaceVariant = Color(0xFF424B50),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF4F3EF),
    surfaceContainer = Color(0xFFEFEFEB),
    surfaceContainerHigh = Color(0xFFE9EBE7),
    surfaceContainerHighest = Color(0xFFE3E6E2),
)

internal val DaftarDarkScheme: ColorScheme = darkColorScheme(
    primary = Color(0xFF9CCAFF),
    onPrimary = Color(0xFF003258),
    primaryContainer = Color(0xFF314758),
    onPrimaryContainer = Color(0xFFDCE6ED),
    surfaceTint = Color(0xFF9CCAFF),
    background = DarkFinancialColors.surface,
    surface = DarkFinancialColors.surface,
    onSurface = Color(0xFFE2E2E6),
    secondary = Color(0xFFB5C8D1),
    secondaryContainer = Color(0xFF34434C),
    onSecondaryContainer = Color(0xFFDAE7ED),
    surfaceVariant = Color(0xFF38434A),
    onSurfaceVariant = Color(0xFFC4CCD0),
    surfaceContainerLowest = Color(0xFF0E1318),
    surfaceContainerLow = Color(0xFF192128),
    surfaceContainer = Color(0xFF202A32),
    surfaceContainerHigh = Color(0xFF27333C),
    surfaceContainerHighest = Color(0xFF303E48),
)
