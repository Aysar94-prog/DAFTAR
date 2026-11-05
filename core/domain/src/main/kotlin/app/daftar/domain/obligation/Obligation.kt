package app.daftar.domain.obligation

import app.daftar.domain.money.Money
import java.time.LocalDate

/** Bills and installments (02 §9.1). Checks and debts own their own future money. */
enum class ObligationType { BILL, INSTALLMENT }

enum class ObligationStatus { PENDING, POSTPONED, PAID, CANCELLED }

enum class SeriesFrequency { MONTHLY, WEEKLY }

/** Events of the obligation payment state machine (02 §9.2). */
enum class ObligationEvent { POSTPONE, PAY, CANCEL, UNDO_PAYMENT }

/**
 * A bill or installment. [dueRevision] increases with every postponement, and with every undone
 * payment, so each pay cycle has its own idempotency key `OBLIGATION_PAY:{id}:{dueRevision}`.
 */
data class Obligation(
    val id: String,
    val type: ObligationType,
    val title: String,
    val expected: Money,
    val categoryId: String,
    val dueDate: LocalDate,
    val originalDueDate: LocalDate,
    val dueRevision: Int,
    val status: ObligationStatus,
    val seriesId: String? = null,
    val seriesIndex: Int? = null,
)

/** The DR-39 idempotency key for paying [obligationId] at [dueRevision]. */
fun obligationPayKey(obligationId: String, dueRevision: Int) = "OBLIGATION_PAY:$obligationId:$dueRevision"
