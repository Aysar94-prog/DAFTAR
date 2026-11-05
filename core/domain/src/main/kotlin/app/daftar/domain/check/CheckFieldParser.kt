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
        for (line in lines) {
            val text = line.text
            val dates = if (!hasDateRegion || line.dateRegion) DATE.findAll(text).toList() else emptyList()
            dates.forEach { m ->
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
                if (dmy != null) result += CheckSuggestion(SuggestedField.DUE_DATE, dmy.toString(), if (mdy != null && mdy != dmy) 0.35 else evidenceConfidence, line)
                if (dmy != null && mdy != null && mdy != dmy) result += CheckSuggestion(SuggestedField.DUE_DATE, mdy.toString(), 0.35, line)
            }
            val accountLabel = ACCOUNT_LABEL.containsMatchIn(text)
            val nearNumber = !line.amountRegion && !accountLabel && NUMBER_LABEL.containsMatchIn(text)
            // MICR/E-13B is printed on a distinctive dashed line, which may be anywhere after a
            // photo is rotated. Require both that marker and exactly one number to avoid picking
            // account/routing numbers from a multi-number machine-readable line.
            val micrRow = !line.amountRegion && !accountLabel && (line.checkNumberRegion || MICR_MARKER.containsMatchIn(text))
            if (nearNumber || micrRow) {
                val candidates = DIGITS.findAll(text).filter { m -> dates.none { m.range.first in it.range } }.toList()
                (when {
                    line.checkNumberRegion -> candidates.firstOrNull()
                    micrRow && !nearNumber -> candidates.singleOrNull()
                    else -> candidates.maxByOrNull { it.value.length }
                })?.let {
                    result += CheckSuggestion(SuggestedField.CHECK_NUMBER, it.value, 0.65, line)
                }
            }
            val nearAmount = line.amountRegion || AMOUNT_LABEL.containsMatchIn(text) || currency.code in text.uppercase(Locale.ROOT)
            if (!nearNumber && !micrRow && (nearAmount || !LETTERS.containsMatchIn(text))) {
                val matches = AMOUNT.findAll(text).filter { m -> dates.none { m.range.first in it.range } }.toList()
                matches.filter { m -> !line.amountRegion || matches.size == 1 || m.value.any(Char::isWhitespace) || m.value.count(Char::isDigit) >= 3 }.forEach { m ->
                    val raw = m.value.trim()
                    // A single comma followed by 1..2 decimals is decimal-comma notation, not grouping.
                    val normalized = if (raw.count { it == ',' } == 1 && '.' !in raw && raw.substringAfter(',').length in 1..2)
                        raw.replace(',', '.') else raw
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
        return result.distinctBy { it.field to it.value }
    }
    private companion object {
        val DATE = Regex("\\b(\\d{1,2})[/.-](\\d{1,2})[/.-](\\d{4}|\\d{2})\\b")
        val DIGITS = Regex("\\b[0-9]{3,}\\b")
        val NUMBER_LABEL = Regex("(?i)\\b(?:no\\.?|number|check|cheque)\\s*(?:no\\.?|number|#|:)|\\bno\\.?(?=\\s*[0-9])|رقم")
        val ACCOUNT_LABEL = Regex("(?i)\\b(?:a/c|ac|acct|account|iban)\\b|حساب")
        val MICR_MARKER = Regex("[\\u2446-\\u2448]|[=|<>]{2,}|[•·]{3,}")
        val AMOUNT_LABEL = Regex("(?i)amount|total|jod|usd|eur|gbp|nis|ils|aed|sar|kwd|bhd|omr|مبلغ|[$€£]")
        val LETTERS = Regex("[A-Za-z\u0600-\u06FF\u0750-\u077F\u08A0-\u08FF\uFB50-\uFDFF\uFE70-\uFEFF]")
        val AMOUNT = Regex("(?<![0-9/.-])[0-9]+(?:[ ,][0-9]{3})*(?:[.,][0-9]+)?(?![0-9/.-])")
    }
}
