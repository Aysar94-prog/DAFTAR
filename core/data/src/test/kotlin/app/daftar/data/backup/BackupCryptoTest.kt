package app.daftar.data.backup

import com.google.crypto.tink.StreamingAead
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupCryptoTest {

    private val passphrase = "correct horse battery staple".toCharArray()

    @Test
    fun derivationMatchesThePublishedPbkdf2HmacSha256Vectors() {
        // Standard PBKDF2-HMAC-SHA256 vectors (RFC 7914 / widely published): P="password", S="salt".
        val salt = "salt".toByteArray(Charsets.US_ASCII)
        assertEquals(
            "120fb6cffcf8b32c43e7225256c4f837a86548c92ccc35480805987cb70be17b",
            BackupCrypto.deriveKey("password".toCharArray(), salt, 1).toHex(),
        )
        assertEquals(
            "c5e478d59288c841aa530db6845c4c8d962893a001ce4e11a4963873aa98134a",
            BackupCrypto.deriveKey("password".toCharArray(), salt, 4_096).toHex(),
        )
    }

    @Test
    fun derivationIsDeterministicForTheSameSaltAndIterations() {
        val salt = ByteArray(16) { it.toByte() }
        val a = BackupCrypto.deriveKey(passphrase, salt, 1_000)
        val b = BackupCrypto.deriveKey(passphrase, salt, 1_000)
        assertArrayEquals(a, b)
        assertEquals(BackupCrypto.KEY_BYTES, a.size)
    }

    @Test
    fun differentSaltPassphraseOrIterationsDeriveDifferentKeys() {
        val salt = ByteArray(16) { it.toByte() }
        val other = ByteArray(16) { (it + 1).toByte() }
        val baseline = BackupCrypto.deriveKey(passphrase, salt, 1_000)
        assertFalse(baseline.contentEquals(BackupCrypto.deriveKey(passphrase, other, 1_000)))
        assertFalse(baseline.contentEquals(BackupCrypto.deriveKey("other".toCharArray(), salt, 1_000)))
        assertFalse(baseline.contentEquals(BackupCrypto.deriveKey(passphrase, salt, 2_000)))
    }

    // The streaming cipher must authenticate: a bit flip anywhere breaks decryption.
    @Test
    fun streamingAeadDetectsTampering() {
        val key = BackupCrypto.deriveKey(passphrase, ByteArray(16), 1_000)
        val aead = BackupCrypto.streamingAead(key)
        val aad = "header".toByteArray()
        val plaintext = ByteArray(3 * (1 shl 20)) { (it % 251).toByte() }
        val ciphertext = ByteArrayOutputStream().also { out ->
            aead.newEncryptingStream(out, aad).use { it.write(plaintext) }
        }.toByteArray()
        assertFalse(ciphertext.size < plaintext.size)

        // Intact.
        aead.newDecryptingStream(ByteArrayInputStream(ciphertext), aad).use {
            assertArrayEquals(plaintext, it.readBytes())
        }
        // Flip one byte in the ciphertext body.
        val flipped = ciphertext.copyOf().also { it[it.size / 2] = (it[it.size / 2].toInt() xor 1).toByte() }
        assertTrue(readFails(aead, flipped, aad))
        // Change the associated data (the header).
        assertTrue(readFails(aead, ciphertext, "Header".toByteArray()))
        // Truncate.
        assertTrue(readFails(aead, ciphertext.copyOf(ciphertext.size - 1), aad))
    }

    @Test
    fun wrongKeyMaterialCannotDecrypt() {
        val aad = ByteArray(0)
        val plaintext = "secret".toByteArray()
        val ciphertext = ByteArrayOutputStream().also { out ->
            BackupCrypto.streamingAead(BackupCrypto.deriveKey(passphrase, ByteArray(16), 1_000))
                .newEncryptingStream(out, aad).use { it.write(plaintext) }
        }.toByteArray()
        val otherKey = BackupCrypto.deriveKey("nope".toCharArray(), ByteArray(16), 1_000)
        assertTrue(readFails(BackupCrypto.streamingAead(otherKey), ciphertext, aad))
    }

    @Test
    fun keyMaterialMustBeTheExpectedSize() {
        try {
            BackupCrypto.streamingAead(ByteArray(16))
            throw AssertionError("expected rejection")
        } catch (expected: IllegalArgumentException) {
        }
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    private fun readFails(aead: StreamingAead, ciphertext: ByteArray, aad: ByteArray): Boolean = try {
        aead.newDecryptingStream(ByteArrayInputStream(ciphertext), aad).use { it.readBytes() }
        false
    } catch (expected: Exception) {
        true
    }
}
