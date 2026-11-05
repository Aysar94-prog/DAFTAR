package app.daftar.domain.money

import app.daftar.domain.DomainError
import app.daftar.domain.Outcome
import java.math.BigDecimal

/**
 * Parses user-typed amounts (02 §12): Western (0-9), Arabic-Indic (٠-٩) and Persian (۰-۹)
 * digits; "٫" or "." as the decimal separator; "٬", "," and spaces as grouping. Never rounds:
 * more decimals than the currency allows is an error, not a silent truncation.
 */
object AmountParser {

    enum class Reason { EMPTY, NOT_A_NUMBER, TOO_MANY_DECIMALS, NOT_POSITIVE, TOO_LARGE }

    fun parse(text: String, currency: Currency): Outcome<Money, DomainError> {
        val normalized = normalize(text)
        if (normalized.isEmpty()) return invalid(Reason.EMPTY)
        if (!SHAPE.matches(normalized)) return invalid(Reason.NOT_A_NUMBER)
        val value = BigDecimal(normalized)
        if (value.signum() <= 0) return invalid(Reason.NOT_POSITIVE)
        if (value.stripTrailingZeros().scale() > currency.scale) return invalid(Reason.TOO_MANY_DECIMALS)
        if (value > BigDecimal.valueOf(Money.MAX_MAJOR_UNITS)) return invalid(Reason.TOO_LARGE)
        val minor = value.movePointRight(currency.scale).longValueExact()
        return Outcome.Ok(Money(minor, currency))
    }

    /** Converts every supported digit/separator form to plain ASCII "1234.56". */
    internal fun normalize(text: String): String = buildString {
        for (c in text.trim()) {
            when (c) {
                in '0'..'9' -> append(c)
                in '٠'..'٩' -> append('0' + (c - '٠')) // Arabic-Indic
                in '۰'..'۹' -> append('0' + (c - '۰')) // Persian / Urdu
                '٫', '.' -> append('.') // Arabic decimal separator
                '٬', ',', ' ', ' ', ' ', '⁨', '⁩', '‏', '‎' -> Unit // grouping, bidi marks
                else -> append(c) // anything else makes the shape check fail
            }
        }
    }

    private val SHAPE = Regex("^[0-9]+(\\.[0-9]+)?$|^\\.[0-9]+$")

    private fun invalid(reason: Reason) = Outcome.Err(DomainError.InvalidAmount(reason))
}
