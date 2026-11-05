package app.daftar.data.logging

import org.junit.Assert.assertEquals
import org.junit.Test

class SafeLogTest {

    @Test
    fun eventCodesPassThrough() {
        assertEquals("DB_OPEN_FAILED", SafeLog.sanitize("DB_OPEN_FAILED"))
        assertEquals("KEY_UNAVAILABLE_2", SafeLog.sanitize("KEY_UNAVAILABLE_2"))
    }

    @Test
    fun freeFormTextIsRedacted() {
        listOf(
            "paid 1250.500 JOD to Abu Sami",
            "check 004512",
            "/data/user/0/app.daftar/files/attachments/store/abc",
            "db_open_failed",
            "دفعة 300",
            "",
        ).forEach { assertEquals(it, SafeLog.REDACTED, SafeLog.sanitize(it)) }
    }

    @Test
    fun exceptionMessagesAreDroppedKeepingOnlyTheClassName() {
        val error = IllegalStateException("amount=999 for Abu Sami")
        assertEquals("SETTLE_FAILED [IllegalStateException]", SafeLog.describe("SETTLE_FAILED", error))
    }
}
