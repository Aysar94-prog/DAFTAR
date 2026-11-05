package app.daftar.root

import app.daftar.data.attachment.AttachmentImportService
import app.daftar.data.db.AppDatabase
import app.daftar.data.ops.CategoryOps
import app.daftar.data.ops.FinancialOps
import app.daftar.data.repository.DashboardRepository
import app.daftar.data.repository.LedgerRepository
import app.daftar.data.repository.TimelineRepository
import app.daftar.domain.time.AppClock

/**
 * Gives screens the ledger stack over the open database. Financial screens are only composed after
 * the database is Ready (DaftarRoot), so [database] is available whenever a ViewModel asks.
 * Tests pass an in-memory database supplier.
 */
class LedgerGraph(
    private val database: () -> AppDatabase,
    val clock: AppClock,
    private val privateStore: (AppDatabase) -> app.daftar.data.attachment.PrivateFileStore? = { null },
    private val attachmentService: (AppDatabase) -> AttachmentImportService? = { null },
    private val remoteAmountFallback: suspend (android.graphics.Bitmap) -> String? = { null },
    private val remoteDateFallback: suspend (android.graphics.Bitmap) -> String? = { null },
    private val remoteFallbackEnabled: () -> Boolean = { false },
) {
    val db: AppDatabase get() = database()
    val ops: FinancialOps by lazy { FinancialOps(db, clock) }
    val categories: CategoryOps by lazy { CategoryOps(db, clock) }
    val ledger: LedgerRepository by lazy { LedgerRepository(db) }
    val reports: app.daftar.data.repository.ReportRepository by lazy {app.daftar.data.repository.ReportRepository(db, clock)}
    val timeline: TimelineRepository by lazy { TimelineRepository(db, clock) }
    val dashboard: DashboardRepository by lazy { DashboardRepository(db, clock) }

    /** Null when the attachment key is unavailable (documents fail, money still works — 06 §6.3). */
    fun checkOcr(): app.daftar.data.ocr.CheckOcrService? = privateStore(db)?.let {
        app.daftar.data.ocr.CheckOcrService(db, it, remoteAmountFallback = remoteAmountFallback,
            remoteDateFallback = remoteDateFallback, remoteFallbackEnabled = remoteFallbackEnabled)
    }

    fun documentStore(): app.daftar.data.attachment.PrivateFileStore? = privateStore(db)

    fun attachments(): AttachmentImportService? = attachmentService(db)
}
