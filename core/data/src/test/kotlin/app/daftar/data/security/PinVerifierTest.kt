package app.daftar.data.security

import java.io.File
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PinVerifierTest {

    @get:Rule
    val tmp = TemporaryFolder()

    // Software HMAC stands in for the Keystore key (the real key is covered by KeystoreWrapperTest).
    private fun hmacWith(key: ByteArray): (ByteArray) -> SecureResult<ByteArray> = { data ->
        SecureResult.Success(Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(data))
    }

    private val deviceKey = ByteArray(32) { 7 }
    private val t0 = LockClockSample(wallMs = 1_000_000, elapsedMs = 50_000, bootCount = 3)

    private fun verifier(file: File = File(tmp.root, "pin"), key: ByteArray = deviceKey) =
        PinVerifier(file, hmacWith(key), iterations = PinVerifier.MIN_ITERATIONS)

    private fun PinVerifier.verify(pin: String, at: LockClockSample = t0) = verify(pin.toCharArray(), at)

    @Test
    fun correctPinUnlocksAndWrongPinIsRejected() {
        val v = verifier()
        assertFalse(v.isEnrolled())
        v.enroll("482916".toCharArray())
        assertTrue(v.isEnrolled())
        assertEquals(PinVerifier.Result.Success, v.verify("482916"))
        assertEquals(PinVerifier.Result.Wrong(attemptsBeforeLockout = 4, lockoutMs = 0), v.verify("482917"))
    }

    @Test
    fun storedFileContainsNoPin() {
        val file = File(tmp.root, "pin")
        verifier(file).enroll("482916".toCharArray())
        assertFalse(file.readText().contains("482916"))
    }

    // 06 §4: a verifier file copied to another device (different Keystore key) never verifies.
    @Test
    fun copiedFileDoesNotVerifyWithAnotherDeviceKey() {
        val file = File(tmp.root, "pin")
        verifier(file).enroll("482916".toCharArray())
        val otherDevice = verifier(file, key = ByteArray(32) { 9 })
        assertTrue(otherDevice.verify("482916") is PinVerifier.Result.Wrong)
    }

    @Test
    fun fiveFailuresStartA30SecondLockoutThatEscalates() {
        val v = verifier().apply { enroll("482916".toCharArray()) }
        repeat(4) { assertEquals(0L, (v.verify("000001") as PinVerifier.Result.Wrong).lockoutMs) }
        assertEquals(PinVerifier.Result.Wrong(0, 30_000), v.verify("000001"))
        // During lockout even the correct PIN is refused without being checked.
        assertTrue(v.verify("482916", t0.copy(elapsedMs = t0.elapsedMs + 10_000)) is PinVerifier.Result.LockedOut)
        val after = t0.copy(wallMs = t0.wallMs + 31_000, elapsedMs = t0.elapsedMs + 31_000)
        assertEquals(PinVerifier.Result.Wrong(0, 60_000), v.verify("000001", after))
    }

    @Test
    fun lockoutSurvivesProcessRestartBecauseItIsPersisted() {
        val file = File(tmp.root, "pin")
        verifier(file).apply { enroll("482916".toCharArray()); repeat(5) { verify("000001") } }
        assertTrue(verifier(file).verify("482916", t0.copy(elapsedMs = t0.elapsedMs + 5_000)) is PinVerifier.Result.LockedOut)
    }

    @Test
    fun successResetsCounters() {
        val v = verifier().apply { enroll("482916".toCharArray()) }
        repeat(3) { v.verify("000001") }
        assertEquals(PinVerifier.Result.Success, v.verify("482916"))
        assertEquals(PinVerifier.Result.Wrong(4, 0), v.verify("000001"))
    }

    @Test
    fun corruptFileIsReportedNotTreatedAsUnlocked() {
        val file = File(tmp.root, "pin").apply { writeText("garbage") }
        assertEquals(PinVerifier.Result.Error(SecureStorageError.MALFORMED), verifier(file).verify("482916"))
    }

    @Test
    fun recordRoundTrip() {
        val r = PinRecord(1, ByteArray(16) { 1 }, 120_000, ByteArray(32) { 2 }, 6, Lockout(10, 20, 3, 60_000))
        assertEquals(r, (PinRecord.parse(r.serialize()) as SecureResult.Success).value)
        assertNull(PinRecord.parse("version=1".toByteArray()).getOrNull())
    }

    /** Block the parent only after reading the record, reproducing a failed atomic save. */
    private fun writeFailingVerifier(file: File): PinVerifier = PinVerifier(file, { input ->
        val parent = file.parentFile
        assertTrue(parent.renameTo(File(tmp.root, parent.name + "-preserved")))
        parent.writeText("not a directory")
        hmacWith(deviceKey)(input)
    }, iterations = PinVerifier.MIN_ITERATIONS)

    private fun preservedRecord(file: File) = File(tmp.root, file.parentFile.name + "-preserved/${file.name}")

    @Test
    fun wrongPinReturnsStorageErrorWhenAttemptCannotBePersisted() {
        val file = File(tmp.newFolder("wrong-save"), "pin")
        verifier(file).enroll("482916".toCharArray())
        val before = file.readBytes()
        assertEquals(PinVerifier.Result.Error(SecureStorageError.IO_FAILURE),
            writeFailingVerifier(file).verify("482917"))
        assertArrayEquals(before, preservedRecord(file).readBytes())
    }

    @Test
    fun correctPinCannotUnlockWhenFailedAttemptResetCannotBePersisted() {
        val file = File(tmp.newFolder("reset-save"), "pin")
        val enrolled = verifier(file)
        enrolled.enroll("482916".toCharArray())
        enrolled.verify("482917")
        val before = file.readBytes()
        assertEquals(PinVerifier.Result.Error(SecureStorageError.IO_FAILURE),
            writeFailingVerifier(file).verify("482916"))
        assertArrayEquals(before, preservedRecord(file).readBytes())
    }

    @Test
    fun correctPinCannotUnlockWhenCleanRecordCannotBePersisted() {
        val file = File(tmp.newFolder("clean-save"), "pin")
        verifier(file).enroll("482916".toCharArray())
        val before = file.readBytes()
        assertEquals(PinVerifier.Result.Error(SecureStorageError.IO_FAILURE),
            writeFailingVerifier(file).verify("482916"))
        assertArrayEquals(before, preservedRecord(file).readBytes())
    }
}
