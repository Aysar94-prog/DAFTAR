package app.daftar.domain.money

/**
 * Supported currencies and their ISO 4217 minor-unit scales (02 §12, ADR-004).
 *
 * Source: ISO 4217 List One, published by SIX (maintenance agency) on 2026-09-17, checked
 * 2026-10-13. Three-decimal currencies matter for the target markets (JOD, KWD, BHD, OMR, IQD,
 * TND, LYD). Adding a currency means re-checking its scale against the current list.
 */
enum class Currency(val code: String, val scale: Int) {
    JOD("JOD", 3), ILS("ILS", 2), SAR("SAR", 2), AED("AED", 2), EGP("EGP", 2),
    KWD("KWD", 3), QAR("QAR", 2), BHD("BHD", 3), OMR("OMR", 3), IQD("IQD", 3),
    LBP("LBP", 2), SYP("SYP", 2), MAD("MAD", 2), DZD("DZD", 2), TND("TND", 3),
    LYD("LYD", 3), SDG("SDG", 2), YER("YER", 2), MRU("MRU", 2), SOS("SOS", 2),
    DJF("DJF", 0), KMF("KMF", 0),
    USD("USD", 2), EUR("EUR", 2), GBP("GBP", 2), TRY("TRY", 2);

    companion object {
        fun fromCode(code: String): Currency? = entries.firstOrNull { it.code == code.trim().uppercase() }
    }
}
