package app.daftar.data.db

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query

/**
 * An app-owned document (04 §3.7). Points only to a private encrypted copy via [privateFileId];
 * there is deliberately no column for a source URI or gallery path (confirmed requirement, 08 §1).
 */
@Entity(
    tableName = "document",
    indices = [Index("sha256"), Index(value = ["kind", "created_at"]), Index(value = ["private_file_id"], unique = true)],
)
data class DocumentEntity(
    @PrimaryKey val id: String,
    val kind: String,
    val title: String,
    @ColumnInfo(name = "media_type") val mediaType: String,
    @ColumnInfo(name = "private_file_id") val privateFileId: String,
    @ColumnInfo(name = "size_bytes") val sizeBytes: Long,
    val sha256: String,
    @ColumnInfo(name = "encryption_scheme") val encryptionScheme: String,
    @ColumnInfo(name = "page_count") val pageCount: Int?,
    val source: String,
    @ColumnInfo(name = "ocr_text") val ocrText: String?,
    @ColumnInfo(name = "doc_date") val docDate: String?,
    val note: String?,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "deleted_at") val deletedAt: Long?,
)

/** Recoverable import protocol state (08 §2). No source URI is stored at any stage. */
@Entity(tableName = "import_job")
data class ImportJobEntity(
    @PrimaryKey val id: String,
    val state: String,
    @ColumnInfo(name = "staging_file_name") val stagingFileName: String?,
    @ColumnInfo(name = "private_file_id") val privateFileId: String?,
    @ColumnInfo(name = "declared_media_type") val declaredMediaType: String?,
    @ColumnInfo(name = "detected_media_type") val detectedMediaType: String?,
    @ColumnInfo(name = "size_bytes") val sizeBytes: Long?,
    val sha256: String?,
    @ColumnInfo(name = "page_count") val pageCount: Int?,
    @ColumnInfo(name = "intended_kind") val intendedKind: String,
    val source: String,
    @ColumnInfo(name = "intended_target_type") val intendedTargetType: String?,
    @ColumnInfo(name = "intended_target_id") val intendedTargetId: String?,
    @ColumnInfo(name = "error_code") val errorCode: String?,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
)

enum class ImportState { PENDING, STAGED, VERIFIED, PROMOTED, COMMITTED, FAILED, DISCARDED }

@Dao
interface DocumentDao {
    @Query("SELECT * FROM document WHERE deleted_at IS NULL AND (title LIKE :term ESCAPE '\\' OR COALESCE(note,'') LIKE :term ESCAPE '\\' OR COALESCE(ocr_text,'') LIKE :term ESCAPE '\\') AND (:kind='' OR kind=:kind OR (:kind='CHECK_IMAGE' AND (kind='CHECK' OR EXISTS (SELECT 1 FROM check_document cd WHERE cd.document_id=document.id) OR EXISTS (SELECT 1 FROM check_instrument ci WHERE ci.image_document_id=document.id)))) AND (:from='' OR COALESCE(doc_date,date(created_at/1000,'unixepoch'))>=:from) AND (:until='' OR COALESCE(doc_date,date(created_at/1000,'unixepoch'))<=:until) AND (:unlinked=0 OR (NOT EXISTS (SELECT 1 FROM movement_document WHERE document_id=document.id) AND NOT EXISTS (SELECT 1 FROM obligation_document WHERE document_id=document.id) AND NOT EXISTS (SELECT 1 FROM debt_document WHERE document_id=document.id) AND NOT EXISTS (SELECT 1 FROM check_document WHERE document_id=document.id) AND NOT EXISTS (SELECT 1 FROM check_instrument WHERE image_document_id=document.id))) ORDER BY created_at DESC LIMIT 500")
    fun search(term:String,kind:String,from:String,until:String,unlinked:Boolean=false): kotlinx.coroutines.flow.Flow<List<DocumentEntity>>

    @Query("SELECT * FROM document WHERE deleted_at IS NULL AND id IN (SELECT document_id FROM movement_document WHERE :type='MOVEMENT' AND movement_id=:target UNION SELECT document_id FROM obligation_document WHERE :type='OBLIGATION' AND obligation_id=:target UNION SELECT document_id FROM debt_document WHERE :type='DEBT' AND debt_id=:target UNION SELECT document_id FROM check_document WHERE :type='CHECK' AND check_id=:target UNION SELECT image_document_id FROM check_instrument WHERE :type='CHECK' AND id=:target) ORDER BY created_at")
    fun forTarget(type:String,target:String): kotlinx.coroutines.flow.Flow<List<DocumentEntity>>

