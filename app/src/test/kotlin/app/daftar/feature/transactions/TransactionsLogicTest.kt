package app.daftar.feature.transactions

import app.daftar.data.db.CategoryEntity
import app.daftar.data.db.MovementWithState
import app.daftar.domain.money.Currency
import app.daftar.domain.money.Money
import app.daftar.domain.movement.Direction
import app.daftar.feature.onboarding.CurrencySetupViewModel
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TransactionsLogicTest {

    private fun row(c: String, dir: String, minor: Long, cur: String = "JOD", note: String? = null, cat: String? = null, prov: String = "USER") =
        MovementWithState("id-$minor-$c", dir, c, cat, if (cat != null) "EXPENSE" else null, minor, cur, "2026-10-13",
            "MANUAL", prov, note, null, 1, false)

    private val cats = mapOf("c1" to CategoryEntity("c1", "EXPENSE", null, "مقهى الحي", "x", "#000", false, null, null, 1))

    @Test
    fun typeFilters() {
        val principal = row("PRINCIPAL_OUT", "OUT", 1)
        val review = row("OTHER_OUTFLOW", "OUT", 2)
        val income = row("INCOME", "IN", 3)
        assertTrue(TransactionsViewModel.matches(principal, TxFilters(TypeFilter.PRINCIPAL), cats))
        assertFalse(TransactionsViewModel.matches(principal, TxFilters(TypeFilter.EXPENSE), cats))
        assertTrue(TransactionsViewModel.matches(review, TxFilters(TypeFilter.REVIEW), cats))
        assertTrue(TransactionsViewModel.matches(income, TxFilters(TypeFilter.INCOME), cats))
        assertTrue(TransactionsViewModel.matches(row("EXPENSE", "OUT", 4, prov = "AUTO_ASSUMED"), TxFilters(TypeFilter.ASSUMED), cats))
    }

    @Test
    fun searchMatchesNoteAndCustomCategoryName() {
        assertTrue(TransactionsViewModel.matches(row("EXPENSE", "OUT", 1, note = "غداء العمل"), TxFilters(query = "غداء"), cats))
        assertTrue(TransactionsViewModel.matches(row("EXPENSE", "OUT", 1, cat = "c1"), TxFilters(query = "مقهى"), cats))
        assertFalse(TransactionsViewModel.matches(row("EXPENSE", "OUT", 1), TxFilters(query = "مقهى"), cats))
    }

    @Test
    fun currencyFilterAndDailySumsNeverMixCurrencies() {
        val items = listOf(row("EXPENSE", "OUT", 1_000), row("EXPENSE", "OUT", 2_000), row("EXPENSE", "OUT", 500, cur = "USD"), row("INCOME", "IN", 9_000))
        assertFalse(TransactionsViewModel.matches(items[2], TxFilters(currency = Currency.JOD), cats))
        val out = TransactionsViewModel.sumBy(items, Direction.OUT).toSet()
        assertEquals(setOf(Money(3_000, Currency.JOD), Money(500, Currency.USD)), out)
        assertEquals(listOf(Money(9_000, Currency.JOD)), TransactionsViewModel.sumBy(items, Direction.IN))
    }

    @Test
    fun suggestedCurrencyFollowsRegion() {
        assertEquals(Currency.JOD, CurrencySetupViewModel.suggestedCurrency(Locale("ar", "JO")))
        assertEquals(Currency.ILS, CurrencySetupViewModel.suggestedCurrency(Locale("ar", "PS")))
        assertEquals(Currency.KWD, CurrencySetupViewModel.suggestedCurrency(Locale("ar", "KW")))
        assertEquals(Currency.USD, CurrencySetupViewModel.suggestedCurrency(Locale("en", "US")))
    }
}
