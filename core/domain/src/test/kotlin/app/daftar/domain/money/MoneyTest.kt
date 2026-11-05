package app.daftar.domain.money

import app.daftar.domain.DomainError
import app.daftar.domain.Outcome
import app.daftar.domain.money.AmountParser.Reason
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class MoneyTest {

    private fun parse(text: String, c: Currency) = AmountParser.parse(text, c)
    private fun ok(text: String, c: Currency) = (parse(text, c) as Outcome.Ok).value
    private fun reason(text: String, c: Currency) = ((parse(text, c) as Outcome.Err).error as DomainError.InvalidAmount).reason

    // M02-P01-T01 acceptance: Arabic digits and separators, three-decimal dinar.
    @Test
    fun arabicFormattedJordanianDinarParsesExactly() {
        assertEquals(Money(1_250_500, Currency.JOD), ok("١٬٢٥٠٫٥٠٠", Currency.JOD))
        assertEquals(Money(1_250_500, Currency.JOD), ok("1,250.500", Currency.JOD))
        assertEquals(Money(1_250_500, Currency.JOD), ok("۱۲۵۰٫۵", Currency.JOD)) // Persian digits
    }

    // Acceptance: more decimals than the currency allows is rejected, never rounded.
    @Test
    fun tooManyDecimalsIsRejected() {
        assertEquals(Reason.TOO_MANY_DECIMALS, reason("1.2345", Currency.USD))
        assertEquals(Reason.TOO_MANY_DECIMALS, reason("1.5", Currency.DJF))
        assertEquals(Money(150, Currency.USD), ok("1.5000", Currency.USD)) // trailing zeros are exact, not rounding
    }

    @Test
    fun invalidInputs() {
        assertEquals(Reason.EMPTY, reason("  ", Currency.ILS))
        assertEquals(Reason.NOT_A_NUMBER, reason("12a", Currency.ILS))
        assertEquals(Reason.NOT_A_NUMBER, reason("-5", Currency.ILS))
        assertEquals(Reason.NOT_A_NUMBER, reason("1.2.3", Currency.ILS))
        assertEquals(Reason.NOT_A_NUMBER, reason("1e5", Currency.ILS))
        assertEquals(Reason.NOT_POSITIVE, reason("0.000", Currency.JOD))
        assertEquals(Reason.TOO_LARGE, reason("1000000000", Currency.USD))
        assertEquals(Money(99_999_999_900, Currency.USD), ok("999,999,999", Currency.USD))
    }

    @Test
    fun bidiMarksAndSpacesFromPasteAreIgnored() {
        assertEquals(Money(1_234_500, Currency.KWD), ok("⁨ 1 234٫5 ⁩", Currency.KWD))
    }

    // Acceptance + INV-30: amounts in different currencies cannot be combined.
    @Test
    fun differentCurrenciesCannotBeAdded() {
        try {
            Money(100, Currency.JOD) + Money(100, Currency.USD)
            fail("expected CurrencyMismatchException")
        } catch (e: CurrencyMismatchException) {
            assertEquals(Currency.JOD, e.left)
            assertEquals(Currency.USD, e.right)
        }
    }

    @Test
    fun arithmeticIsOverflowChecked() {
        try {
            Money(Long.MAX_VALUE, Currency.USD) + Money(1, Currency.USD)
            fail("expected overflow")
        } catch (expected: ArithmeticException) {
        }
    }

    @Test
    fun scalesFollowIso4217() {
        val three = Currency.entries.filter { it.scale == 3 }.map { it.code }.toSet()
        assertEquals(setOf("JOD", "KWD", "BHD", "OMR", "IQD", "TND", "LYD"), three)
        assertEquals(0, Currency.DJF.scale)
        assertEquals(Currency.ILS, Currency.fromCode(" ils "))
        assertNull(Currency.fromCode("XXX"))
    }

    @Test
    fun formattingIsExactGroupedAndIsolated() {
        val m = Money(1_250_500, Currency.JOD)
        assertEquals("⁨1,250.500⁩", MoneyFormatter.formatAmount(m))
        assertEquals("⁨١٬٢٥٠٫٥٠٠⁩", MoneyFormatter.formatAmount(m, NumeralStyle.EASTERN_ARABIC))
        assertEquals("⁨-0.050⁩", MoneyFormatter.formatAmount(Money(-50, Currency.JOD)))
        assertEquals("⁨5⁩", MoneyFormatter.formatAmount(Money(5, Currency.DJF)))
        assertTrue(MoneyFormatter.formatWithCode(m).contains("JOD"))
    }

    // Property: format -> parse returns the same amount for every currency and both numeral styles.
    @Test
    fun formatParseRoundTrip() {
        val rnd = Random(42)
        repeat(2_000) {
            val c = Currency.entries[rnd.nextInt(Currency.entries.size)]
            val m = Money(rnd.nextLong(1, Money.maxFor(c) + 1), c)
            for (style in NumeralStyle.entries) {
                val text = MoneyFormatter.formatAmount(m, style)
                assertEquals("$m via $style", m, ok(text, c))
            }
        }
    }
}
