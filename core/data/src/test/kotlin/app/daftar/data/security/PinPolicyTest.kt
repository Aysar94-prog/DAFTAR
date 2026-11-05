package app.daftar.data.security

import app.daftar.data.security.PinPolicy.Weakness
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PinPolicyTest {

    @Test
    fun weakPinsAreRejected() {
        assertEquals(Weakness.WRONG_LENGTH, PinPolicy.weakness("12345"))
        assertEquals(Weakness.NOT_DIGITS, PinPolicy.weakness("12a456"))
        assertEquals(Weakness.ALL_SAME, PinPolicy.weakness("000000"))
        assertEquals(Weakness.SEQUENCE, PinPolicy.weakness("123456"))
        assertEquals(Weakness.SEQUENCE, PinPolicy.weakness("987654"))
        assertEquals(Weakness.COMMON, PinPolicy.weakness("112233"))
        assertNull(PinPolicy.weakness("482916"))
    }

    @Test
    fun lockoutSchedule() {
        assertEquals(0, PinPolicy.lockoutDurationMs(4))
        assertEquals(30_000, PinPolicy.lockoutDurationMs(5))
        assertEquals(60_000, PinPolicy.lockoutDurationMs(6))
        assertEquals(300_000, PinPolicy.lockoutDurationMs(7))
        assertEquals(900_000, PinPolicy.lockoutDurationMs(8))
        assertEquals(3_600_000, PinPolicy.lockoutDurationMs(9))
        assertEquals(3_600_000, PinPolicy.lockoutDurationMs(50))
    }

    private val lockout = Lockout(startWallMs = 1_000_000, startElapsedMs = 10_000, startBootCount = 2, durationMs = 60_000)

    @Test
    fun movingTheWallClockForwardDoesNotShortenTheWaitInTheSameBoot() {
        val now = LockClockSample(wallMs = 1_000_000 + 10 * 3_600_000, elapsedMs = 20_000, bootCount = 2)
        assertEquals(50_000, PinPolicy.remainingLockoutMs(lockout, now))
    }

    @Test
    fun movingTheWallClockBackwardsDoesNotExtendTheWaitInTheSameBoot() {
        val now = LockClockSample(wallMs = 0, elapsedMs = 69_000, bootCount = 2)
        assertEquals(1_000, PinPolicy.remainingLockoutMs(lockout, now))
    }

    @Test
    fun afterRebootWallClockIsUsedAndCappedAtDuration() {
        assertEquals(40_000, PinPolicy.remainingLockoutMs(lockout, LockClockSample(1_020_000, 500, bootCount = 3)))
        assertEquals(60_000, PinPolicy.remainingLockoutMs(lockout, LockClockSample(0, 500, bootCount = 3)))
        assertEquals(0, PinPolicy.remainingLockoutMs(lockout, LockClockSample(2_000_000, 500, bootCount = 3)))
    }

    @Test
    fun noLockoutMeansZero() {
        assertEquals(0, PinPolicy.remainingLockoutMs(null, LockClockSample(0, 0, 0)))
    }
}
