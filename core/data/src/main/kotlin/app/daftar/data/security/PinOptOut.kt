package app.daftar.data.security

import java.io.File

/**
 * Records that the user chose to skip PIN setup (the PIN is optional, decided 2026-10-16). Without
 * it a missing PIN verifier file would be indistinguishable from a first run. Cleared when a PIN
 * is enrolled later. A null [file] keeps the flag in memory only (unit tests).
 */
class PinOptOut(private val file: File? = null) {
    private var inMemory = false

    fun isSkipped(): Boolean {
        val f = file ?: return inMemory
        return f.exists()
    }

    fun skip() {
        val f = file
        if (f == null) inMemory = true else runCatching { f.parentFile?.mkdirs(); f.writeText("1") }
    }

    fun clear() {
        val f = file
        if (f == null) inMemory = false else runCatching { f.delete() }
    }
}
