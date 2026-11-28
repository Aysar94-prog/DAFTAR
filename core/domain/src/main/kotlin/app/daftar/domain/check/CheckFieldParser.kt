package app.daftar.domain.check

import app.daftar.domain.Outcome
import app.daftar.domain.money.AmountParser
import app.daftar.domain.money.Currency
import java.time.LocalDate
import java.util.Locale

enum class SuggestedField { AMOUNT, DUE_DATE, CHECK_NUMBER, BANK_NAME }
data class OcrLine(
    val text: String,
    val left: Int = 0,
    val top: Int = 0,
    val width: Int = 0,
    val height: Int = 0,
    /** Text recognized inside a detected amount field; never treat it as a cheque number by position. */
    val amountRegion: Boolean = false,
    /** Text from a crop anchored to the printed date label; prefer it over unrelated page-wide numbers. */
    val dateRegion: Boolean = false,
    /** Number of independent local image variants that agreed on this date candidate. */
    val dateEvidenceCount: Int = 0,
    /** Recognition confidence from the local OCR model, if provided by the caller. */
    val recognitionConfidence: Double = 0.0,
    /** Provider that produced this line; persisted suggestions intentionally do not retain it. */
    val recognitionSource: String = "LOCAL",
    /** Text was isolated from a spatially detected cheque-number/MICR region. */
    val checkNumberRegion: Boolean = false,
)
data class CheckSuggestion(val field: SuggestedField, val value: String, val confidence: Double, val line: OcrLine)

