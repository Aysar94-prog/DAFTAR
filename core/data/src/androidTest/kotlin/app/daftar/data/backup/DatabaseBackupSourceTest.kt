package app.daftar.data.backup

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.daftar.data.attachment.PrivateFileStore
import app.daftar.data.db.AppDatabase
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.StreamingAead
import com.google.crypto.tink.streamingaead.PredefinedStreamingAeadParameters
import com.google.crypto.tink.streamingaead.StreamingAeadConfig
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DatabaseBackupSourceTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var db: AppDatabase
    private lateinit var store: PrivateFileStore
    private lateinit var root: File
    @Before fun setup() {
        System.loadLibrary("sqlcipher")
        root = File(context.cacheDir, "backup-source-${UUID.randomUUID()}").also { it.mkdirs() }
        db = Room.databaseBuilder(context, AppDatabase::class.java, File(root, "fixture.db").absolutePath)
            .openHelperFactory(SupportOpenHelperFactory(ByteArray(32) { (it + 1).toByte() }))
            .addCallback(AppDatabase.SchemaCallback).build()
        db.openHelper.writableDatabase.execSQL("INSERT INTO user_currency (code,is_default,enabled_at) VALUES ('JOD',1,1)")
        StreamingAeadConfig.register()
        val aead = KeysetHandle.generateNew(PredefinedStreamingAeadParameters.AES256_GCM_HKDF_4KB)
            .getPrimitive(RegistryConfiguration.get(), StreamingAead::class.java)
        store = PrivateFileStore(File(root, "private"), aead)
    }
    @After fun cleanup() { db.close(); root.deleteRecursively() }
    private fun source() = DatabaseBackupSource(db, store, JsonValue.obj())

    @Test fun encryptedRoomSchemaExportsEveryDeclaredTableAndDefaultCurrency() {
        val bytes = ByteArrayOutputStream()
        val result = ExportCoordinator(iterations = 1_000).export(
            { bytes }, { ByteArrayInputStream(bytes.toByteArray()) }, source(),
            "long private passphrase".toCharArray(), "test", 2,
        )
        assertEquals("JOD", result.manifest.defaultCurrency)
        assertEquals(BackupTables.EXPORTED.toSet(), result.manifest.tables.map { it.name }.toSet())
        for (table in result.manifest.tables) {
            val actual = db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM \"${table.name}\"").use {
                it.moveToFirst(); it.getLong(0)
            }
            assertEquals(table.name, actual, table.rows)
            assertEquals(ExportSchema.shapeOf(table.name).columns, table.columns)
        }
        assertFalse(db.openHelper.readableDatabase.inTransaction())
    }

    @Test fun abandoningSuspendedRowSequenceReleasesCursorAndTransaction() {
        val snapshot = source()
        val iterator = snapshot.tables().first { it.name == "user_currency" }.rows.iterator()
        assertTrue(iterator.hasNext())
        assertEquals(JsonValue.Str("JOD"), iterator.next()["code"])
        snapshot.close()
        snapshot.close()
        assertFalse(db.openHelper.readableDatabase.inTransaction())
        db.openHelper.writableDatabase.execSQL("UPDATE user_currency SET enabled_at=2 WHERE code='JOD'")
    }

    @Test fun schemaDriftFailsBeforeExportAndReleasesTransaction() {
        db.openHelper.writableDatabase.execSQL("ALTER TABLE user_currency ADD COLUMN future_column TEXT")
        val snapshot = source()
        try {
            snapshot.tables()
            fail("v1 must reject a new column")
        } catch (_: IllegalStateException) { } finally { snapshot.close() }
        assertFalse(db.openHelper.readableDatabase.inTransaction())
    }
}
