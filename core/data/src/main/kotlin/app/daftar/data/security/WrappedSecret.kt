package app.daftar.data.security

/**
 * On-disk format of a secret wrapped with AES-256-GCM:
 * `[version:1][ivLength:1][iv][ciphertext||tag]`. The key alias and version are bound as AAD, so a
 * blob cannot be replayed under another alias. Pure Kotlin so the format is unit-testable.
 */
data class WrappedSecret(val version: Int, val iv: ByteArray, val ciphertext: ByteArray) {

    fun encode(): ByteArray {
        require(version in 0..255 && iv.size in 1..255)
        return byteArrayOf(version.toByte(), iv.size.toByte()) + iv + ciphertext
    }

    override fun equals(other: Any?): Boolean =
        other is WrappedSecret && version == other.version &&
            iv.contentEquals(other.iv) && ciphertext.contentEquals(other.ciphertext)

    override fun hashCode(): Int = 31 * (31 * version + iv.contentHashCode()) + ciphertext.contentHashCode()

    companion object {
        const val CURRENT_VERSION = 1
        private const val GCM_TAG_BYTES = 16

        fun decode(bytes: ByteArray): SecureResult<WrappedSecret> {
            if (bytes.size < 2) return SecureResult.Failure(SecureStorageError.MALFORMED)
            val version = bytes[0].toInt() and 0xFF
            val ivLength = bytes[1].toInt() and 0xFF
            if (version != CURRENT_VERSION || ivLength == 0) return SecureResult.Failure(SecureStorageError.MALFORMED)
            if (bytes.size < 2 + ivLength + GCM_TAG_BYTES) return SecureResult.Failure(SecureStorageError.MALFORMED)
            val iv = bytes.copyOfRange(2, 2 + ivLength)
            val ciphertext = bytes.copyOfRange(2 + ivLength, bytes.size)
            return SecureResult.Success(WrappedSecret(version, iv, ciphertext))
        }

        fun aad(alias: String, version: Int = CURRENT_VERSION): ByteArray =
            "daftar:$alias:v$version".toByteArray(Charsets.UTF_8)
    }
}
