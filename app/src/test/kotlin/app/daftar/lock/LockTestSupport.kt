package app.daftar.lock

import app.daftar.data.security.LockClock
import app.daftar.data.security.LockClockSample
import app.daftar.data.security.PinVerifier
import app.daftar.data.security.SecureResult
import java.io.File
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** Mutable clock for lock tests. */
class TestLockClock(var wallMs: Long = 1_000_000, var elapsedMs: Long = 10_000, var bootCount: Int = 1) : LockClock {
    override fun sample() = LockClockSample(wallMs, elapsedMs, bootCount)
    fun advance(ms: Long) {
        wallMs += ms
        elapsedMs += ms
    }
}

/** PinVerifier with a software HMAC (the Keystore key is covered by instrumented tests). */
fun testVerifier(file: File): PinVerifier = PinVerifier(
    file = file,
    keyedHmac = { data ->
        SecureResult.Success(Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(ByteArray(32) { 5 }, "HmacSHA256")) }.doFinal(data))
    },
    iterations = PinVerifier.MIN_ITERATIONS,
)
