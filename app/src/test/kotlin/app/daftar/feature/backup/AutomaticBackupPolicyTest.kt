package app.daftar.feature.backup

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.util.Base64
import org.junit.Assert.*
import org.junit.Test

class AutomaticBackupPolicyTest {
    @Test fun keepsThreeDailyAndFourDistinctWeeklyBackupsAcrossYearBoundary() {
        val today = LocalDate.of(2026, 1, 6)
        var files = emptyList<SavedBackup>()
        // Apply pruning after every export, as on a real device.
        for (age in 60 downTo 0) {
            val day = today.minusDays(age.toLong())
            val file = sample(day, day.toString())
            files = listOf(file) + files
            val retained = retainedBackups(files)
            files = files.filter { it.name in retained }
        }
        assertEquals(7, files.size)
        assertEquals(listOf(today, today.minusDays(1), today.minusDays(2)), files.take(3).map { it.day })
        val week = java.time.temporal.WeekFields.ISO
        assertEquals(4, files.drop(3).map { it.day.get(week.weekBasedYear()) to it.day.get(week.weekOfWeekBasedYear()) }.distinct().size)
    }

    @Test fun aVerifiedReplacementTakesTheSameDaySlot() {
        val day = LocalDate.of(2026, 11, 19)
        val prior = sample(day, "prior")
        val replacement = sample(day, "replacement")
        assertEquals(setOf("replacement"), retainedBackups(listOf(replacement, prior)))
    }

    @Test fun rejectsSmtpCommandAndHeaderInjectionInAddresses() {
        assertTrue(validBackupMailbox("backups+daftar@example.com"))
        assertFalse(validBackupMailbox("backups@example.com\r\nBcc: second@example.com"))
        assertFalse(validBackupMailbox("one@example.com,other@example.com"))
        assertFalse(validBackupMailbox("<one@example.com>"))
    }

    @Test fun smtpSubmitsOnlyTheEncryptedAttachmentAndWaitsForServerAcceptance() {
        val payload = ByteArray(150) { it.toByte() }
        val file = sample(LocalDate.of(2026, 11, 19), "fixture.daftar").copy(bytes = payload.size.toLong())
        val address = BackupMailAddress("sender@example.com", "recipient@example.com")
        val replies = listOf("220 ready", "250-test", "250 AUTH PLAIN", "235 authenticated", "250 sender",
            "250 recipient", "354 data", "250 accepted").joinToString("\r\n", postfix = "\r\n")
        val outbound = ByteArrayOutputStream()
        BackupEmail().submit(ByteArrayInputStream(replies.toByteArray()), outbound, address,
            "syntheticSecret1".toCharArray(), file, { payload.inputStream() }, {})
        val message = outbound.toString(Charsets.US_ASCII.name())
        assertTrue(message.contains("RCPT TO:<recipient@example.com>\r\n"))
        assertTrue(message.contains("filename=\"fixture.daftar\""))
        val encoded = message.substringAfter("Content-Transfer-Encoding: base64\r\n\r\n").substringBefore("--daftar-fixture--")
        assertArrayEquals(payload, Base64.getMimeDecoder().decode(encoded))
        assertTrue(message.endsWith("\r\n.\r\n"))
        assertFalse(message.contains("syntheticSecret1"))

        val rejected = replies.replace("250 accepted", "552 attachment rejected")
        try {
            BackupEmail().submit(ByteArrayInputStream(rejected.toByteArray()), ByteArrayOutputStream(), address,
                "syntheticSecret1".toCharArray(), file, { payload.inputStream() }, {})
            fail("A rejected attachment must not be marked sent")
        } catch (error: BackupEmail.Rejected) {
            assertEquals(552, error.code)
        }
    }

    private fun sample(day: LocalDate, name: String) = SavedBackup(name, "content://test/$name", day, "enabled", 10, "test")
}
