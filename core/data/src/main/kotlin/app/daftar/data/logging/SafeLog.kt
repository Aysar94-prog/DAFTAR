package app.daftar.data.logging

import android.util.Log

/**
 * The only logging entry point (06 §11). It accepts a fixed event code such as
 * "DB_OPEN_FAILED" — never free-form text — so amounts, names, check numbers, OCR text or paths
 * cannot reach logcat. Exceptions are reduced to their class name; messages are dropped because
 * they may contain values. Release builds additionally strip v/d/i via R8.
 */
object SafeLog {
    private val CODE = Regex("^[A-Z][A-Z0-9_]{2,63}$")
    const val REDACTED = "REDACTED_NON_CODE"

    /** Returns [code] if it is a valid event code, otherwise a fixed placeholder. */
    fun sanitize(code: String): String = if (CODE.matches(code)) code else REDACTED

    fun describe(code: String, error: Throwable? = null): String =
        if (error == null) sanitize(code) else "${sanitize(code)} [${error.javaClass.simpleName}]"

    fun w(tag: String, code: String, error: Throwable? = null) {
        Log.w(sanitizeTag(tag), describe(code, error))
    }

    fun e(tag: String, code: String, error: Throwable? = null) {
        Log.e(sanitizeTag(tag), describe(code, error))
    }

    fun i(tag: String, code: String) {
        Log.i(sanitizeTag(tag), sanitize(code))
    }

    private fun sanitizeTag(tag: String) = tag.filter { it.isLetterOrDigit() }.take(23).ifEmpty { "Daftar" }
}
