package app.daftar.data.security

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.daftar.data.attachment.AttachmentKeyset
import app.daftar.data.attachment.PrivateFileStore
import app.daftar.data.attachment.StoreResult
import app.daftar.data.db.AppDatabase
import app.daftar.data.db.DatabaseOpener
import app.daftar.data.db.DatabaseState
import app.daftar.data.db.DbKeyProvider
import app.daftar.data.ops.FinancialOps
import app.daftar.domain.Outcome
import app.daftar.domain.money.Currency
import app.daftar.domain.money.Money
import app.daftar.domain.time.AppClock
import java.io.ByteArrayInputStream
import java.io.File
import java.security.KeyStore
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** TC-SEC05/06/07 with real SQLCipher, Tink and non-exportable Android Keystore keys. */
@RunWith(AndroidJUnit4::class)
class SecurityIsolationTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val keystore = KeystoreWrapper()
    private val root get() = File(context.noBackupFilesDir, "security-isolation-test")
    private val dbKey get() = File(root, "db.wrapped")
    private val attachmentKey get() = File(root, "attachments.wrapped")
    private val attachments get() = File(root, "attachments")
    private val pinAliasA = "test.security.isolation.pin.a"
    private val pinAliasB = "test.security.isolation.pin.b"
    private var openDb: AppDatabase? = null
    private val clock = object : AppClock {
        override fun now(): Instant = Instant.parse("2026-10-16T09:00:00Z")
        override fun zone(): ZoneId = ZoneId.of("UTC")
    }

    private fun reset() {
        openDb?.close()
        openDb = null
        context.deleteDatabase(AppDatabase.FILE_NAME)
        root.deleteRecursively()
        listOf(KeystoreWrapper.ALIAS_DB_PASSPHRASE, KeystoreWrapper.ALIAS_ATTACHMENTS_MASTER,
            pinAliasA, pinAliasB).forEach(keystore::deleteKey)
    }

    @Before fun before() = reset()
    @After fun after() = reset()

    private fun openDatabase(): AppDatabase {
        val state = DatabaseOpener(context, DbKeyProvider(keystore, dbKey,
            context.getDatabasePath(AppDatabase.FILE_NAME))).open()
        assertTrue("Expected encrypted database Ready", state is DatabaseState.Ready)
        return (state as DatabaseState.Ready).database.also { openDb = it }
    }

    private fun keyset() = AttachmentKeyset(keystore, attachmentKey) {
        File(attachments, "store").listFiles()?.isNotEmpty() == true
    }

    private fun checkAttachmentLoss(deleteMaster: Boolean) = runBlocking {
        val db = openDatabase()
        val ops = FinancialOps(db, clock)
        ops.enableCurrency(Currency.JOD, makeDefault = true)
        assertTrue(ops.setOpeningBalance("SEC:OPENING", Money(123456, Currency.JOD),
            LocalDate.of(2026, 10, 16)) is Outcome.Ok<*>)
        val dbWrappedBefore = dbKey.readBytes()
        val primitive = (keyset().streamingAead() as SecureResult.Success).value
        val store = PrivateFileStore(attachments, primitive, { Long.MAX_VALUE })
        val originals = listOf(
            byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte(), 0xe0.toByte()) + ByteArray(5000) { 65 },
            "%PDF-1.7\nsynthetic security fixture\n%%EOF".toByteArray(),
        )
        val persisted = originals.map { bytes ->
            val staged = (store.stage(ByteArrayInputStream(bytes), bytes.size.toLong()) as StoreResult.Ok).value
            assertTrue(store.promote(staged) is StoreResult.Ok)
            val file = store.storeFile(staged.privateFileId)
            val encrypted = file.readBytes()
            assertFalse(encrypted.copyOf(minOf(4, encrypted.size)).contentEquals(bytes.copyOf(4)))
            assertArrayEquals(bytes, (store.openForRead(staged.privateFileId) as StoreResult.Ok).value.use { it.readBytes() })
            file to encrypted
        }
        val keysetBefore = attachmentKey.readBytes()
        if (deleteMaster) keystore.deleteKey(KeystoreWrapper.ALIAS_ATTACHMENTS_MASTER)
        else assertTrue(attachmentKey.delete())
        // Recreate the provider as a fresh process would, without retaining the decryption primitive.
        assertEquals(SecureResult.Failure(SecureStorageError.KEY_UNAVAILABLE), keyset().streamingAead())
        if (deleteMaster) assertArrayEquals(keysetBefore, attachmentKey.readBytes())
        else assertFalse(attachmentKey.exists())
        persisted.forEach { (file, ciphertext) -> assertArrayEquals(ciphertext, file.readBytes()) }
        assertArrayEquals(dbWrappedBefore, dbKey.readBytes())
        db.close()
        openDb = null
        val reopened = openDatabase()
        assertEquals(123456L, reopened.openingBalanceDao().find("JOD")!!.amountMinor)
        assertEquals(1, reopened.openingBalanceDao().history("JOD").size)
    }

    @Test fun lostAttachmentMasterPreservesEncryptedDocumentsAndMoney() = checkAttachmentLoss(true)
    @Test fun missingAttachmentKeysetIsNotRecreatedAndMoneyStillOpens() = checkAttachmentLoss(false)

    @Test fun copiedPinRecordCannotVerifyWithAnotherRealNonExportableKey() {
        val original = File(root, "pin-a")
        val copied = File(root, "pin-b")
        val owner = PinVerifier(original, { keystore.hmac(pinAliasA, it) }, iterations = PinVerifier.MIN_ITERATIONS)
        assertTrue(owner.enroll("482916".toCharArray()) is SecureResult.Success)
        copied.writeBytes(original.readBytes())
        val other = PinVerifier(copied, { keystore.hmac(pinAliasB, it) }, iterations = PinVerifier.MIN_ITERATIONS)
        val sample = LockClockSample(1_000_000, 50_000, 3)
        assertTrue(other.verify("482916".toCharArray(), sample) is PinVerifier.Result.Wrong)
        assertEquals(PinVerifier.Result.Success, owner.verify("482916".toCharArray(), sample))
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        assertNull(store.getKey(pinAliasA, null).encoded)
        assertNull(store.getKey(pinAliasB, null).encoded)
    }
}
