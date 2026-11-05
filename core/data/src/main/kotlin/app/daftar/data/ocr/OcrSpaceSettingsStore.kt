package app.daftar.data.ocr

import android.content.Context
import app.daftar.data.security.AtomicFiles
import app.daftar.data.security.KeystoreWrapper
import app.daftar.data.security.SecureResult
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.charset.StandardCharsets
import javax.inject.Inject
import javax.inject.Singleton

data class OcrSpaceSettings(val enabled: Boolean = false, val apiKey: String? = null) {
    val configured: Boolean get() = !apiKey.isNullOrBlank()
}

/** Stores the opt-in and API credential only as an Android Keystore-wrapped no-backup file. */
@Singleton
class OcrSpaceSettingsStore @Inject constructor(
    @ApplicationContext context: Context,
    private val keystore: KeystoreWrapper,
) {
    private val file = File(context.noBackupFilesDir, "ocr_space_settings.bin")

    @Synchronized
    fun read(): OcrSpaceSettings {
        val wrapped = (AtomicFiles.read(file) as? SecureResult.Success)?.value ?: return OcrSpaceSettings()
        val plain = (keystore.unwrap(KeystoreWrapper.ALIAS_OCR_SPACE_API, wrapped) as? SecureResult.Success)?.value
            ?: return OcrSpaceSettings()
        return runCatching {
            DataInputStream(ByteArrayInputStream(plain)).use { input ->
                require(input.readUnsignedByte() == FORMAT_VERSION)
                val enabled = input.readBoolean()
                val size = input.readUnsignedShort()
                require(size <= MAX_KEY_BYTES)
                val bytes = ByteArray(size).also(input::readFully)
                require(input.available() == 0)
                OcrSpaceSettings(enabled, bytes.toString(StandardCharsets.UTF_8).takeIf(String::isNotBlank))
            }
        }.getOrDefault(OcrSpaceSettings())
    }

    @Synchronized
    fun saveApiKey(apiKey: String): Boolean {
        val key = apiKey.trim()
        if (key.isBlank() || key.toByteArray(StandardCharsets.UTF_8).size > MAX_KEY_BYTES) return false
        return write(read().copy(apiKey = key))
    }

    @Synchronized
    fun setEnabled(enabled: Boolean): Boolean {
        val current = read()
        if (enabled && !current.configured) return false
        return write(current.copy(enabled = enabled))
    }

    @Synchronized
    fun clearApiKey(): Boolean = write(OcrSpaceSettings())

    private fun write(settings: OcrSpaceSettings): Boolean = runCatching {
        val key = settings.apiKey.orEmpty().toByteArray(StandardCharsets.UTF_8)
        require(key.size <= MAX_KEY_BYTES)
        val plain = ByteArrayOutputStream().use { bytes ->
            DataOutputStream(bytes).use { output ->
                output.writeByte(FORMAT_VERSION)
                output.writeBoolean(settings.enabled && settings.configured)
                output.writeShort(key.size)
                output.write(key)
            }
            bytes.toByteArray()
        }
        val wrapped = (keystore.wrap(KeystoreWrapper.ALIAS_OCR_SPACE_API, plain) as? SecureResult.Success)?.value
            ?: return false
        AtomicFiles.write(file, wrapped) is SecureResult.Success
    }.getOrDefault(false)

    private companion object {
        const val FORMAT_VERSION = 1
        const val MAX_KEY_BYTES = 2048
    }
}
