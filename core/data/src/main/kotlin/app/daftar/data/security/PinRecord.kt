package app.daftar.data.security

import java.util.Base64

/**
 * Persisted PIN verifier (06 §4). Holds no PIN and no PBKDF2 output — only the salt, iteration
 * count, the Keystore-HMAC'd verifier, and the failure/lockout counters. Serialized as simple
 * key=value lines; written with [AtomicFiles].
 */
data class PinRecord(
    val version: Int,
    val salt: ByteArray,
    val iterations: Int,
    val verifier: ByteArray,
    val failedAttempts: Int = 0,
    val lockout: Lockout? = null,
) {
    fun serialize(): ByteArray {
        val enc = Base64.getEncoder()
        val lines = mutableListOf(
            "version=$version",
            "salt=${enc.encodeToString(salt)}",
            "iterations=$iterations",
            "verifier=${enc.encodeToString(verifier)}",
            "failed=$failedAttempts",
        )
        lockout?.let {
            lines += "lockWall=${it.startWallMs}"
            lines += "lockElapsed=${it.startElapsedMs}"
            lines += "lockBoot=${it.startBootCount}"
            lines += "lockDuration=${it.durationMs}"
        }
        return lines.joinToString("\n").toByteArray(Charsets.UTF_8)
    }

    override fun equals(other: Any?): Boolean =
        other is PinRecord && version == other.version && salt.contentEquals(other.salt) &&
            iterations == other.iterations && verifier.contentEquals(other.verifier) &&
            failedAttempts == other.failedAttempts && lockout == other.lockout

    override fun hashCode(): Int = salt.contentHashCode() * 31 + verifier.contentHashCode()

    companion object {
        const val CURRENT_VERSION = 1

        fun parse(bytes: ByteArray): SecureResult<PinRecord> = try {
            val map = String(bytes, Charsets.UTF_8).lineSequence()
                .filter { '=' in it }
                .associate { it.substringBefore('=') to it.substringAfter('=') }
            val dec = Base64.getDecoder()
            val version = map.getValue("version").toInt()
            if (version != CURRENT_VERSION) throw IllegalArgumentException()
            val lockout = map["lockDuration"]?.let {
                Lockout(
                    startWallMs = map.getValue("lockWall").toLong(),
                    startElapsedMs = map.getValue("lockElapsed").toLong(),
                    startBootCount = map.getValue("lockBoot").toInt(),
                    durationMs = it.toLong(),
                )
            }
            val record = PinRecord(
                version = version,
                salt = dec.decode(map.getValue("salt")),
                iterations = map.getValue("iterations").toInt(),
                verifier = dec.decode(map.getValue("verifier")),
                failedAttempts = map.getValue("failed").toInt(),
                lockout = lockout,
            )
            if (record.salt.size < 16 || record.verifier.size != 32 || record.iterations < PinVerifier.MIN_ITERATIONS) {
                throw IllegalArgumentException()
            }
            SecureResult.Success(record)
        } catch (e: RuntimeException) {
            SecureResult.Failure(SecureStorageError.MALFORMED)
        }
    }
}
