package app.daftar.domain.check

import app.daftar.domain.DomainError
import app.daftar.domain.Outcome
import app.daftar.domain.money.Money
import app.daftar.domain.movement.Classification
import app.daftar.domain.obligation.ObligationRules
import java.time.LocalDate

enum class CheckStatus { DRAFT, UPCOMING, POSTPONED, PAID, CANCELLED, RETURNED }
enum class CheckEvent { ACTIVATE, POSTPONE, CANCEL, RETURN, PAY }
enum class CheckPurpose(val classification: Classification) {
    OTHER_PAYMENT(Classification.OTHER_OUTFLOW), EXPENSE(Classification.EXPENSE),
    LOAN_PRINCIPAL_REPAYMENT(Classification.PRINCIPAL_OUT),
}
enum class CheckLinkType { CONTEXT, COVERS }
enum class CheckFailure { INCOMPLETE, INVALID_TRANSITION, DUPLICATE_NUMBER, INVALID_OVERLAP }

/** INV-14: OCR suggestions never count as confirmed fields. */
data class CheckFields(
    val number: String? = null, val amount: Money? = null, val dueDate: LocalDate? = null,
    val purpose: CheckPurpose? = null, val classification: Classification? = null,
    val categoryId: String? = null, val bankName: String? = null, val payee: String? = null,
    val note: String? = null,
)

object CheckRules {
    fun validate(fields: CheckFields, today: LocalDate): DomainError? {
        val amount = fields.amount
        val due = fields.dueDate
        val purpose = fields.purpose
        if (amount == null || due == null || purpose == null ||
            fields.classification != purpose.classification) return DomainError.CheckRule(CheckFailure.INCOMPLETE)
        ObligationRules.validateAmount(amount)?.let { return it }
        ObligationRules.validateDueDate(due, today)?.let { return it }
        if (purpose == CheckPurpose.EXPENSE && fields.categoryId == null) return DomainError.CategoryRequired
        if (purpose != CheckPurpose.EXPENSE && fields.categoryId != null) return DomainError.CategoryNotAllowed
        return null
    }

    /** 02 §8.3/8.7: postponing a paid check is permitted only for an assumed payment. */
    fun next(status: CheckStatus, event: CheckEvent, paidAssumed: Boolean = false): Outcome<CheckStatus, DomainError> {
        val next = when {
            status == CheckStatus.DRAFT && event == CheckEvent.ACTIVATE -> CheckStatus.UPCOMING
            status in setOf(CheckStatus.UPCOMING, CheckStatus.POSTPONED) -> when (event) {
                CheckEvent.POSTPONE -> CheckStatus.POSTPONED
                CheckEvent.CANCEL -> CheckStatus.CANCELLED
                CheckEvent.RETURN -> CheckStatus.RETURNED
                CheckEvent.PAY -> CheckStatus.PAID
                CheckEvent.ACTIVATE -> null
            }
            status == CheckStatus.PAID -> when (event) {
                CheckEvent.RETURN -> CheckStatus.RETURNED
                CheckEvent.CANCEL -> CheckStatus.CANCELLED
                CheckEvent.POSTPONE -> CheckStatus.POSTPONED.takeIf { paidAssumed }
                else -> null
            }
            else -> null
        }
        return next?.let { Outcome.Ok(it) } ?: Outcome.Err(DomainError.CheckRule(CheckFailure.INVALID_TRANSITION))
    }

    fun outstanding(status: CheckStatus, amount: Money): Money =
        if (status == CheckStatus.UPCOMING || status == CheckStatus.POSTPONED) amount else Money.zero(amount.currency)

    /** INV-20 / DR-36: coverage is a forecast only, clipped to current balances. */
    fun link(type: CheckLinkType, overlap: Money?, remaining: Money, outstanding: Money): DomainError? {
        if (type == CheckLinkType.CONTEXT) return if (overlap == null) null else DomainError.CheckRule(CheckFailure.INVALID_OVERLAP)
        if (remaining.currency != outstanding.currency) return DomainError.CurrencyMismatch(remaining.currency, outstanding.currency)
        if (overlap == null) return DomainError.CheckRule(CheckFailure.INVALID_OVERLAP)
        if (overlap.currency != remaining.currency) return DomainError.CurrencyMismatch(remaining.currency, overlap.currency)
        return if (!overlap.isPositive || overlap > remaining || overlap > outstanding) DomainError.CheckRule(CheckFailure.INVALID_OVERLAP) else null
    }

    fun clippedOverlap(overlap: Money, remaining: Money, outstanding: Money): Money = minOf(overlap, remaining, outstanding)
}
