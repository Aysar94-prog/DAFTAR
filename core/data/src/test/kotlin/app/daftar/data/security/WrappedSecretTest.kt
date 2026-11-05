package app.daftar.data.security

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class WrappedSecretTest {

    private val sample = WrappedSecret(1, ByteArray(12) { it.toByte() }, ByteArray(48) { (it * 3).toByte() })

    @Test
    fun encodeDecodeRoundTrip() {
        val decoded = WrappedSecret.decode(sample.encode())
        assertEquals(SecureResult.Success(sample), decoded)
    }

    @Test
    fun unknownVersionIsMalformed() {
        val bytes = sample.encode().also { it[0] = 9 }
        assertEquals(SecureResult.Failure(SecureStorageError.MALFORMED), WrappedSecret.decode(bytes))
    }

    @Test
    fun truncatedDataIsMalformed() {
        assertEquals(SecureResult.Failure(SecureStorageError.MALFORMED), WrappedSecret.decode(byteArrayOf(1)))
        assertEquals(SecureResult.Failure(SecureStorageError.MALFORMED), WrappedSecret.decode(sample.encode().copyOf(20)))
    }

    @Test
    fun aadBindsAliasAndVersion() {
        assertFalse(WrappedSecret.aad("a").contentEquals(WrappedSecret.aad("b")))
        assertFalse(WrappedSecret.aad("a", 1).contentEquals(WrappedSecret.aad("a", 2)))
        assertArrayEquals("daftar:x:v1".toByteArray(), WrappedSecret.aad("x"))
    }
}
