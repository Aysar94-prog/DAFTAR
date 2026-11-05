package app.daftar.work
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.*
import androidx.work.testing.WorkManagerTestInitHelper
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
@RunWith(AndroidJUnit4::class) @Config(sdk=[36])
class DueCheckSchedulerTest {
    @Test fun dailyIsKeptNextIsReplacedAndClockChangesCoalesce() {
        val context: Context = ApplicationProvider.getApplicationContext()
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        val manager = WorkManager.getInstance(context); val scheduler = DueCheckScheduler { manager }
        val now = Instant.parse("2026-10-14T10:00:00Z")
        scheduler.ensurePeriodic(); scheduler.ensurePeriodic()
        assertEquals(1, manager.getWorkInfosForUniqueWork(DueCheckScheduler.WORK_PERIODIC).get().size)
        scheduler.scheduleNext(now.plusSeconds(3600),now); scheduler.scheduleNext(now.plusSeconds(7200),now)
        assertEquals(1, manager.getWorkInfosForUniqueWork(DueCheckScheduler.WORK_NEXT).get().count { it.state==WorkInfo.State.ENQUEUED })
        scheduler.scheduleNext(null,now)
        assertTrue(manager.getWorkInfosForUniqueWork(DueCheckScheduler.WORK_NEXT).get().all { it.state==WorkInfo.State.CANCELLED })
    }
}
