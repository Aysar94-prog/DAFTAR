package app.daftar.feature.backup

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import java.io.File
import kotlinx.coroutines.*
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder

@org.junit.runner.RunWith(androidx.test.ext.junit.runners.AndroidJUnit4::class)
class PendingExportJournalTest {
    @get:Rule val temp = TemporaryFolder()
    private val scopes = mutableListOf<CoroutineScope>()
    private fun store(file: File) = PreferenceDataStoreFactory.create(
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scopes += it },
        produceFile = { file },
    )
    @After fun cleanup() = runBlocking { scopes.forEach { it.coroutineContext[Job]!!.cancelAndJoin() } }

    @Test fun interruptedExportSurvivesReopeningStoreWithoutActivityState(): Unit = runBlocking {
        val file = File(temp.root, "history.preferences_pb")
        val first = PendingExportJournal(store(file), "old-process")
        first.begin("content://provider/document/partial")
        scopes.last().coroutineContext[Job]!!.cancelAndJoin()
        val reopened = PendingExportJournal(store(file), "new-process")
        val deleted = mutableListOf<String>()
        val result = reopened.recover { deleted += it; true }
        assertEquals(setOf("content://provider/document/partial"), result.attempted)
        assertTrue(result.failed.isEmpty())
        assertEquals(result.attempted.toList(), deleted)
        assertTrue(reopened.recover { error("already recovered") }.attempted.isEmpty())
    }

    @Test fun failedCleanupIsRetriedAndDoesNotReplaceOtherPendingFiles(): Unit = runBlocking {
        val data = store(File(temp.root, "history.preferences_pb"))
        val old = PendingExportJournal(data, "old")
        old.begin("content://provider/a"); old.begin("content://provider/b")
        val current = PendingExportJournal(data, "current")
        current.begin("content://provider/live")
        val first = current.recover { it.endsWith("/b") }
        assertEquals(setOf("content://provider/a"), first.failed)
        val retried = current.recover { true }
        assertEquals(first.failed, retried.attempted)
        assertTrue(current.owns("content://provider/live"))
    }

    @Test fun sameProcessRecoveryCannotDeleteLiveExportAndFinishIsIdempotent(): Unit = runBlocking {
        val data = store(File(temp.root, "history.preferences_pb"))
        val writer = PendingExportJournal(data, "same-process")
        writer.begin("content://provider/live")
        assertTrue(PendingExportJournal(data, "same-process").recover { error("live export") }.attempted.isEmpty())
        writer.complete("content://provider/live") { it[androidx.datastore.preferences.core.longPreferencesKey("last_success_at")] = 42L }
        writer.finish("content://provider/live")
        assertTrue(writer.hasDurableState())
        assertFalse(writer.owns("content://provider/live"))
        assertTrue(PendingExportJournal(data, "restarted").recover { error("finished export") }.attempted.isEmpty())
    }
}
