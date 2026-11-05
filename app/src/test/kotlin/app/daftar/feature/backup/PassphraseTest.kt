package app.daftar.feature.backup

import org.junit.Assert.*
import org.junit.Test

class PassphraseTest {
    @Test fun rejectsShortCommonAndRepeatedPassphrases() {
        listOf("short", "1234567890", "password123", "aaaaaaaaaaaaaaaaaaaa", "qwertyuiop").forEach {
            assertFalse(it, acceptablePassphrase(it))
        }
    }
    @Test fun acceptsLongArabicAndUnicodePassphrases() {
        assertTrue(acceptablePassphrase("هذه عبارة طويلة خاصة بالنسخة"))
        assertTrue(acceptablePassphrase("correct horse battery staple"))
    }
    @Test fun reminderRequiresThirtyDaysChangesAndExpiredDismissal() {
        val start = 1_000L
        val due = start + 30 * BACKUP_DAY_MS
        assertFalse(shouldRemindBackup(due - 1, start, true, 0))
        assertTrue(shouldRemindBackup(due, start, true, 0))
        assertFalse(shouldRemindBackup(due, start, false, 0))
        assertFalse(shouldRemindBackup(due, start, true, due + 7 * BACKUP_DAY_MS))
        assertTrue(shouldRemindBackup(due + 7 * BACKUP_DAY_MS, start, true, due + 7 * BACKUP_DAY_MS))
        assertFalse(shouldRemindBackup(due, null, true, 0))
    }
}
