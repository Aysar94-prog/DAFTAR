package app.daftar.data.attachment

import app.daftar.data.security.AtomicFiles
import app.daftar.data.security.KeystoreWrapper
import app.daftar.data.security.SecureResult
import app.daftar.data.security.SecureStorageError
import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.StreamingAead
import com.google.crypto.tink.TinkProtoKeysetFormat
import com.google.crypto.tink.streamingaead.PredefinedStreamingAeadParameters
import com.google.crypto.tink.streamingaead.StreamingAeadConfig
import java.io.File
import java.security.GeneralSecurityException

/**
 * Loads or creates the attachment Tink keyset (ADR-009). The keyset is serialized *encrypted*
 * with an [Aead] backed by the non-exportable Keystore key [KeystoreWrapper.ALIAS_ATTACHMENTS_MASTER]
 * (Tink's recommended pattern; `security-crypto` is deprecated and not used), and stored in
 * noBackupFilesDir.
 *
 * A new keyset is created only when no attachments exist yet. If attachments exist but the keyset
 * is missing, [SecureStorageError.KEY_UNAVAILABLE] is returned — never a fresh keyset.
 */
class AttachmentKeyset(
    private val keystore: KeystoreWrapper,
    private val wrappedKeysetFile: File,
    private val hasExistingAttachments: () -> Boolean,
) {
    private val keysetAead = KeystoreAead(keystore, KeystoreWrapper.ALIAS_ATTACHMENTS_MASTER)

    fun streamingAead(): SecureResult<StreamingAead> {
        registerPrimitives()
        val stored = when (val r = AtomicFiles.read(wrappedKeysetFile)) {
            is SecureResult.Failure -> return r
            is SecureResult.Success -> r.value
        }
        val handle = if (stored != null) {
            try {
                TinkProtoKeysetFormat.parseEncryptedKeyset(stored, keysetAead, KEYSET_AD, RegistryConfiguration.get())
            } catch (e: KeystoreAead.Unavailable) {
                return SecureResult.Failure(SecureStorageError.KEY_UNAVAILABLE)
            } catch (e: GeneralSecurityException) {
                return SecureResult.Failure(SecureStorageError.TAMPERED)
            }
        } else {
            if (hasExistingAttachments()) return SecureResult.Failure(SecureStorageError.KEY_UNAVAILABLE)
            val created = KeysetHandle.generateNew(PredefinedStreamingAeadParameters.AES256_GCM_HKDF_4KB)
            val encrypted = try {
                TinkProtoKeysetFormat.serializeEncryptedKeyset(created, keysetAead, KEYSET_AD, RegistryConfiguration.get())
            } catch (e: GeneralSecurityException) {
                return SecureResult.Failure(SecureStorageError.KEY_UNAVAILABLE)
            }
            if (AtomicFiles.write(wrappedKeysetFile, encrypted) is SecureResult.Failure) {
                return SecureResult.Failure(SecureStorageError.IO_FAILURE)
            }
            created
        }
        return SecureResult.Success(handle.getPrimitive(RegistryConfiguration.get(), StreamingAead::class.java))
    }

    companion object {
        /** Public SDK registration only: no key files, key unwrapping or document reads. */
        fun registerPrimitives() { StreamingAeadConfig.register() }
        private val KEYSET_AD = "daftar:attachments-keyset:v1".toByteArray()
    }
}

/** Tink [Aead] over [KeystoreWrapper] AES-GCM; associated data is bound into the GCM AAD. */
internal class KeystoreAead(private val keystore: KeystoreWrapper, private val alias: String) : Aead {

    class Unavailable : GeneralSecurityException()

    override fun encrypt(plaintext: ByteArray, associatedData: ByteArray?): ByteArray =
        when (val r = keystore.wrap(alias, plaintext, associatedData ?: ByteArray(0))) {
            is SecureResult.Success -> r.value
            is SecureResult.Failure -> throw Unavailable()
        }

    override fun decrypt(ciphertext: ByteArray, associatedData: ByteArray?): ByteArray =
        when (val r = keystore.unwrap(alias, ciphertext, associatedData ?: ByteArray(0))) {
            is SecureResult.Success -> r.value
            is SecureResult.Failure ->
                if (r.error == SecureStorageError.KEY_UNAVAILABLE) throw Unavailable() else throw GeneralSecurityException("decrypt")
        }
}
