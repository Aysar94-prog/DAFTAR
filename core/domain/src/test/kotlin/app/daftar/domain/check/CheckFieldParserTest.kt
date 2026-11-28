package app.daftar.domain.check

import app.daftar.domain.money.Currency
import org.junit.Assert.*
import org.junit.Test

class CheckFieldParserTest {
    private val parser = CheckFieldParser(setOf("DAFTAR TEST BANK"))
    @Test fun exactAmountsRespectScaleAndNeverInferCurrency() {
        fun amounts(text: String, c: Currency = Currency.JOD) = parser.parse(listOf(OcrLine(text)), c, 1000).filter { it.field == SuggestedField.AMOUNT }.map { it.value }
        assertEquals(listOf("1250.500"), amounts("Amount JOD 1,250.500"))
        assertEquals(listOf("1250.50"), amounts("Amount 1250,50", Currency.USD))
        assertTrue(amounts("Amount 1.2345").isEmpty()); assertTrue(amounts("Amount 0").isEmpty())
        assertTrue(amounts("USD 9999999999").isEmpty()); assertTrue(amounts("unrelated words").isEmpty())
        assertEquals(listOf("60.000", "70.000"), amounts("Amount 60.000 or 70.000"))
        val multiple = parser.parse(listOf(OcrLine("Amount 60.000 70.000")), Currency.JOD, 1000)
        assertTrue(multiple.all { it.confidence < 0.5 })
        assertEquals(listOf("50.000"), amounts("50"))
    }
    @Test fun arabicTextDoesNotBecomeAnUnlabelledAmount() {
        for (text in listOf("مراجعة 1234", "بانک 1234", "ﷲ 1234")) {
            assertTrue(parser.parse(listOf(OcrLine(text)), Currency.JOD, 1000).none { it.field == SuggestedField.AMOUNT })
        }
    }
    @Test fun detectedAmountRegionDoesNotTurnSplitDigitsIntoChequeNumbersOrTinyFragments() {
        val lines = listOf(
            OcrLine("000x2", top = 900, amountRegion = true),
            OcrLine("2000", top = 900, amountRegion = true),
        )
        val parsed = parser.parse(lines, Currency.ILS, 1000)
        assertEquals(listOf("2000.00"), parsed.filter { it.field == SuggestedField.AMOUNT }.map { it.value })
        assertTrue(parsed.none { it.field == SuggestedField.CHECK_NUMBER })
    }
    @Test fun eightDigitsSuggestASerialAndTheAmountStopsAtFiveWholeDigits() {
        val lines = listOf(
            OcrLine("٠١٢٣٤٥٦٧", top = 30),
            OcrLine("ID 23456789", top = 100),
            OcrLine("Tel: 34567890", top = 200),
            OcrLine("99٬999٫99", amountRegion = true),
            OcrLine("100,000", amountRegion = true),
            OcrLine("00123456", amountRegion = true),
            OcrLine("Amount 12345678", amountRegion = true),
        )
        val parsed = parser.parse(lines, Currency.ILS, 1000)
        assertEquals(listOf("01234567", "00123456"), parsed.filter { it.field == SuggestedField.CHECK_NUMBER }.map { it.value })
        assertEquals(listOf("99999.99"), parsed.filter { it.field == SuggestedField.AMOUNT }.map { it.value })
    }
    @Test fun knownBankDatesAreDayFirstAndConflictingReadsStayVisible() {
        val lines = listOf(OcrLine("BANK OF PALESTINE"),
            OcrLine("٠٣ / ٠٤ / ٢٠٢٦", dateRegion = true),
            OcrLine("15/12/2026", dateRegion = true))
        val dates = parser.parse(lines, Currency.ILS, 1000).filter { it.field == SuggestedField.DUE_DATE }
        assertEquals(listOf("2026-04-03", "2026-12-15"), dates.map { it.value })
        assertTrue(dates.all { it.confidence <= 0.55 })
    }
    @Test fun datesAreStrictDayMonthAndAmbiguityIsExplicit() {
        val parsed = parser.parse(listOf(OcrLine("Due 03/04/2026"), OcrLine("31-02-2026"), OcrLine("18.10.26")), Currency.JOD, 1000)
        val dates = parsed.filter { it.field == SuggestedField.DUE_DATE }
        assertEquals(listOf("2026-04-03", "2026-03-04", "2026-10-18"), dates.map { it.value })
        assertEquals(listOf(0.35, 0.35, 0.8), dates.map { it.confidence })
        assertTrue(parser.parse(listOf(OcrLine("Due 12/31/2026")), Currency.JOD, 1000).none { it.field == SuggestedField.DUE_DATE })
        assertEquals(1, parser.parse(listOf(OcrLine("Due 04/04/2026")), Currency.JOD, 1000).count { it.field == SuggestedField.DUE_DATE })
    }
    @Test fun dateLabelCropPreventsUnrelatedPageNumbersFromBecomingDateSuggestions() {
        val pageAndLabel = listOf(OcrLine("20/8/2025"), OcrLine("date", dateRegion = true))
        assertTrue(parser.parse(pageAndLabel, Currency.JOD, 1000).none { it.field == SuggestedField.DUE_DATE })
        val dateCrop = pageAndLabel + OcrLine("15/12/2026", dateRegion = true)
        assertEquals(listOf("2026-12-15"), parser.parse(dateCrop, Currency.JOD, 1000)
            .filter { it.field == SuggestedField.DUE_DATE }.map { it.value })
    }
    @Test fun dateConfidenceReflectsAgreementBetweenLocalImageVariants() {
        val twoWays = parser.parse(listOf(OcrLine("15/12/2026", dateRegion = true, dateEvidenceCount = 2)), Currency.JOD, 1000)
            .single { it.field == SuggestedField.DUE_DATE }
        val threeWays = parser.parse(listOf(OcrLine("15/12/2026", dateRegion = true, dateEvidenceCount = 3)), Currency.JOD, 1000)
            .single { it.field == SuggestedField.DUE_DATE }
        assertEquals(0.7, twoWays.confidence, 0.0)
        assertEquals(0.9, threeWays.confidence, 0.0)
    }
    @Test fun dateSuggestionUsesStrongSingleModelConfidence() {
        val suggestion = parser.parse(listOf(OcrLine("15/12/2026", dateRegion = true,
            dateEvidenceCount = 1, recognitionConfidence = 0.973)), Currency.JOD, 1000)
            .single { it.field == SuggestedField.DUE_DATE }
        assertEquals(0.973, suggestion.confidence, 0.0)
    }
    @Test fun chequeNumbersAndOptionalBankKeepLeadingZeros() {
        val parsed = parser.parse(listOf(OcrLine("Cheque No: 00001234"), OcrLine("⑈0099999⑆", top = 900), OcrLine("DAFTAR TEST BANK")), Currency.JOD, 1000)
        assertEquals(listOf("00001234", "0099999"), parsed.filter { it.field == SuggestedField.CHECK_NUMBER }.map { it.value })
        assertEquals("DAFTAR TEST BANK", parsed.single { it.field == SuggestedField.BANK_NAME }.value)
        assertTrue(CheckFieldParser().parse(listOf(OcrLine("UNKNOWN BANK")), Currency.JOD, 1000).isEmpty())
        assertTrue(parser.parse(listOf(OcrLine("number: 99")), Currency.JOD, 1000).none { it.field == SuggestedField.CHECK_NUMBER })
    }

