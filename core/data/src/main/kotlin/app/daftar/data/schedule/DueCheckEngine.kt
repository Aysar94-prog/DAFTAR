package app.daftar.data.schedule

import androidx.room.withTransaction
import app.daftar.data.db.AppDatabase
import app.daftar.data.db.CheckEntity
import app.daftar.data.db.CheckAutoPayNoticeEntity
import app.daftar.data.ops.FinancialOps
import app.daftar.domain.time.AppClock
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

interface AssumedPaymentPoster {
    fun post(check: CheckEntity)
    fun cancel(checkId: String, revision: Int)
}

/** Claim after the financial commit, before posting: at most once, including a denied permission.
 * A process death between claim and delivery can lose an alert; the review list retains the payment. */
class DueCheckEngine(private val db: AppDatabase, private val clock: AppClock, private val poster: AssumedPaymentPoster) {
    suspend fun run(): Instant? {
        FinancialOps(db, clock).reconcileDueChecks()
        for (candidate in db.checkAutoPayNoticeDao().pending()) {
            val claimed = db.withTransaction {
                val eligible = db.checkAutoPayNoticeDao().pending().any { it.id == candidate.id && it.dueRevision == candidate.dueRevision }
                eligible && db.checkAutoPayNoticeDao().claim(CheckAutoPayNoticeEntity(UUID.randomUUID().toString(),
                    candidate.id, candidate.dueRevision, clock.now().toEpochMilli())) != -1L
            }
            if (claimed) poster.post(candidate)
        }
        for (notice in db.checkAutoPayNoticeDao().all()) {
            val check = db.checkDao().find(notice.checkId)
            val settlement = db.checkDao().liveSettlement(notice.checkId)
            val movement = settlement?.let { db.movementDao().find(it.movementId) }
            if (check?.status != "PAID" || check.dueRevision != notice.dueRevision || movement?.provenance != "AUTO_ASSUMED" || movement.reversed)
                poster.cancel(notice.checkId, notice.dueRevision)
        }
        return db.checkDao().dueCandidates().mapNotNull { runCatching { LocalDate.parse(it.dueDate) }.getOrNull() }
            .filter { it.isAfter(clock.today()) }.minOrNull()?.atStartOfDay(clock.zone())?.toInstant()
    }
}
