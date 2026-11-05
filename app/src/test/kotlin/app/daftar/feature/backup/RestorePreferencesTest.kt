package app.daftar.feature.backup

import app.daftar.data.backup.*
import app.daftar.work.ReminderPrefs
import java.time.LocalTime
import org.junit.Assert.*
import org.junit.Test

class RestorePreferencesTest {
    @Test fun exportedPreferencesRoundTripWithoutDevicePermissionState() {
        val prefs=ReminderPrefs(setOf(1,7,14),LocalTime.of(17,35),true,true)
        assertEquals(prefs.copy(rationaleShown=false),restoredReminderPrefs(backupSettings(prefs)))
    }
    @Test fun emptyOffsetsAreValid() {
        val prefs=ReminderPrefs(emptySet(),LocalTime.MIDNIGHT)
        assertEquals(prefs,restoredReminderPrefs(backupSettings(prefs)))
    }
    @Test fun malformedOrUnknownSettingsFailBeforeCommitIntent() {
        val good=backupSettings(ReminderPrefs()) as JsonValue.Obj
        val invalid=listOf(JsonValue.Null,JsonValue.Obj(good.fields-"reminders"),JsonValue.Obj(good.fields+("pin" to JsonValue.Str("secret"))),
            JsonValue.Obj(good.fields+("reminder_time" to JsonValue.Str("25:99"))),
            JsonValue.Obj(good.fields+("reminder_time" to JsonValue.Str("09:00:01"))),
            JsonValue.Obj(good.fields+("reminders" to JsonValue.Arr(listOf(JsonValue.Num(2))))),
            JsonValue.Obj(good.fields+("reminders" to JsonValue.Arr(listOf(JsonValue.Num(1),JsonValue.Num(1))))),
            JsonValue.Obj(good.fields+("hide_amounts" to JsonValue.Str("false"))))
        for(value in invalid) {
            try {restoredReminderPrefs(value);fail("must reject malformed settings")}
            catch(_:RestoreValidationException) { }
        }
    }
}
