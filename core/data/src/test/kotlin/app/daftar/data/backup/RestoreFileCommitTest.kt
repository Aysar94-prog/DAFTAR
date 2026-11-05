package app.daftar.data.backup

import java.io.File
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RestoreFileCommitTest {
    @get:Rule val temp = TemporaryFolder()
    private data class Fixture(val staging: File, val candidate: File, val targets: RestoreFileCommit.Targets)
    private fun fixture(oldExists: Boolean = true): Fixture {
        val base = temp.newFolder()
        val staging = File(base,"restore").also { it.mkdir() }
        val candidate = File(staging,UUID.randomUUID().toString()).also { it.mkdir() }
        File(candidate,"restored.db").writeText("NEW_DATABASE")
        File(candidate,"db_passphrase.wrapped").writeText("NEW_DB_KEY")
        File(candidate,"attachments/store").mkdirs()
        File(candidate,"attachments/store/document").writeText("NEW_ATTACHMENT")
        File(candidate,"attachments_keyset.wrapped").writeText("NEW_ATTACHMENT_KEY")
        val live = File(base,"live").also { it.mkdir() }
        val targets = RestoreFileCommit.Targets(File(live,"db"),File(live,"key"),File(live,"attachments"),File(live,"attachment-key"))
        if(oldExists) {
            targets.database.writeText("OLD_DATABASE")
            targets.databaseKey.writeText("OLD_DB_KEY")
            targets.attachments.mkdirs()
            File(targets.attachments,"document").writeText("OLD_ATTACHMENT")
            targets.attachmentKey.writeText("OLD_ATTACHMENT_KEY")
            for(suffix in listOf("-wal","-shm","-journal")) File(targets.database.path+suffix).writeText("OLD_SIDECAR")
        }
        return Fixture(staging,candidate,targets)
    }
    private fun commit(f:Fixture,owner:String="first",fault:(String)->Unit={}) =
        RestoreFileCommit(f.staging,f.targets,owner,{},fault)
    private val settings = JsonValue.obj("reminder" to JsonValue.Bool(true))
    private fun assertNew(f:Fixture) {
        assertEquals("NEW_DATABASE",f.targets.database.readText())
        assertEquals("NEW_DB_KEY",f.targets.databaseKey.readText())
        assertEquals("NEW_ATTACHMENT",File(f.targets.attachments,"store/document").readText())
        assertEquals("NEW_ATTACHMENT_KEY",f.targets.attachmentKey.readText())
        for(suffix in listOf("-wal","-shm","-journal")) assertFalse(File(f.targets.database.path+suffix).exists())
    }

    @Test fun requestOnlyMarksAndRecoveryRefusesCurrentProcess() {
        val f=fixture()
        val c=commit(f)
        c.requestCandidate(f.candidate,settings)
        assertEquals("OLD_DATABASE",f.targets.database.readText())
        assertTrue(c.pending)
        try {c.recover {fail("settings must not apply")}; fail("same process")}
        catch(_:RestoreRestartRequiredException) { }
        assertEquals("OLD_DATABASE",f.targets.database.readText())
    }

    @Test fun recoveryResumesAfterEveryDurableBoundaryWithAllOrNoPreviousTargets() {
        class Crash:RuntimeException()
        val points=listOf("restore.commit.marked","restore.commit.sidecar-wal","restore.commit.sidecar-shm","restore.commit.sidecar-journal")+
            listOf("database","databaseKey","attachments","attachmentKey").flatMap { listOf("restore.commit.$it.old_moved","restore.commit.$it.new_moved") }+
            listOf("restore.commit.files_applied","restore.commit.settings_applied","restore.commit.completion_written","restore.commit.marker_removed")
        for(old in listOf(true,false)) for(point in points) {
            val f=fixture(old)
            var hit=false
            val fault:(String)->Unit={if(it==point){hit=true;throw Crash()}}
            try {
                commit(f,"first",fault).requestCandidate(f.candidate,settings)
                commit(f,"second",fault).recover { assertEquals(settings,it) }
                fail("unreached fault $point")
            }catch(_:Crash) { }
            assertTrue(point,hit)
            val resumed=commit(f,"third")
            var applied=0
            resumed.recover {assertEquals(settings,it);applied++}
            resumed.discardUnmarkedCandidates()
            assertFalse(point,resumed.pending)
            assertTrue(point,resumed.completed)
            assertNew(f)
            assertFalse(f.candidate.exists())
            assertFalse(resumed.recover { fail("already complete") })
            if(point!="restore.commit.marker_removed") assertEquals(1,applied)
            resumed.acknowledgeCompletion()
            assertFalse(resumed.completed)
        }
    }

    @Test fun settingsFailureRetainsJournalAndRetriesIdenticallyBeforeCompletion() {
        val f=fixture()
        commit(f).requestCandidate(f.candidate,settings)
        val c=commit(f,"second")
        try {c.recover {throw IllegalStateException("settings unavailable")};fail("failure")}
        catch(_:IllegalStateException) { }
        assertTrue(c.pending)
        assertFalse(c.completed)
        assertNew(f)
        assertTrue(commit(f,"third").recover {assertEquals(settings,it)})
        assertFalse(c.pending)
    }

    @Test fun beforeMarkerFaultLeavesOriginalsAndUnmarkedStartupCleanupIsBounded() {
        val f=fixture()
        try {commit(f,fault={if(it=="restore.commit.before_marker")throw IllegalStateException()}).requestCandidate(f.candidate,settings);fail()}
        catch(_:IllegalStateException) { }
        val unrelated=File(f.staging,"keep.txt").also {it.writeText("KEEP")}
        commit(f,"second").discardUnmarkedCandidates()
        assertFalse(f.candidate.exists())
        assertEquals("KEEP",unrelated.readText())
        assertEquals("OLD_DATABASE",f.targets.database.readText())
    }

    @Test fun malformedTraversalAndMissingSlotNeverAuthorizePartialRecovery() {
        val f=fixture()
        File(f.candidate,"db_passphrase.wrapped").delete()
        try {commit(f).requestCandidate(f.candidate,settings);fail("missing key")}
        catch(_:IllegalStateException) { }
        assertFalse(commit(f).pending)
        File(f.staging,"RESTORE_COMMITTING").writeText(JsonValue.obj("version" to JsonValue.Num(1),
            "candidate" to JsonValue.Str("../outside"),"owner" to JsonValue.Str("other")).toJson())
        try {commit(f).recover {fail()};fail("traversal")}
        catch(_:IllegalArgumentException) { }
        assertEquals("OLD_DATABASE",f.targets.database.readText())
        assertTrue(commit(f).pending)
    }
}