/** 08 §4.3: suggestions only; no currency inference, no silent choice of an ambiguous candidate. */
class CheckFieldParser(private val banks: Set<String> = emptySet()) {
    fun parse(lines: List<OcrLine>, currency: Currency, imageHeight: Int): List<CheckSuggestion> {
        val result = mutableListOf<CheckSuggestion>()
        val amounts = mutableListOf<Pair<String, OcrLine>>()
        val hasDateRegion = lines.any { it.dateRegion }
        val hasAmountRegion = lines.any { it.amountRegion }
        val knownDayFirst = lines.any { DAY_FIRST_BANK.containsMatchIn(it.text) }
        for (line in lines) {
            val text = normalizeDigits(line.text)
            val dates = DATE.findAll(text).toList()
            dates.filter { !line.amountRegion && (!hasDateRegion || line.dateRegion) }.forEach { m ->
                val a = m.groupValues[1].toInt(); val b = m.groupValues[2].toInt()
                val year = m.groupValues[3].toInt().let { if (it < 100) 2000 + it else it }
                val dmy = runCatching { LocalDate.of(year, b, a) }.getOrNull()
                val mdy = runCatching { LocalDate.of(year, a, b) }.getOrNull()
                val evidenceConfidence = when {
                    line.recognitionConfidence > 0.0 -> line.recognitionConfidence.coerceIn(0.0, 1.0)
                    line.dateEvidenceCount >= 3 -> 0.9
                    line.dateEvidenceCount == 2 -> 0.7
                    else -> 0.8 // Preserve parser behavior for non-image callers and existing inputs.
                }
                val ambiguousOrder = !knownDayFirst && mdy != null && mdy != dmy
                if (dmy != null) result += CheckSuggestion(SuggestedField.DUE_DATE, dmy.toString(), if (ambiguousOrder) 0.35 else evidenceConfidence, line)
                if (dmy != null && mdy != null && ambiguousOrder) result += CheckSuggestion(SuggestedField.DUE_DATE, mdy.toString(), 0.35, line)
            }
            val accountLabel = ACCOUNT_LABEL.containsMatchIn(text)
            val nearNumber = !line.amountRegion && !line.dateRegion && !accountLabel && NUMBER_LABEL.containsMatchIn(text)
            // MICR/E-13B is printed on a distinctive dashed line, which may be anywhere after a
            // photo is rotated. Require both that marker and exactly one number to avoid picking
            // account/routing numbers from a multi-number machine-readable line.
            val micrRow = !line.amountRegion && !line.dateRegion && !accountLabel && (line.checkNumberRegion || MICR_MARKER.containsMatchIn(text))
            val candidates = DIGITS.findAll(text).filter { m -> dates.none { m.range.first in it.range } }.toList()
            val expectedLength = candidates.filter { it.value.length == EXPECTED_CHECK_DIGITS }
            if (nearNumber || micrRow) {
                (when {
                    line.checkNumberRegion -> candidates.firstOrNull()
                    micrRow && !nearNumber -> candidates.singleOrNull()
                    else -> expectedLength.singleOrNull() ?: candidates.singleOrNull()
                })?.let {
                    val confidence = when {
                        line.checkNumberRegion && it.value.length == EXPECTED_CHECK_DIGITS -> 0.85
                        it.value.length == EXPECTED_CHECK_DIGITS -> 0.75
                        else -> 0.65
                    }
                    result += CheckSuggestion(SuggestedField.CHECK_NUMBER, it.value, confidence, line)
                }
            }
            val labelledAmount = AMOUNT_LABEL.containsMatchIn(text) || currency.code in text.uppercase(Locale.ROOT)
            val nearAmount = line.amountRegion || labelledAmount
            if (!nearNumber && !micrRow && !labelledAmount && !line.dateRegion && !accountLabel) {
                expectedLength.forEach {
                    result += CheckSuggestion(SuggestedField.CHECK_NUMBER, it.value, 0.45, line)
                }
            }
            if (!nearNumber && !micrRow && !accountLabel && !line.dateRegion && (!hasAmountRegion || line.amountRegion) &&
                (nearAmount || !LETTERS.containsMatchIn(text))) {
                val matches = AMOUNT.findAll(text).filter { m -> dates.none { m.range.first in it.range } }.toList()
                matches.filter { m -> !line.amountRegion || matches.size == 1 || m.value.any(Char::isWhitespace) || m.value.count(Char::isDigit) >= 3 }.forEach { m ->
                    val normalized = normalizeAmountToken(m.value)
                    if (!isPlausibleAmountToken(normalized)) return@forEach
                    when (val r = AmountParser.parse(normalized, currency)) {
                        is Outcome.Ok -> amounts += r.value.toMajor().toPlainString() to line
                        is Outcome.Err -> Unit
                    }
                }
            }
            banks.firstOrNull { text.uppercase(Locale.ROOT).contains(it.uppercase(Locale.ROOT)) }?.let {
                result += CheckSuggestion(SuggestedField.BANK_NAME, it, 0.4, line)
            }
        }
        val unique = amounts.distinctBy { it.first }
        unique.forEach { (value, line) -> result += CheckSuggestion(SuggestedField.AMOUNT, value, if (unique.size == 1) 0.85 else 0.3, line) }
        val deduplicated = result.groupBy { it.field to it.value }.values.map { suggestions -> suggestions.maxBy { it.confidence } }
        val competingDateReads = hasDateRegion && deduplicated.count { it.field == SuggestedField.DUE_DATE } > 1
        return deduplicated.map {
            if (competingDateReads && it.field == SuggestedField.DUE_DATE) it.copy(confidence = minOf(it.confidence, 0.55)) else it
        }.sortedBy { if (it.field == SuggestedField.CHECK_NUMBER && it.confidence == 0.45) 1 else 0 }
    }
    companion object {
        private const val MAX_WHOLE_AMOUNT_DIGITS = 5
        private const val EXPECTED_CHECK_DIGITS = 8
        fun isPlausibleAmountToken(text: String): Boolean =
            normalizeAmountToken(text).substringBefore('.').count(Char::isDigit) <= MAX_WHOLE_AMOUNT_DIGITS

        private fun normalizeAmountToken(text: String): String {
            val raw = normalizeDigits(text.trim()).replace('٫', '.').replace('٬', ',')
            return if (raw.count { it == ',' } == 1 && '.' !in raw && raw.substringAfter(',').length in 1..2)
                raw.replace(',', '.') else raw
        }

        private fun normalizeDigits(text: String): String = text.map { ch ->
            if (ch in '٠'..'٩' || ch in '۰'..'۹') '0' + ch.digitToInt() else ch
        }.joinToString("")

        private val DAY_FIRST_BANK = Regex("(?i)arab\\s+bank|bank\\s+of\\s+palestine|البنك العربي|بنك فلسطين")
        private val DATE = Regex("\\b(\\d{1,2})\\s*[/.-]\\s*(\\d{1,2})\\s*[/.-]\\s*(\\d{4}|\\d{2})\\b")
        private val DIGITS = Regex("\\b[0-9]{3,}\\b")
        private val NUMBER_LABEL = Regex("(?i)\\b(?:no\\.?|number|check|cheque)\\s*(?:no\\.?|number|#|:)|\\bno\\.?(?=\\s*[0-9])|رقم")
        private val ACCOUNT_LABEL = Regex("(?i)\\b(?:a/c|ac|acct|account|iban|id|tel|phone)\\b|حساب|هوية|هاتف")
        private val MICR_MARKER = Regex("[\\u2446-\\u2448]|[=|<>]{2,}|[•·]{3,}")
        private val AMOUNT_LABEL = Regex("(?i)amount|total|jod|usd|eur|gbp|nis|ils|aed|sar|kwd|bhd|omr|مبلغ|[$€£]")
        private val LETTERS = Regex("[A-Za-z\u0600-\u06FF\u0750-\u077F\u08A0-\u08FF\uFB50-\uFDFF\uFE70-\uFEFF]")
        private val AMOUNT = Regex("(?<![0-9/.-])[0-9]+(?:[ ,٬][0-9]{3})*(?:[.,٫][0-9]+)?(?![0-9/.-])")
    }
}
