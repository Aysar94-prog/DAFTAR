package app.daftar.data.security

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.security.SecureRandom
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith

/** Real Android Keystore behaviour; Keystore cannot be exercised under Robolectric. */
@RunWith(AndroidJUnit4::class)
class KeystoreWrapperTest {

    private val keystore = KeystoreWrapper()
    private val alias = "test.wrap.alias"
    private val hmacAlias = "test.hmac.alias"

    @After
    fun tearDown() {
        keystore.deleteKey(alias)
        keystore.deleteKey(hmacAlias)
    }

    private fun passphrase() = ByteArray(32).also { SecureRandom().nextBytes(it) }

    // M01-P01-T06 acceptance: wrapping and unwrapping a 32-byte passphrase succeeds.
    @Test
    fun wrapUnwrapRoundTrip() {
        val secret = passphrase()
        val wrapped = (keystore.wrap(alias, secret) as SecureResult.Success).value
        assertFalse(wrapped.contentEquals(secret))
        assertArrayEquals(secret, keystore.unwrap(alias, wrapped).getOrNull())
    }

    // M01-P01-T06 acceptance: flipping a single bit makes unwrap fail with an error code.
    @Test
    fun singleBitFlipIsDetectedAsTampered() {
        val wrapped = (keystore.wrap(alias, passphrase()) as SecureResult.Success).value
        val tampered = wrapped.copyOf().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 0x01).toByte() }
        assertEquals(SecureResult.Failure(SecureStorageError.TAMPERED), keystore.unwrap(alias, tampered))
    }

    @Test
    fun blobCannotBeUnwrappedUnderAnotherAlias() {
        val wrapped = (keystore.wrap(alias, passphrase()) as SecureResult.Success).value
        keystore.wrap(hmacAlias + ".aes", byteArrayOf(0)) // ensure a second AES key exists
        val result = keystore.unwrap(hmacAlias + ".aes", wrapped)
        keystore.deleteKey(hmacAlias + ".aes")
        assertEquals(SecureResult.Failure(SecureStorageError.TAMPERED), result)
    }

    @Test
    fun missingKeyIsReportedAsUnavailable() {
        val wrapped = (keystore.wrap(alias, passphrase()) as SecureResult.Success).value
        keystore.deleteKey(alias)
        assertEquals(SecureResult.Failure(SecureStorageError.KEY_UNAVAILABLE), keystore.unwrap(alias, wrapped))
    }

    @Test
    fun hmacIsDeterministicPerKeyAndInput() {
        val a = keystore.hmac(hmacAlias, "123456".toByteArray()).getOrNull()!!
        val b = keystore.hmac(hmacAlias, "123456".toByteArray()).getOrNull()!!
        val c = keystore.hmac(hmacAlias, "654321".toByteArray()).getOrNull()!!
        assertArrayEquals(a, b)
        assertFalse(a.contentEquals(c))
        assertEquals(32, a.size)
    }
}