    @Query("SELECT * FROM document WHERE deleted_at IS NULL ORDER BY created_at DESC")
    fun observeAll(): kotlinx.coroutines.flow.Flow<List<DocumentEntity>>

    @Query("UPDATE document SET ocr_text=:text WHERE id=:id AND deleted_at IS NULL")
    suspend fun ocrText(id:String,text:String)

    @Query("UPDATE document SET kind=:kind, title=:title, doc_date=:date, note=:note WHERE id=:id AND deleted_at IS NULL")
    suspend fun metadata(id:String, kind:String, title:String, date:String?, note:String?)

    @Query("SELECT 'MOVEMENT' AS type, movement_id AS targetId FROM movement_document WHERE document_id=:id UNION SELECT 'OBLIGATION', obligation_id FROM obligation_document WHERE document_id=:id UNION SELECT 'DEBT', debt_id FROM debt_document WHERE document_id=:id UNION SELECT 'CHECK', check_id FROM check_document WHERE document_id=:id UNION SELECT 'CHECK', id FROM check_instrument WHERE image_document_id=:id")
    suspend fun links(id:String): List<DocumentLink>

    @Query("SELECT id AS targetId, 'MOVEMENT' AS type, COALESCE(note, effective_date) AS label FROM money_movement UNION SELECT id, 'OBLIGATION', title FROM obligation UNION SELECT id, 'DEBT', counterparty_name FROM debt UNION SELECT id, 'CHECK', COALESCE(check_number, '') FROM check_instrument")
    suspend fun targets(): List<DocumentTarget>

    @Insert
    suspend fun insert(document: DocumentEntity)

    @Query("SELECT * FROM document WHERE private_file_id = :id AND deleted_at IS NULL")
    suspend fun findByPrivateFileId(id: String): DocumentEntity?

    @Query("SELECT * FROM document WHERE id = :id")
    suspend fun find(id: String): DocumentEntity?

    @Query("SELECT * FROM document WHERE sha256 = :sha256 AND deleted_at IS NULL ORDER BY created_at LIMIT 1")
    suspend fun findLiveBySha256(sha256: String): DocumentEntity?

    @Query("SELECT private_file_id FROM document")
    suspend fun allPrivateFileIds(): List<String>

    @Query("SELECT * FROM document WHERE deleted_at IS NOT NULL") suspend fun deleted(): List<DocumentEntity>
    @Query("UPDATE document SET deleted_at = :at WHERE id = :id AND deleted_at IS NULL") suspend fun markDeleted(id: String, at: Long)
    @Query("""SELECT (SELECT COUNT(*) FROM movement_document WHERE document_id = :id) +
        (SELECT COUNT(*) FROM obligation_document WHERE document_id = :id) +
        (SELECT COUNT(*) FROM debt_document WHERE document_id = :id) +
        (SELECT COUNT(*) FROM check_document WHERE document_id = :id) +
        (SELECT COUNT(*) FROM check_instrument WHERE image_document_id = :id)""")
    suspend fun referenceCount(id: String): Int
    @Query("SELECT COUNT(*) FROM document")
    suspend fun count(): Int
}

@Dao
interface ImportJobDao {
    @Insert
    suspend fun insert(job: ImportJobEntity)

    @Query("SELECT * FROM import_job WHERE id = :id")
    suspend fun find(id: String): ImportJobEntity?

    @Query("UPDATE import_job SET state = :state, error_code = :errorCode, updated_at = :now WHERE id = :id")
    suspend fun setState(id: String, state: String, errorCode: String?, now: Long)

    @Query(
        """UPDATE import_job SET state = :state, staging_file_name = :stagingName, private_file_id = :privateId,
           size_bytes = :size, sha256 = :sha, detected_media_type = :detectedType, page_count = :pages,
           updated_at = :now WHERE id = :id""",
    )
    suspend fun setStaged(
        id: String, state: String, stagingName: String, privateId: String, size: Long, sha: String,
        detectedType: String?, pages: Int?, now: Long,
    )

    @Query("SELECT * FROM import_job WHERE state IN ('PENDING','STAGED','VERIFIED','PROMOTED')")
    suspend fun unfinished(): List<ImportJobEntity>

    @Query("DELETE FROM import_job WHERE state IN ('COMMITTED','FAILED','DISCARDED') AND updated_at < :before")
    suspend fun deleteFinishedBefore(before: Long): Int
}

data class DocumentLink(val type:String, val targetId:String)
data class DocumentTarget(val targetId:String, val type:String, val label:String)
