package app.daftar.domain

import app.daftar.domain.money.Currency
import app.daftar.domain.money.Money
import app.daftar.domain.movement.CategoryKind
import app.daftar.domain.movement.CategoryRef
import app.daftar.domain.movement.Classification
import app.daftar.domain.movement.Movement
import app.daftar.domain.movement.Provenance
import app.daftar.domain.movement.SourceType
import app.daftar.domain.time.AppClock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

/** Fixed clock for pure-JVM domain tests (:core:testing is an Android library). */
class FixedClock(private val today: LocalDate, private val zone: ZoneId = ZoneId.of("Asia/Amman")) : AppClock {
    override fun now(): Instant = today.atTime(12, 0).atZone(zone).toInstant()
    override fun zone(): ZoneId = zone
}

val FOOD = CategoryRef("cat-food", CategoryKind.EXPENSE)
val SALARY = CategoryRef("cat-salary", CategoryKind.INCOME)

fun movement(
    classification: Classification,
    amountMinor: Long,
    date: LocalDate = LocalDate.of(2026, 10, 5),
    currency: Currency = Currency.JOD,
    category: CategoryRef? = when (classification) {
        Classification.EXPENSE -> FOOD
        Classification.INCOME -> SALARY
        else -> null
    },
    source: SourceType = SourceType.MANUAL,
    provenance: Provenance = Provenance.USER,
    reversed: Boolean = false,
) = Movement(
    id = UUID.randomUUID().toString(),
    direction = classification.direction,
    classification = classification,
    category = category,
    amount = Money(amountMinor, currency),
    effectiveDate = date,
    sourceType = source,
    provenance = provenance,
    reversed = reversed,
)
