package app.daftar.domain.money

import java.math.BigDecimal

/** Thrown when amounts in different currencies are combined (INV-30). A programming error. */
class CurrencyMismatchException(val left: Currency, val right: Currency) :
    IllegalArgumentException("currency mismatch")

/**
 * An exact amount in the currency's minor unit (ADR-004, DR-10). There is no Double/Float anywhere:
 * arithmetic is Long with overflow checks, and different currencies can never be added together.
 * Sign is allowed (balances, opening balance); movement amounts are validated positive by the rules.
 */
data class Money(val minor: Long, val currency: Currency) : Comparable<Money> {

    operator fun plus(other: Money): Money = Money(Math.addExact(minor, sameCurrency(other).minor), currency)

    operator fun minus(other: Money): Money = Money(Math.subtractExact(minor, sameCurrency(other).minor), currency)

    operator fun unaryMinus(): Money = Money(Math.negateExact(minor), currency)

    override fun compareTo(other: Money): Int = minor.compareTo(sameCurrency(other).minor)

    val isPositive: Boolean get() = minor > 0
    val isZero: Boolean get() = minor == 0L

    /** Exact decimal value in major units, e.g. 1250500 JOD -> 1250.500. For display/parsing only. */
    fun toMajor(): BigDecimal = BigDecimal.valueOf(minor, currency.scale)

    private fun sameCurrency(other: Money): Money {
        if (other.currency != currency) throw CurrencyMismatchException(currency, other.currency)
        return other
    }

    override fun toString(): String = "${toMajor().toPlainString()} ${currency.code}"

    companion object {
        /** Largest amount for a single record: 999,999,999 major units (02 §12). */
        const val MAX_MAJOR_UNITS = 999_999_999L

        fun zero(currency: Currency) = Money(0, currency)

        /** Largest allowed single-record amount in minor units for [currency]. */
        fun maxFor(currency: Currency): Long = Math.multiplyExact(MAX_MAJOR_UNITS, pow10(currency.scale))

        internal fun pow10(n: Int): Long {
            var r = 1L
            repeat(n) { r = Math.multiplyExact(r, 10L) }
            return r
        }
    }
}

/** Sums amounts of one currency; empty input yields zero in [currency]. */
fun Iterable<Money>.sumOf(currency: Currency): Money = fold(Money.zero(currency)) { acc, m -> acc + m }
