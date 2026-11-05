package app.daftar.domain.money

/** Digit style for display (OQ-08): default follows the device region; input accepts both. */
enum class NumeralStyle { WESTERN, EASTERN_ARABIC }

/**
 * Formats amounts with exactly the currency's number of decimals and thousands grouping
 * (05 §2). Output is wrapped in Unicode first-strong isolation (FSI…PDI) so a sign or code
 * never jumps to the wrong side inside right-to-left text.
 */
object MoneyFormatter {
    private const val FSI = '⁨'
    private const val PDI = '⁩'

    fun formatAmount(money: Money, style: NumeralStyle = NumeralStyle.WESTERN): String {
        val negative = money.minor < 0
        val digits = money.toMajor().abs().toPlainString()
        val intPart = digits.substringBefore('.')
        val fracPart = if ('.' in digits) digits.substringAfter('.') else ""
        val grouped = intPart.reversed().chunked(3).joinToString(",").reversed()
        val ascii = buildString {
            if (negative) append('-')
            append(grouped)
            if (fracPart.isNotEmpty()) append('.').append(fracPart)
        }
        return FSI + localize(ascii, style) + PDI
    }

    fun formatWithCode(money: Money, style: NumeralStyle = NumeralStyle.WESTERN): String =
        "$FSI${formatAmount(money, style)} ${money.currency.code}$PDI"

    private fun localize(ascii: String, style: NumeralStyle): String = when (style) {
        NumeralStyle.WESTERN -> ascii
        NumeralStyle.EASTERN_ARABIC -> buildString {
            for (c in ascii) append(
                when (c) {
                    in '0'..'9' -> '٠' + (c - '0')
                    ',' -> '٬'
                    '.' -> '٫'
                    '-' -> '−'
                    else -> c
                },
            )
        }
    }
}
