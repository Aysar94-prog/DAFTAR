package app.daftar.domain.metrics
import app.daftar.domain.money.*
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test
class ExpectedTotalsTest {
    private fun item(kind: ExpectedKind,id: String, amount: Long, currency: Currency=Currency.JOD, settled: Boolean=false)=
        ExpectedItem(kind,id,id,Money(amount,currency),LocalDate.of(2026,10,14),settled=settled)
    @Test fun explicitCoverageDeductsOnceWhileBothRecordsKeepTheirAmounts() {
        val rows=listOf(item(ExpectedKind.CHECK,"c",60000),item(ExpectedKind.DEBT,"d",100000))
        val link=ExpectedCoverage("c","d",Money(60000,Currency.JOD))
        assertEquals(100000L,ExpectedTotals.sum(rows+rows,listOf(link,link)).single().minor)
        assertEquals(listOf(60000L,100000L),rows.map { it.amount.minor })
        assertEquals(60000L,ExpectedTotals.sum(rows.take(1),listOf(link)).single().minor)
        assertEquals(100000L,ExpectedTotals.sum(rows.drop(1),listOf(link)).single().minor)
    }
    @Test fun severalLinksCannotConsumeOneCheckOrDebtTwiceAndCurrenciesNeverMix() {
        val rows=listOf(item(ExpectedKind.CHECK,"c",60),item(ExpectedKind.CHECK,"c2",60),item(ExpectedKind.DEBT,"d",100),item(ExpectedKind.DEBT,"usd",50,Currency.USD))
        val links=listOf(ExpectedCoverage("c","d",Money(100,Currency.JOD)),ExpectedCoverage("c2","d",Money(100,Currency.JOD)),
            ExpectedCoverage("c","usd",Money(30,Currency.JOD)),ExpectedCoverage("c","d",Money(30,Currency.USD)))
        assertEquals(mapOf(Currency.JOD to 120L,Currency.USD to 50L),ExpectedTotals.sum(rows,links).associate { it.currency to it.minor })
    }
    @Test fun settledOrMissingLinksAndNonpositiveCoverageDoNotSubtract() {
        val rows=listOf(item(ExpectedKind.CHECK,"c",60),item(ExpectedKind.DEBT,"d",100),item(ExpectedKind.DEBT,"closed",100,settled=true))
        val links=listOf(ExpectedCoverage("absent","d",Money(60,Currency.JOD)),ExpectedCoverage("c","closed",Money(60,Currency.JOD)),
            ExpectedCoverage("c","d",Money(0,Currency.JOD)))
        assertEquals(160L,ExpectedTotals.sum(rows,links).single().minor)
        assertTrue(ExpectedTotals.sum(emptyList(),links).isEmpty())
    }
}
