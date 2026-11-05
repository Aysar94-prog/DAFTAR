package app.daftar.data.backup

import com.google.crypto.tink.InsecureSecretKeyAccess
import com.google.crypto.tink.StreamingAead
import com.google.crypto.tink.streamingaead.AesGcmHkdfStreamingKey
import com.google.crypto.tink.streamingaead.AesGcmHkdfStreamingParameters
import com.google.crypto.tink.subtle.AesGcmHkdfStreaming
import com.google.crypto.tink.util.SecretBytes
import java.io.InputStream
import java.io.OutputStream
import java.security.GeneralSecurityException
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * Key derivation and the streaming cipher of the export format (07 §8.2, ADR-019).
 *
 * The passphrase never touches the Keystore: the file must be restorable on another device, so the
 * key comes only from the passphrase the user enters (07 §8.1.3). The derived 32-byte key material
 * feeds Tink's `AesGcmHkdfStreaming`, which is the verified v1 choice named by the task
 * (`AesGcmHkdfStreaming` is public in tink-android 1.23.0). It works on plain JVM too, so the whole
 * format library is unit-testable without a device.
 */
object BackupCrypto {

    const val KEY_BYTES = 32
    private const val PBKDF2 = "PBKDF2WithHmacSHA256"

    /**
     * `K = PBKDF2-HMAC-SHA256(passphrase, salt, iterations, 32 bytes)`. [passphrase] is cleared by
     * the caller; this function copies it into a spec and clears that copy afterwards.
     */
    fun deriveKey(passphrase: CharArray, salt: ByteArray, iterations: Int): ByteArray {
        require(iterations > 0) { "iterations must be positive" }
        val spec = PBEKeySpec(passphrase, salt, iterations, KEY_BYTES * 8)
        try {
            return SecretKeyFactory.getInstance(PBKDF2).generateSecret(spec).encoded
        } catch (e: GeneralSecurityException) {
            throw BackupException(BackupError.UNSUPPORTED_PARAMETERS, e)
        } finally {
            spec.clearPassword()
        }
    }

    /** Builds the v1 streaming cipher from derived key material. */
    fun streamingAead(keyMaterial: ByteArray): StreamingAead {
        require(keyMaterial.size == KEY_BYTES) { "key material must be $KEY_BYTES bytes" }
        return try {
            val parameters = AesGcmHkdfStreamingParameters.builder()
                .setKeySizeBytes(KEY_BYTES)
                .setDerivedAesGcmKeySizeBytes(KEY_BYTES)
                .setHkdfHashType(AesGcmHkdfStreamingParameters.HashType.SHA256)
                .setCiphertextSegmentSizeBytes(BackupHeader.SEGMENT_BYTES)
                .build()
            val key = AesGcmHkdfStreamingKey.create(
                parameters,
                SecretBytes.copyFrom(keyMaterial, InsecureSecretKeyAccess.get()),
            )
            AesGcmHkdfStreaming.create(key)
        } catch (e: GeneralSecurityException) {
            throw BackupException(BackupError.UNSUPPORTED_PARAMETERS, e)
        }
    }

    /** Convenience: derive from [header]'s salt/iterations, then encrypt with [header] as AAD. */
    fun encryptingStream(passphrase: CharArray, header: BackupHeader, out: OutputStream): OutputStream {
        val key = deriveKey(passphrase, header.salt, header.iterations)
        return try {
            streamingAead(key).newEncryptingStream(out, header.toBytes())
        } catch (e: GeneralSecurityException) {
            throw BackupException(BackupError.UNSUPPORTED_PARAMETERS, e)
        } catch (e: java.io.IOException) {
            throw BackupException(BackupError.AUTH_FAILED, e)
        } finally {
            key.fill(0)
        }
    }

    /** Convenience: derive from [header]'s salt/iterations, then decrypt with [header] as AAD. */
    fun decryptingStream(passphrase: CharArray, header: BackupHeader, input: InputStream): InputStream {
        val key = deriveKey(passphrase, header.salt, header.iterations)
        return try {
            streamingAead(key).newDecryptingStream(input, header.toBytes())
        } catch (e: GeneralSecurityException) {
            throw BackupException(BackupError.AUTH_FAILED, e)
        } catch (e: java.io.IOException) {
            throw BackupException(BackupError.AUTH_FAILED, e)
        } finally {
            key.fill(0)
        }
    }
}
