package app.daftar.domain.check

import app.daftar.domain.obligation.ObligationRules
import java.time.LocalDate

enum class DueCheckEligibility { SKIP, READY, NEEDS_CLASSIFICATION, NEEDS_REPAIR }

data class DueCheckCandidate(
    val status: CheckStatus, val outgoing: Boolean, val confirmed: Boolean, val fields: CheckFields,
    val currencyEnabled: Boolean, val categoryUsable: Boolean,
    val hasLiveSettlement: Boolean, val autoPayCompleted: Boolean, val amountPrecise: Boolean = true,
)

/** 02 §8.4: evaluate the current persisted snapshot, inside the payment transaction. */
object DueCheckRules {
    fun eligibility(c: DueCheckCandidate, today: LocalDate): DueCheckEligibility {
        if (c.status !in setOf(CheckStatus.UPCOMING, CheckStatus.POSTPONED) || !c.outgoing ||
            c.hasLiveSettlement || c.autoPayCompleted) return DueCheckEligibility.SKIP
        val f = c.fields
        if (f.dueDate?.isAfter(today) == true) return DueCheckEligibility.SKIP
        if (!c.confirmed || !c.amountPrecise || f.dueDate == null || f.amount == null ||
            !c.currencyEnabled || ObligationRules.validateAmount(f.amount) != null) return DueCheckEligibility.NEEDS_REPAIR
        if (f.purpose == null || f.classification != f.purpose.classification ||
            (f.purpose == CheckPurpose.EXPENSE && (f.categoryId == null || !c.categoryUsable)) ||
            (f.purpose != CheckPurpose.EXPENSE && f.categoryId != null)) return DueCheckEligibility.NEEDS_CLASSIFICATION
        return DueCheckEligibility.READY
    }
}

fun checkAutoPayKey(id: String, dueRevision: Int) = "CHECK_AUTO_PAY:$id:$dueRevision"
