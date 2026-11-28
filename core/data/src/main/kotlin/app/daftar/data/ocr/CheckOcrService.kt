package app.daftar.data.ocr

import android.graphics.Bitmap
import androidx.room.withTransaction
import app.daftar.data.attachment.PrivateFileStore
import app.daftar.data.attachment.StoreResult
import app.daftar.data.db.AppDatabase
import app.daftar.data.db.CheckOcrSuggestionEntity
import app.daftar.domain.check.CheckFieldParser
import app.daftar.domain.check.OcrLine
import app.daftar.domain.money.Currency
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class OcrReview(
    val bitmap: Bitmap,
    val lines: List<OcrLine>,
    val suggestions: List<CheckOcrSuggestionEntity>,
    val remoteAmountAttempted: Boolean,
    val remoteDateAttempted: Boolean,
    val remoteAmountSuggested: Boolean,
    val remoteDateSuggested: Boolean,
)

/** OCR can replace suggestions on a draft; it never writes a confirmed field or activates a check. */
class CheckOcrService(private val db: AppDatabase, private val store: PrivateFileStore,
    private val parser: CheckFieldParser = CheckFieldParser(),
    private val remoteAmountFallback: suspend (Bitmap) -> String? = { null },
    private val remoteDateFallback: suspend (Bitmap) -> String? = { null },
    private val remoteFallbackEnabled: () -> Boolean = { false }) {
    suspend fun preview(checkId: String, rotation: Int = 0): Bitmap? = withContext(Dispatchers.Default) {
        val row = db.checkDao().find(checkId) ?: return@withContext null
        row.imageDocumentId?.let { previewDocument(it, rotation) }
    }
    suspend fun previewDocument(documentId: String, rotation: Int = 0): Bitmap? = withContext(Dispatchers.IO) {
        val doc = db.documentDao().find(documentId) ?: return@withContext null
        if (doc.deletedAt != null) return@withContext null
        val bytes = when (val r = store.openForRead(doc.privateFileId)) {
            is StoreResult.Failed -> return@withContext null
            is StoreResult.Ok -> r.value.use { it.readBytes() }
        }
        OcrEngine.decode(bytes, rotation)
    }
    suspend fun run(checkId: String, currency: Currency, rotation: Int = 0,
        replacementImageId: String? = null, editing: Boolean = false): OcrReview? {
        val original = db.checkDao().find(checkId) ?: return null
        val eligibleEdit = editing && original.status in setOf("UPCOMING", "POSTPONED")
        if ((original.status != "DRAFT" || replacementImageId != null) && !eligibleEdit) return null
        val documentId = replacementImageId ?: original.imageDocumentId ?: return null
        val bitmap = previewDocument(documentId, rotation) ?: return null
        try {
            var remoteAmountAttempted = false
            var remoteDateAttempted = false
            val lines = OcrEngine.recognizeCheck(bitmap,
                remoteAmountFallback = { crop ->
                    if (remoteFallbackEnabled()) { remoteAmountAttempted = true; remoteAmountFallback(crop) } else null
                },
                remoteDateFallback = { crop ->
                    if (remoteFallbackEnabled()) { remoteDateAttempted = true; remoteDateFallback(crop) } else null
                })
            val runId = UUID.randomUUID().toString()
            val parsed = parser.parse(lines, currency, bitmap.height)
            val remoteAmountSuggested = parsed.any { it.field.name == "AMOUNT" && it.line.recognitionSource == "OCR_SPACE" }
            val remoteDateSuggested = parsed.any { it.field.name == "DUE_DATE" && it.line.recognitionSource == "OCR_SPACE" }
            val suggestions = parsed.map {
                CheckOcrSuggestionEntity(UUID.randomUUID().toString(), checkId, it.field.name, it.value, it.confidence, runId, System.currentTimeMillis())
            }
            if (eligibleEdit) return OcrReview(bitmap, lines, suggestions, remoteAmountAttempted, remoteDateAttempted,
                remoteAmountSuggested, remoteDateSuggested)
            val stored = db.withTransaction {
                val current = db.checkDao().find(checkId)
                if (current?.status != "DRAFT" || current.imageDocumentId != original.imageDocumentId || current.version != original.version) return@withTransaction false
                current.imageDocumentId?.let { db.documentDao().ocrText(it,lines.joinToString("\n") {line->line.text}) }
                db.checkDao().deleteSuggestions(checkId)
                suggestions.forEach { db.checkDao().insertSuggestion(it) }
                true
            }
            return if (stored) OcrReview(bitmap, lines, suggestions, remoteAmountAttempted, remoteDateAttempted,
                remoteAmountSuggested, remoteDateSuggested)
                else null.also { bitmap.recycle() }
        } catch (e: Exception) { bitmap.recycle(); throw e }
    }
}
