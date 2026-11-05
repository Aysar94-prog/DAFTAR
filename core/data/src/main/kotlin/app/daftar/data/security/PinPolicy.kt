package app.daftar.data.security

/**
 * PIN rules (06 §3, FR-SEC-01/11). Pure Kotlin: no Android, no clock access — callers pass a
 * [LockClockSample] so tests can simulate reboots and clock changes.
 */
object PinPolicy {
    const val LENGTH = 6
    const val FREE_ATTEMPTS = 5

    /** Escalating delays after the 5th, 6th, 7th, 8th and 9th+ consecutive wrong PIN. */
    private val LOCKOUT_STEPS_MS = longArrayOf(30_000, 60_000, 300_000, 900_000, 3_600_000)

    private val COMMON = setOf("123123", "112233", "121212", "111222", "123321", "010101", "000123", "102030")

    enum class Weakness { WRONG_LENGTH, NOT_DIGITS, ALL_SAME, SEQUENCE, COMMON }

    /** Returns why [pin] is not acceptable, or null if it may be used. */
    fun weakness(pin: String): Weakness? {
        if (pin.length != LENGTH) return Weakness.WRONG_LENGTH
        if (!pin.all { it in '0'..'9' }) return Weakness.NOT_DIGITS
        if (pin.all { it == pin[0] }) return Weakness.ALL_SAME
        val steps = pin.zipWithNext { a, b -> b - a }.toSet()
        if (steps == setOf(1) || steps == setOf(-1)) return Weakness.SEQUENCE
        if (pin in COMMON) return Weakness.COMMON
        return null
    }

    /** Lockout duration that starts after the [failedAttempts]-th consecutive failure, or 0. */
    fun lockoutDurationMs(failedAttempts: Int): Long {
        if (failedAttempts < FREE_ATTEMPTS) return 0
        val index = (failedAttempts - FREE_ATTEMPTS).coerceAtMost(LOCKOUT_STEPS_MS.lastIndex)
        return LOCKOUT_STEPS_MS[index]
    }

    /**
     * Remaining lockout. Within the same boot the monotonic clock is authoritative, so changing the
     * wall clock in either direction has no effect. After a reboot (or if the boot count is
     * unknown) only the wall clock is available, capped at the original duration (documented limit).
     */
    fun remainingLockoutMs(lockout: Lockout?, now: LockClockSample): Long {
        if (lockout == null || lockout.durationMs <= 0) return 0
        val sameBoot = now.bootCount >= 0 && now.bootCount == lockout.startBootCount
        val remaining = if (sameBoot) {
            lockout.startElapsedMs + lockout.durationMs - now.elapsedMs
        } else {
            lockout.startWallMs + lockout.durationMs - now.wallMs
        }
        return remaining.coerceIn(0, lockout.durationMs)
    }
}

/** Snapshot of the clocks needed for lockout decisions. bootCount < 0 means unknown. */
data class LockClockSample(val wallMs: Long, val elapsedMs: Long, val bootCount: Int)

data class Lockout(val startWallMs: Long, val startElapsedMs: Long, val startBootCount: Int, val durationMs: Long)

/** Source of [LockClockSample]s; injected so lock logic never reads system clocks directly. */
fun interface LockClock {
    fun sample(): LockClockSample
}
