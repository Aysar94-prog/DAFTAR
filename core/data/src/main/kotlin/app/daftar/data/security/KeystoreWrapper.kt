package app.daftar.data.security

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Android Keystore operations used by the PIN verifier (ADR-010), the database passphrase
 * (ADR-008) and the attachment keyset (ADR-009).
 *
 * Keys are non-exportable and are NOT bound to user authentication or to an unlocked device:
 * due-date processing and reminders must work while the app or the phone is locked (06 §6.1).
 * StrongBox is preferred when present; otherwise the TEE-backed Keystore is used.
 */
class KeystoreWrapper {

    private val keyStore: KeyStore by lazy { KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) } }

    /** Wraps [plaintext] (e.g. a 32-byte passphrase) with the AES-GCM key named [alias]. */
    fun wrap(alias: String, plaintext: ByteArray, extraAad: ByteArray = EMPTY): SecureResult<ByteArray> = guard {
        val cipher = Cipher.getInstance(AES_GCM)
        cipher.init(Cipher.ENCRYPT_MODE, aesKey(alias))
        cipher.updateAAD(WrappedSecret.aad(alias) + extraAad)
        val ciphertext = cipher.doFinal(plaintext)
        WrappedSecret(WrappedSecret.CURRENT_VERSION, cipher.iv, ciphertext).encode()
    }

    /** Unwraps data produced by [wrap]; modification of any byte yields [SecureStorageError.TAMPERED]. */
    fun unwrap(alias: String, wrapped: ByteArray, extraAad: ByteArray = EMPTY): SecureResult<ByteArray> {
        val secret = when (val decoded = WrappedSecret.decode(wrapped)) {
            is SecureResult.Failure -> return decoded
            is SecureResult.Success -> decoded.value
        }
        if (!keyStore.containsAlias(alias)) return SecureResult.Failure(SecureStorageError.KEY_UNAVAILABLE)
        return guard {
            val cipher = Cipher.getInstance(AES_GCM)
            cipher.init(Cipher.DECRYPT_MODE, existingKey(alias), GCMParameterSpec(GCM_TAG_BITS, secret.iv))
            cipher.updateAAD(WrappedSecret.aad(alias, secret.version) + extraAad)
            cipher.doFinal(secret.ciphertext)
        }
    }

    /** HMAC-SHA256 with the non-exportable key [alias] (PIN verifier, 06 §4). */
    fun hmac(alias: String, data: ByteArray): SecureResult<ByteArray> = guard {
        val mac = Mac.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256)
        mac.init(hmacKey(alias))
        mac.doFinal(data)
    }

    fun deleteKey(alias: String) {
        if (keyStore.containsAlias(alias)) keyStore.deleteEntry(alias)
    }

    private fun existingKey(alias: String): SecretKey =
        (keyStore.getEntry(alias, null) as? KeyStore.SecretKeyEntry)?.secretKey
            ?: throw KeyMissing()

    private fun aesKey(alias: String): SecretKey =
        if (keyStore.containsAlias(alias)) existingKey(alias)
        else generate(alias, KeyProperties.KEY_ALGORITHM_AES) {
            setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
        }

    private fun hmacKey(alias: String): SecretKey =
        if (keyStore.containsAlias(alias)) existingKey(alias)
        else generate(alias, KeyProperties.KEY_ALGORITHM_HMAC_SHA256) { this }

    private fun generate(
        alias: String,
        algorithm: String,
        configure: KeyGenParameterSpec.Builder.() -> KeyGenParameterSpec.Builder,
    ): SecretKey {
        val purposes = if (algorithm == KeyProperties.KEY_ALGORITHM_AES) {
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        } else {
            KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY
        }
        fun spec(strongBox: Boolean): KeyGenParameterSpec =
            KeyGenParameterSpec.Builder(alias, purposes).configure().apply {
                if (strongBox && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) setIsStrongBoxBacked(true)
            }.build()

        val generator = KeyGenerator.getInstance(algorithm, ANDROID_KEYSTORE)
        return try {
            generator.init(spec(strongBox = true))
            generator.generateKey()
        } catch (e: Exception) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && e is StrongBoxUnavailableException) {
                generator.init(spec(strongBox = false))
                generator.generateKey()
            } else {
                throw e
            }
        }
    }

    private inline fun <T> guard(block: () -> T): SecureResult<T> = try {
        SecureResult.Success(block())
    } catch (e: AEADBadTagException) {
        SecureResult.Failure(SecureStorageError.TAMPERED)
    } catch (e: KeyPermanentlyInvalidatedException) {
        SecureResult.Failure(SecureStorageError.KEY_UNAVAILABLE)
    } catch (e: KeyMissing) {
        SecureResult.Failure(SecureStorageError.KEY_UNAVAILABLE)
    } catch (e: GeneralSecurityException) {
        SecureResult.Failure(SecureStorageError.KEY_UNAVAILABLE)
    }

    private class KeyMissing : GeneralSecurityException()

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val AES_GCM = "AES/GCM/NoPadding"
        private const val GCM_TAG_BITS = 128
        private val EMPTY = ByteArray(0)

        const val ALIAS_DB_PASSPHRASE = "daftar.db.passphrase.v1"
        const val ALIAS_ATTACHMENTS_MASTER = "daftar.attachments.master.v1"
        const val ALIAS_PIN_HMAC = "daftar.pin.hmac.v1"
        const val ALIAS_OCR_SPACE_API = "daftar.ocr.space.api.v1"
        const val ALIAS_AUTO_BACKUP = "daftar.backup.automatic.v1"
        const val ALIAS_AUTO_BACKUP_MAIL = "daftar.backup.mail.v1"
    }
}
