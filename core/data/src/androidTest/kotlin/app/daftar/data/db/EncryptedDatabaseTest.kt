package app.daftar.data.db

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.daftar.data.security.KeystoreWrapper
import java.io.File
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** M01-P03-T01 acceptance on a real device: SQLCipher + Keystore-wrapped passphrase. */
@RunWith(AndroidJUnit4::class)
class EncryptedDatabaseTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val keystore = KeystoreWrapper()
    private val keyFile get() = File(context.noBackupFilesDir, "test/db_passphrase.wrapped")
    private val dbFile get() = context.getDatabasePath(AppDatabase.FILE_NAME)

    private fun opener() = DatabaseOpener(context, DbKeyProvider(keystore, keyFile, dbFile))

    private fun reset() {
        context.deleteDatabase(AppDatabase.FILE_NAME)
        keyFile.parentFile?.deleteRecursively()
        keystore.deleteKey(KeystoreWrapper.ALIAS_DB_PASSPHRASE)
    }

    @Before fun before() = reset()
    @After fun after() = reset()

    private fun openReady(): AppDatabase {
        val state = opener().open()
        assertTrue("expected Ready but was $state", state is DatabaseState.Ready)
        return (state as DatabaseState.Ready).database
    }

    @Test
    fun opensWritesAndReopens() = runTest {
        openReady().apply {
            assertEquals(1L, operationLogDao().insert(OperationLogEntity("k1", "TEST", 1L, null)))
            close()
        }
        val reopened = openReady()
        assertEquals("TEST", reopened.operationLogDao().find("k1")?.operationType)
        reopened.close()
    }

    // Acceptance: the database file is not readable as plain SQLite.
    @Test
    fun fileIsEncryptedOnDisk() {
        openReady().close()
        val header = ByteArray(16).also { buf -> dbFile.inputStream().use { it.read(buf) } } // readNBytes is API 33+ on Android
        assertFalse(header.contentEquals("SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)))
    }

    // Acceptance: a damaged wrapped-key file leads to the recovery state and nothing is deleted.
    @Test
    fun damagedKeyFileIsReportedAndDataIsKept() {
        openReady().close()
        val sizeBefore = dbFile.length()
        val bytes = keyFile.readBytes()
        keyFile.writeBytes(bytes.copyOf().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() })
        assertEquals(DatabaseState.Corrupt, opener().open())
        assertTrue(dbFile.exists())
        assertEquals(sizeBefore, dbFile.length())
    }

    // A missing key file for an existing database must never silently create a new key.
    @Test
    fun missingKeyForExistingDatabaseIsUnavailable() {
        openReady().close()
        val original = keyFile.readBytes()
        keyFile.delete()
        assertEquals(DatabaseState.KeyUnavailable, opener().open())
        assertFalse(keyFile.exists())
        keyFile.writeBytes(original) // restoring the key file restores access
        openReady().close()
    }

    @Test
    fun operationLogIsAppendOnlyAndIdempotent() = runTest {
        val db = openReady()
        val dao = db.operationLogDao()
        assertEquals(1L, dao.insert(OperationLogEntity("k", "PAY", 1L, "m1")))
        assertEquals(-1L, dao.insert(OperationLogEntity("k", "PAY", 2L, "m2")))
        assertEquals("m1", dao.find("k")?.resultRef)
        try {
            db.openHelper.writableDatabase.execSQL("UPDATE operation_log SET result_ref = 'x'")
            fail("update must be rejected by trigger")
        } catch (expected: Exception) {
            // SQLCipher raises its own SQLiteException type for RAISE(ABORT).
        }
        try {
            db.openHelper.writableDatabase.execSQL("DELETE FROM operation_log")
            fail("delete must be rejected by trigger")
        } catch (expected: Exception) {
        }
        db.close()
    }

    @Test
    fun keyIsStableAcrossOpens() {
        val provider = DbKeyProvider(keystore, keyFile, dbFile)
        val a = (provider.passphrase() as app.daftar.data.security.SecureResult.Success).value
        val b = (provider.passphrase() as app.daftar.data.security.SecureResult.Success).value
        assertArrayEquals(a, b)
        assertEquals(32, a.size)
    }
}
