package app.daftar.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import app.daftar.R
import app.daftar.domain.money.AmountParser
import app.daftar.domain.money.Currency
import app.daftar.domain.money.Money
import app.daftar.domain.money.MoneyFormatter
import app.daftar.domain.money.NumeralStyle

/** Display style (OQ-08): Western digits until the numeral setting arrives with SCR-37 options. */
val defaultNumerals: NumeralStyle = NumeralStyle.WESTERN

fun formatMoney(money: Money): String = MoneyFormatter.formatWithCode(money, defaultNumerals)

fun formatSignedMoney(money: Money): String = (if (money.minor > 0) "+" else "") + formatMoney(money)

@Composable
fun currencyName(c: Currency): String = stringResource(
    when (c) {
        Currency.JOD -> R.string.cur_jod; Currency.ILS -> R.string.cur_ils; Currency.SAR -> R.string.cur_sar
        Currency.AED -> R.string.cur_aed; Currency.EGP -> R.string.cur_egp; Currency.KWD -> R.string.cur_kwd
        Currency.QAR -> R.string.cur_qar; Currency.BHD -> R.string.cur_bhd; Currency.OMR -> R.string.cur_omr
        Currency.IQD -> R.string.cur_iqd; Currency.LBP -> R.string.cur_lbp; Currency.SYP -> R.string.cur_syp
        Currency.MAD -> R.string.cur_mad; Currency.DZD -> R.string.cur_dzd; Currency.TND -> R.string.cur_tnd
        Currency.LYD -> R.string.cur_lyd; Currency.SDG -> R.string.cur_sdg; Currency.YER -> R.string.cur_yer
        Currency.MRU -> R.string.cur_mru; Currency.SOS -> R.string.cur_sos; Currency.DJF -> R.string.cur_djf
        Currency.KMF -> R.string.cur_kmf; Currency.USD -> R.string.cur_usd; Currency.EUR -> R.string.cur_eur
        Currency.GBP -> R.string.cur_gbp; Currency.TRY -> R.string.cur_try
    },
)

@Composable
fun amountErrorText(reason: AmountParser.Reason): String = stringResource(
    when (reason) {
        AmountParser.Reason.EMPTY -> R.string.amount_err_empty
        AmountParser.Reason.NOT_A_NUMBER -> R.string.amount_err_nan
        AmountParser.Reason.TOO_MANY_DECIMALS -> R.string.amount_err_decimals
        AmountParser.Reason.NOT_POSITIVE -> R.string.amount_err_positive
        AmountParser.Reason.TOO_LARGE -> R.string.amount_err_large
    },
)
