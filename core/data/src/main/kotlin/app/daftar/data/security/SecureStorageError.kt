package app.daftar.data.security

/**
 * Error codes for secret handling (03 §8). Codes only: never include key material, plaintext,
 * paths or amounts. KEY_UNAVAILABLE and TAMPERED lead to the recovery screen (SCR-40); nothing is
 * deleted automatically (06 §6.3).
 */
enum class SecureStorageError {
    /** Keystore key missing, invalidated, or Keystore unusable on this device. */
    KEY_UNAVAILABLE,

    /** Authentication tag check failed: the wrapped data was modified or the wrong key was used. */
    TAMPERED,

    /** Data is not in a recognised wrapped-secret format or version. */
    MALFORMED,

    /** Reading or writing the backing file failed. */
    IO_FAILURE,
}

/** Result of a secret operation; failures carry a code, never a message with sensitive data. */
sealed interface SecureResult<out T> {
    data class Success<T>(val value: T) : SecureResult<T>
    data class Failure(val error: SecureStorageError) : SecureResult<Nothing>
}

fun <T> SecureResult<T>.getOrNull(): T? = (this as? SecureResult.Success)?.value
