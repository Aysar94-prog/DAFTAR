package app.daftar.data.db

import androidx.room.*

@Entity(tableName = "check_auto_pay_notice", foreignKeys = [ForeignKey(entity = CheckEntity::class,
    parentColumns = ["id"], childColumns = ["check_id"], onDelete = ForeignKey.RESTRICT)],
    indices = [Index(value = ["check_id", "due_revision"], unique = true)])
data class CheckAutoPayNoticeEntity(@PrimaryKey val id: String,
    @ColumnInfo(name = "check_id") val checkId: String,
    @ColumnInfo(name = "due_revision") val dueRevision: Int,
    @ColumnInfo(name = "posted_at") val postedAt: Long)

@Dao
interface CheckAutoPayNoticeDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun claim(row: CheckAutoPayNoticeEntity): Long
    @Query("SELECT * FROM check_auto_pay_notice") suspend fun all(): List<CheckAutoPayNoticeEntity>
    @Query("""SELECT c.* FROM check_instrument c JOIN check_settlement s ON s.check_id=c.id
        AND s.due_revision=c.due_revision AND s.reversed_at IS NULL
        JOIN money_movement m ON m.id=s.movement_id
        WHERE c.status='PAID' AND m.provenance='AUTO_ASSUMED'
        AND NOT EXISTS(SELECT 1 FROM movement_reversal r WHERE r.movement_id=m.id)
        AND NOT EXISTS(SELECT 1 FROM check_auto_pay_notice n WHERE n.check_id=c.id AND n.due_revision=c.due_revision)""")
    suspend fun pending(): List<CheckEntity>
}
