import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MoneyGuardTest {

    private fun rules(code: String) = MoneyGuard.scanText("Sample.kt", code).map { it.rule }

    @Test
    fun rejectsFloatingPointMoney() {
        assertEquals(listOf("FLOAT_MONEY"), rules("val amount: Double = 1.0"))
        assertEquals(listOf("FLOAT_MONEY"), rules("data class Debt(val remainingBalance: Float)"))
        assertEquals(listOf("FLOAT_MONEY"), rules("fun pay(totalMinor: Double) {}"))
    }

    @Test
    fun acceptsExactMoneyAndNonMoneyFloats() {
        assertTrue(rules("val amountMinor: Long = 100").isEmpty())
        assertTrue(rules("val money: Money = Money(100, JOD)").isEmpty())
        assertTrue(rules("val confidence: Float = 0.9f").isEmpty())
        assertTrue(rules("val alpha: Double = 0.5").isEmpty())
    }

    @Test
    fun rejectsLoggingMoney() {
        assertEquals(listOf("LOG_MONEY"), rules("""Log.d(TAG, "paid ${'$'}amount")"""))
        assertEquals(listOf("LOG_MONEY"), rules("Log.i(TAG, money.toString())"))
        assertTrue(rules("""Log.w(TAG, "worker retry")""").isEmpty())
    }

    @Test
    fun ignoreMarkerSuppressesALine() {
        assertTrue(rules("val price: Double = 0.0 // money-guard:ignore reviewed").isEmpty())
    }

    @Test
    fun reportsLineNumbers() {
        val v = MoneyGuard.scanText("A.kt", "package a\n\nval fee: Float = 1f\n")
        assertEquals(3, v.single().line)
    }
}
