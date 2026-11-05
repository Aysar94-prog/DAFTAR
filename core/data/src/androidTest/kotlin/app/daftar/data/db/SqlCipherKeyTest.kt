package app.daftar.data.db

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.util.UUID
import net.zetetic.database.DatabaseErrorHandler
import net.zetetic.database.sqlcipher.SQLiteDatabase
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SqlCipherKeyTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val name = "cipher-key-${UUID.randomUUID()}.db"
    private val file get() = context.getDatabasePath(name)
    private val key = ByteArray(32) { (it * 7).toByte() }

    @Before fun load() { System.loadLibrary("sqlcipher"); file.parentFile!!.mkdirs() }
    @After fun cleanup() { context.deleteDatabase(name); context.deleteDatabase("$name.source"); key.fill(0) }

    private fun native(path: File, material: ByteArray, flags: Int) = SQLiteDatabase.openDatabase(
        path.path, material, null, flags, DatabaseErrorHandler { _, error -> throw error }, null)
    private fun legacy(path: File = file): SQLiteDatabase = native(path, key,
        SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.CREATE_IF_NECESSARY).also {
        it.execSQL("PRAGMA user_version=2")
        it.execSQL("CREATE TABLE retained(id INTEGER PRIMARY KEY, value TEXT NOT NULL)")
        it.execSQL("INSERT INTO retained VALUES(1, 'synthetic retained row')")
    }
    private fun assertRow(db: SQLiteDatabase) {
        assertEquals(2, db.version)
        db.query("SELECT value FROM retained WHERE id=1").use {
            assertTrue(it.moveToFirst()); assertEquals("synthetic retained row", it.getString(0))
        }
    }
    private fun rawReopens() = native(file, SqlCipherKey.raw(key), SQLiteDatabase.OPEN_READONLY).use(::assertRow)

    @Test fun legacyConversionKeepsRowsAndRawKeyReopens() {
        legacy().close()
        val originalKey = key.copyOf()
        SqlCipherKey.openCompatible(file.path, key, SQLiteDatabase.OPEN_READONLY).use(::assertRow)
        assertArrayEquals(originalKey, key)
        rawReopens()
        assertFalse(file.readBytes().take(16).toByteArray().contentEquals("SQLite format 3\u0000".toByteArray()))
    }

    @Test fun wrongKeysPreserveBothFormats() {
        legacy().close()
        repeat(2) {
            val before = file.readBytes()
            val failed = runCatching {
                SqlCipherKey.openCompatible(file.path, ByteArray(32) { 99 }, SQLiteDatabase.OPEN_READONLY).use(::assertRow)
            }
            assertTrue("Wrong key must fail closed", failed.isFailure)
            assertArrayEquals("Wrong-key attempt must not modify/delete the book", before, file.readBytes())
            SqlCipherKey.openCompatible(file.path, key, SQLiteDatabase.OPEN_READONLY).use(::assertRow)
            rawReopens()
        }
    }

    @Test fun interruptedConversionCanRetryEitherBoundary() {
        for (point in listOf("cipher.rekey.before", "cipher.rekey.after")) {
            context.deleteDatabase(name)
            legacy().close()
            try {
                SqlCipherKey.openCompatible(file.path, key, SQLiteDatabase.OPEN_READONLY) {
                    if (it == point) error("synthetic boundary interruption")
                }.close()
                fail("Expected injected boundary interruption")
            } catch (failure: IllegalStateException) {
                assertEquals("synthetic boundary interruption", failure.message)
            }
            SqlCipherKey.openCompatible(file.path, key, SQLiteDatabase.OPEN_READONLY).use(::assertRow)
            rawReopens()
        }
    }

    @Test fun legacyWalContentsSurviveConversion() {
        val source = context.getDatabasePath("$name.source")
        native(source, key, SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.CREATE_IF_NECESSARY).use { db ->
            assertTrue(db.enableWriteAheadLogging())
            db.query("PRAGMA wal_autocheckpoint=0").use { assertTrue(it.moveToFirst()) }
            db.execSQL("PRAGMA user_version=2")
            db.execSQL("CREATE TABLE retained(id INTEGER PRIMARY KEY, value TEXT NOT NULL)")
            db.execSQL("INSERT INTO retained VALUES(1, 'synthetic retained row')")
            val wal = File(source.path + "-wal")
            assertTrue(wal.length() > 32)
            source.copyTo(file)
            wal.copyTo(File(file.path + "-wal"))
        }
        SqlCipherKey.openCompatible(file.path, key, SQLiteDatabase.OPEN_READONLY).use(::assertRow)
        rawReopens()
    }
}
