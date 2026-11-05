package app.daftar.data.security

import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * Enrolls and verifies the app PIN (ADR-010, 06 §4):
 * `k = PBKDF2-HMAC-SHA256(PIN, salt, iterations)`, `verifier = HMAC(K_pin, k)` where K_pin is a
 * non-exportable Keystore key. A copied verifier file cannot be brute-forced off the device.
 *
 * The PIN is a gate for the UI only; it does not encrypt data (06 §3). Pure JVM apart from the
 * injected [keyedHmac], so the logic is unit-testable with a software HMAC.
 */
class PinVerifier(
    private val file: File,
    private val keyedHmac: (ByteArray) -> SecureResult<ByteArray>,
    private val iterations: Int = DEFAULT_ITERATIONS,
    private val random: SecureRandom = SecureRandom(),
) {
    sealed interface Result {
        data object Success : Result
        /** Wrong PIN; [attemptsBeforeLockout] is 0 once lockouts have started. */
        data class Wrong(val attemptsBeforeLockout: Int, val lockoutMs: Long) : Result
        data class LockedOut(val remainingMs: Long) : Result
        data class Error(val error: SecureStorageError) : Result
    }

    fun isEnrolled(): Boolean = file.exists()

    fun enroll(pin: CharArray): SecureResult<Unit> {
        require(iterations >= MIN_ITERATIONS)
        val salt = ByteArray(16).also { random.nextBytes(it) }
        val verifier = when (val v = computeVerifier(pin, salt, iterations)) {
            is SecureResult.Failure -> return v
            is SecureResult.Success -> v.value
        }
        return AtomicFiles.write(file, PinRecord(PinRecord.CURRENT_VERSION, salt, iterations, verifier).serialize())
    }

    fun remainingLockoutMs(now: LockClockSample): Long = when (val r = load()) {
        is SecureResult.Success -> PinPolicy.remainingLockoutMs(r.value.lockout, now)
        is SecureResult.Failure -> 0
    }

    fun verify(pin: CharArray, now: LockClockSample): Result {
        val record = when (val r = load()) {
            is SecureResult.Failure -> return Result.Error(r.error)
            is SecureResult.Success -> r.value
        }
        val remaining = PinPolicy.remainingLockoutMs(record.lockout, now)
        if (remaining > 0) return Result.LockedOut(remaining)

        val candidate = when (val v = computeVerifier(pin, record.salt, record.iterations)) {
            is SecureResult.Failure -> return Result.Error(v.error)
            is SecureResult.Success -> v.value
        }
        if (MessageDigest.isEqual(candidate, record.verifier)) {
            // A writable record is required even for a clean unlock: otherwise a full/read-only
            // store would still expose a success oracle while failed guesses cannot be counted.
            when (val written = save(record.copy(failedAttempts = 0, lockout = null))) {
                is SecureResult.Failure -> return Result.Error(written.error)
                is SecureResult.Success -> Unit
            }
            return Result.Success
        }

        val failed = record.failedAttempts + 1
        val duration = PinPolicy.lockoutDurationMs(failed)
        val lockout = if (duration > 0) Lockout(now.wallMs, now.elapsedMs, now.bootCount, duration) else null
        when (val written = save(record.copy(failedAttempts = failed, lockout = lockout))) {
            is SecureResult.Failure -> return Result.Error(written.error)
            is SecureResult.Success -> Unit
        }
        return Result.Wrong(
            attemptsBeforeLockout = (PinPolicy.FREE_ATTEMPTS - failed).coerceAtLeast(0),
            lockoutMs = duration,
        )
    }

    private fun load(): SecureResult<PinRecord> = when (val r = AtomicFiles.read(file)) {
        is SecureResult.Failure -> r
        is SecureResult.Success -> r.value?.let(PinRecord::parse) ?: SecureResult.Failure(SecureStorageError.MALFORMED)
    }

    private fun save(record: PinRecord): SecureResult<Unit> = AtomicFiles.write(file, record.serialize())

    private fun computeVerifier(pin: CharArray, salt: ByteArray, rounds: Int): SecureResult<ByteArray> {
        val spec = PBEKeySpec(pin, salt, rounds, 256)
        val derived = try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
        return try {
            keyedHmac(derived)
        } finally {
            derived.fill(0)
        }
    }

    companion object {
        const val MIN_ITERATIONS = 100_000

        /** Calibrated on the reference device in M01-P02-T03; never below [MIN_ITERATIONS]. */
        const val DEFAULT_ITERATIONS = 120_000
    }
}