    @Test fun accountNumbersCannotBeSuggestedAsChequeNumbersAndBareBottomDigitsNeedMicrPattern() {
        val lines = listOf(
            OcrLine("Ac No. 2206273300", top = 900),
            OcrLine("2206273300", top = 950),
            OcrLine("Account No: 853487551", top = 960),
        )
        assertTrue(parser.parse(lines, Currency.ILS, 1000).none { it.field == SuggestedField.CHECK_NUMBER })
        val labeled = parser.parse(listOf(OcrLine("Cheque No: 32385279", top = 500)), Currency.ILS, 1000)
        assertEquals(listOf("32385279"), labeled.filter { it.field == SuggestedField.CHECK_NUMBER }.map { it.value })
    }

    @Test fun micrChequeNumberUsesDashedLineMarkerRegardlessOfRotationAndSkipsAmbiguousRows() {
        val rotated = parser.parse(listOf(OcrLine("⑈0099999⑆", top = 100)), Currency.ILS, 1000)
        assertEquals(listOf("0099999"), rotated.filter { it.field == SuggestedField.CHECK_NUMBER }.map { it.value })
        val ambiguous = parser.parse(listOf(OcrLine("⑈0099999⑆ 2206273300", top = 100)), Currency.ILS, 1000)
        assertTrue(ambiguous.none { it.field == SuggestedField.CHECK_NUMBER })
    }

    @Test fun spatiallyIsolatedMicrRowUsesItsFirstNumberGroupOnly() {
        val micr = OcrLine("030000377 889 458004 22062733008", checkNumberRegion = true)
        val parsed = parser.parse(listOf(micr, OcrLine("Ac No. 2206273300")), Currency.ILS, 1200)
        assertEquals(listOf("030000377"), parsed.filter { it.field == SuggestedField.CHECK_NUMBER }.map { it.value })
    }
}
