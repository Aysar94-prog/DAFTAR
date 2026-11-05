package app.daftar.domain

import app.daftar.domain.money.AmountParser
import app.daftar.domain.money.Currency
import app.daftar.domain.movement.Classification
import app.daftar.domain.movement.Direction
import app.daftar.domain.obligation.ObligationEvent
import app.daftar.domain.obligation.ObligationStatus

/** Result of a domain operation: expected failures are values, not exceptions (03 §8). */
sealed interface Outcome<out T, out E> {
    data class Ok<T>(val value: T) : Outcome<T, Nothing>
    data class Err<E>(val error: E) : Outcome<Nothing, E>
}

fun <T, E> Outcome<T, E>.valueOrNull(): T? = (this as? Outcome.Ok)?.value

/** Expected business-rule failures. Each maps to a specific Arabic message in the UI. */
sealed interface DomainError {
    data class CheckRule(val reason: app.daftar.domain.check.CheckFailure) : DomainError
    data class InvalidAmount(val reason: AmountParser.Reason) : DomainError
    data class CurrencyMismatch(val expected: Currency, val actual: Currency) : DomainError
    data class IncompatibleClassification(val direction: Direction, val classification: Classification) : DomainError
    data object CategoryRequired : DomainError
    data object CategoryNotAllowed : DomainError
    data object CategoryKindMismatch : DomainError
    data object FutureEffectiveDate : DomainError
    data object ProvenanceNotAllowed : DomainError
    data object AlreadyReversed : DomainError
    data object ReclassificationNotAllowed : DomainError
    data class InvalidTransition(val from: ObligationStatus, val event: ObligationEvent) : DomainError
    data object SameDueDate : DomainError
    data object DueDateTooFar : DomainError
    data object InvalidSeriesCount : DomainError
    data object CounterpartyRequired : DomainError
    data object PreExistingOnlyForCash : DomainError
    data object DebtClosed : DomainError
    data object Overpayment : DomainError
    data object DirectionMismatch : DomainError
    data object ExceedsMovementAmount : DomainError
    data object ReasonRequired : DomainError
    /** DR-28: applying needs this reclassification; the user must confirm it or the apply is refused. */
    data class ReclassificationRequired(val to: Classification) : DomainError
    /** DR-27: a movement already linked elsewhere (e.g. an obligation payment, a debt's origination). */
    data object InconsistentLink : DomainError
}
