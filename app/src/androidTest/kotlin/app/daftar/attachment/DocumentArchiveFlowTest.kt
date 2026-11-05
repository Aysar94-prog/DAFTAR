package app.daftar.attachment

import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.daftar.MainActivity
import app.daftar.data.attachment.*
import app.daftar.data.ops.*
import app.daftar.domain.Outcome
import app.daftar.domain.money.*
import app.daftar.domain.movement.*
import app.daftar.work.ReminderEntryPoint
import dagger.hilt.android.EntryPointAccessors
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DocumentArchiveFlowTest {
    @org.junit.Before fun enableFrameworkAccessibilityChecks() { compose.enableAccessibilityChecks() }

    @get:Rule val compose=createAndroidComposeRule<MainActivity>()
    private val context:Context=ApplicationProvider.getApplicationContext()
    private fun waitFor(tag:String)=compose.waitUntil(30_000){compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()}
    private fun tap(tag:String){compose.onNodeWithTag(tag).performScrollTo().performClick()}
    private fun pin()="482916".forEach {compose.onNodeWithTag("key_$it").performClick()}
    @Test fun archiveEditsLinksFiltersAndDeletesWithoutRemovingMovement() {
        waitFor("screen_intro");compose.onNode(hasText("ابدأ")).performClick()
        waitFor("screen_pin_SETUP_ENTER");pin();waitFor("screen_pin_SETUP_CONFIRM");pin()
        app.daftar.test.chooseNewBook(compose,compose::waitUntil); waitFor("screen_currency_setup");compose.onNodeWithTag("currency_JOD").performClick();compose.onNodeWithTag("setup_finish").performClick();waitFor("screen_HOME")
        val graph=EntryPointAccessors.fromApplication(context,ReminderEntryPoint::class.java).ledgerGraph()
        val ids=runBlocking {
            val bytes=ByteArrayOutputStream().also {out->Bitmap.createBitmap(120,80,Bitmap.Config.ARGB_8888).apply {eraseColor(Color.BLUE)}.compress(Bitmap.CompressFormat.JPEG,90,out)}.toByteArray()
            val service=graph.attachments()!!
            val staged=(service.stage({ByteArrayInputStream(bytes)},null,"image/jpeg","IMAGE",ImportSource.PHOTO_PICKER) as ImportOutcome.Staged).staged
            val id=service.commit(staged.jobId,"archive receipt")!!
            val m=(graph.ops.recordMovement("UI:${UUID.randomUUID()}",NewMovement(Direction.OUT,Classification.EXPENSE,"sys.expense.food",Money(1000,Currency.JOD),graph.clock.today())) as Outcome.Ok).value.value
            id to m
        }
        compose.onNodeWithTag("tab_DOCUMENTS").performClick();waitFor("document_${ids.first}")
        compose.onNodeWithTag("document_${ids.first}").performClick();waitFor("document_image")
        tap("document_edit");tap("document_title");compose.onNodeWithTag("document_title").performTextReplacement("edited receipt")
        tap("document_save");waitFor("document_message")
        tap("document_target_search");compose.onNodeWithTag("document_target_search").performTextInput(ids.second)
        tap("document_attach_MOVEMENT_${ids.second}")
        compose.waitUntil(30_000){runBlocking {graph.db.documentDao().referenceCount(ids.first)==1}}
        tap("document_link_MOVEMENT_${ids.second}");waitFor("record_document_${ids.first}")
        tap("record_document_${ids.first}");waitFor("screen_document_detail")
        tap("document_detail_back");waitFor("screen_movement_detail")
        tap("movement_detail_back")
        waitFor("document_detail_back");tap("document_detail_back");waitFor("document_search")
        compose.onNodeWithTag("document_search").performTextInput("edited receipt");waitFor("document_${ids.first}")
        compose.onNodeWithTag("document_unlinked").performClick()
        compose.waitUntil(30_000){compose.onAllNodes(hasTestTag("document_${ids.first}")).fetchSemanticsNodes().isEmpty()}
        compose.onNodeWithTag("document_unlinked").performClick();waitFor("document_${ids.first}")
        compose.onNodeWithTag("document_${ids.first}").performClick();waitFor("document_delete")
        tap("document_delete");compose.onNodeWithTag("document_delete_confirm").performClick()
        waitFor("screen_DOCUMENTS")
        assertNotNull(runBlocking {graph.db.documentDao().find(ids.first)!!.deletedAt})
        assertFalse(runBlocking {graph.db.movementDao().find(ids.second)!!.reversed})
        assertTrue(runBlocking {graph.db.documentDao().links(ids.first)}.isEmpty())
    }
}
