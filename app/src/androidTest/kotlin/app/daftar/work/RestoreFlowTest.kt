package app.daftar.work

import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks

import android.accessibilityservice.AccessibilityServiceInfo
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.daftar.MainActivity
import app.daftar.R
import app.daftar.data.ops.NewMovement
import app.daftar.domain.Outcome
import app.daftar.domain.money.Currency
import app.daftar.domain.money.Money
import app.daftar.domain.movement.Classification
import app.daftar.domain.movement.Direction
import dagger.hilt.android.EntryPointAccessors
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RestoreFlowTest {
    @org.junit.Before fun enableFrameworkAccessibilityChecks() { compose.enableAccessibilityChecks() }

    @get:Rule val compose=createAndroidComposeRule<MainActivity>()
    // SAF temporarily owns the foreground; API26 can return before a Compose root is registered.
    private fun waitFor(tag:String)=compose.waitUntil(60_000){compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes(atLeastOneRootRequired=false).isNotEmpty()}
    private fun tap(tag:String){
        waitFor(tag)
        val scroll=hasAnyAncestor(SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsActions.ScrollBy))
        if(compose.onAllNodes(hasTestTag(tag) and scroll).fetchSemanticsNodes().isNotEmpty())compose.onNodeWithTag(tag).performScrollTo()
        compose.onNodeWithTag(tag).performClick()
    }
    private fun find(node:AccessibilityNodeInfo?,predicate:(AccessibilityNodeInfo)->Boolean):AccessibilityNodeInfo? {
        if(node==null)return null
        if(predicate(node))return node
        for(i in 0 until node.childCount) find(node.getChild(i),predicate)?.let{return it}
        return null
    }
    private fun node(predicate:(AccessibilityNodeInfo)->Boolean)=InstrumentationRegistry.getInstrumentation().uiAutomation.windows
        .firstNotNullOfOrNull {find(it.root,predicate)}
    @Test fun authenticatesBackupShowsSummaryAndRequiresTypedReplacementWithoutChangingBook() {
        InstrumentationRegistry.getArguments().getString("cross_restore_stage")?.let { stage ->
            CrossDeviceRestoreProbe(compose).run(stage)
            return
        }
        val pin="482916"
        // Host-only two-stage restart probe. Normal orchestrated/full runs never kill their runner.
        if(InstrumentationRegistry.getArguments().getString("verify_restore_restart")=="true") {
            waitFor("screen_pin_UNLOCK");pin.forEach{compose.onNodeWithTag("key_$it").performClick()};waitFor("screen_HOME")
            val context=compose.activity.applicationContext
            val proof=File(context.cacheDir,"restore-restart-proof").readLines()
            assertNotEquals(proof[0].toInt(),android.os.Process.myPid())
            val keyFile=app.daftar.data.security.SecureDirs(context).dbPassphraseFile()
            val hash=java.security.MessageDigest.getInstance("SHA-256").digest(keyFile.readBytes()).joinToString(""){"%02x".format(it)}
            assertNotEquals(proof[1],hash)
            val graph=EntryPointAccessors.fromApplication(context,ReminderEntryPoint::class.java).ledgerGraph()
            val amounts=runBlocking{graph.ledger.recordedBalances(graph.clock.today())}
            assertEquals(Money(123456,Currency.JOD),amounts[Currency.JOD])
            val entry=EntryPointAccessors.fromApplication(context,ReminderEntryPoint::class.java)
            runBlocking {
                val prefs=entry.reminderSettings().current()
                assertEquals(ReminderPrefs.DEFAULT_OFFSETS,prefs.defaultOffsets)
                assertEquals(app.daftar.domain.reminder.ReminderPlanner.DEFAULT_TIME,prefs.time)
                assertFalse(prefs.hideAmounts)
                assertTrue(entry.reminderCoordinator().reconcile())
                assertTrue(EntryPointAccessors.fromApplication(context,DueCheckEntryPoint::class.java)
                    .dueCheckCoordinator().reconcile())
            }
            val manager=androidx.work.WorkManager.getInstance(context)
            for(name in listOf(ReminderScheduler.WORK_DAILY,DueCheckScheduler.WORK_PERIODIC)) {
                val jobs=manager.getWorkInfosForUniqueWork(name).get(30,java.util.concurrent.TimeUnit.SECONDS)
                assertTrue("periodic worker missing: $name",jobs.any {!it.state.isFinished})
            }
            assertFalse(File(context.noBackupFilesDir,"restore/RESTORE_COMMITTING").exists())
            assertTrue(File(context.noBackupFilesDir,"restore").listFiles().orEmpty().none{it.isDirectory})
            runCatching{android.provider.DocumentsContract.deleteDocument(context.contentResolver,android.net.Uri.parse(proof[2]))}
            File(context.cacheDir,"restore-restart-proof").delete()
            return
        }
        waitFor("screen_intro");compose.onNodeWithText("ابدأ").performClick()
        waitFor("screen_pin_SETUP_ENTER");pin.forEach{compose.onNodeWithTag("key_$it").performClick()}
        waitFor("screen_pin_SETUP_CONFIRM");pin.forEach{compose.onNodeWithTag("key_$it").performClick()}
        waitFor("onboarding_new");tap("onboarding_new")
        waitFor("screen_currency_setup");tap("currency_JOD");tap("setup_finish");waitFor("open_settings")
        val context=compose.activity.applicationContext
        val graph=EntryPointAccessors.fromApplication(context,ReminderEntryPoint::class.java).ledgerGraph()
        runBlocking {assertTrue(graph.ops.recordMovement("UI:${UUID.randomUUID()}",NewMovement(Direction.IN,Classification.INCOME,
            "sys.income.salary",Money(123456,Currency.JOD),graph.clock.today())) is Outcome.Ok)}
        tap("open_settings");tap("settings_export");waitFor("backup_pin")
        compose.onNodeWithTag("backup_pin").performTextInput(pin);tap("backup_authorize");waitFor("backup_passphrase")
        val phrase="correct horse battery staple"
        compose.onNodeWithTag("backup_passphrase").performTextInput(phrase)
        compose.onNodeWithTag("backup_confirmation").performTextInput(phrase);tap("backup_acknowledge");tap("backup_destination")
        val automation=InstrumentationRegistry.getInstrumentation().uiAutomation
        val info=automation.serviceInfo;info.flags=info.flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS;automation.serviceInfo=info
        val filename="daftar-restore-${UUID.randomUUID()}.daftar"
        compose.waitUntil(30_000){node{it.viewIdResourceName?.endsWith("/title")==true && it.isEditable}!=null}
        assertTrue("Picker filename must accept text", node{it.viewIdResourceName?.endsWith("/title")==true && it.isEditable}!!.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,filename)
        }))
        compose.waitUntil(30_000){node{it.viewIdResourceName?.endsWith("/title")==true && it.isEditable}?.text?.toString()==filename}
        compose.waitUntil(30_000){node{it.viewIdResourceName?.endsWith("/button1")==true}?.isEnabled==true}
        node{it.viewIdResourceName?.endsWith("/button1")==true}!!.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        waitFor("backup_size")
        val resolver=context.contentResolver
        val uri=resolver.persistedUriPermissions.map{it.uri}.first {uri->resolver.query(uri,arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),null,null,null)?.use {
            it.moveToFirst() && it.getString(0)==filename
        }==true}
        try {
            tap("backup_back");tap("settings_restore");waitFor("screen_restore");tap("restore_pick")
            compose.waitUntil(30_000){node{it.text?.toString()==filename}!=null}
            val selected=node{it.text?.toString()==filename}!!
            fun picked()=compose.onAllNodes(hasTestTag("restore_phrase")).fetchSemanticsNodes(atLeastOneRootRequired=false).isNotEmpty()
            // API36 DocumentsUI rows answer the accessibility click; API26 rows only handle real touches.
            // Touch is the fallback when the picker is still showing the row after the click had its chance.
            // API36 shows a grid: the filename TextView is not clickable, its item_root card ancestor is.
            var target:AccessibilityNodeInfo?=selected
            while(target!=null && !target.isClickable) target=target.parent
            (target?:selected).performAction(AccessibilityNodeInfo.ACTION_CLICK)
            val settle=android.os.SystemClock.uptimeMillis()+5_000
            while(android.os.SystemClock.uptimeMillis()<settle && !picked() && node{it.text?.toString()==filename}!=null) Thread.sleep(250)
            node{it.text?.toString()==filename}?.takeIf{!picked()}?.let {row->
                val bounds=android.graphics.Rect().also(row::getBoundsInScreen)
                val down=android.os.SystemClock.uptimeMillis()
                for(action in listOf(android.view.MotionEvent.ACTION_DOWN,android.view.MotionEvent.ACTION_UP)) {
                    val event=android.view.MotionEvent.obtain(down,android.os.SystemClock.uptimeMillis(),action,
                        bounds.exactCenterX(),bounds.exactCenterY(),0)
                    // Without a source the event is not a pointer event and API26 DocumentsUI never sees it.
                    event.source=android.view.InputDevice.SOURCE_TOUCHSCREEN
                    try {assertTrue(automation.injectInputEvent(event,true))} finally {event.recycle()}
                }
            }
            try {
                compose.waitUntil(60_000) {
                    node{it.viewIdResourceName?.endsWith("/action_menu_select")==true && it.isEnabled}
                        ?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    compose.onAllNodes(hasTestTag("restore_phrase")).fetchSemanticsNodes(atLeastOneRootRequired=false).isNotEmpty()
                }
            } catch(e:Throwable) {
                // Diagnostic only: record what the system picker shows when it never returns, then fail as before.
                fun dump(n:AccessibilityNodeInfo?,depth:Int) {
                    if(n==null) return
                    android.util.Log.e("PickerDump","${"  ".repeat(depth)}${n.className} id=${n.viewIdResourceName} text=${n.text} desc=${n.contentDescription} click=${n.isClickable} enabled=${n.isEnabled} sel=${n.isSelected} chk=${n.isChecked}")
                    for(i in 0 until n.childCount) dump(n.getChild(i),depth+1)
                }
                automation.windows.forEach {w-> android.util.Log.e("PickerDump","WINDOW ${w.title} type=${w.type} active=${w.isActive}"); dump(w.root,1)}
                throw e
            }
            compose.onNodeWithTag("restore_phrase").performTextInput("wrong restore phrase");tap("restore_inspect")
            compose.waitUntil(60_000){compose.onAllNodes(hasTestTag("restore_message") and hasText(context.getString(R.string.backup_invalid))).fetchSemanticsNodes().isNotEmpty()}
            compose.onNodeWithTag("restore_summary").assertDoesNotExist()
            compose.onNodeWithTag("restore_phrase").performTextInput(phrase);tap("restore_inspect");waitFor("restore_summary")
            compose.onNodeWithTag("restore_summary").assertTextEquals(context.getString(R.string.restore_summary,1L,0L,0L,0L))
            compose.onNodeWithTag("restore_warning").assertExists()
            compose.onNodeWithTag("restore_commit").assertIsNotEnabled()
            compose.onNodeWithTag("restore_confirmation").performTextInput("استبد")
            compose.onNodeWithTag("restore_commit").assertIsNotEnabled()
            compose.onNodeWithTag("restore_confirmation").performTextReplacement("استبدل")
            compose.onNodeWithTag("restore_commit").assertIsEnabled()
            if(InstrumentationRegistry.getArguments().getString("exercise_restore_restart")=="true") {
                // Change local preferences AFTER export: recovery must restore the snapshot values.
                runBlocking {EntryPointAccessors.fromApplication(context,ReminderEntryPoint::class.java)
                    .reminderSettings().restore(ReminderPrefs(setOf(14),java.time.LocalTime.of(19,37),true))}
                val keyFile=app.daftar.data.security.SecureDirs(context).dbPassphraseFile()
                val hash=java.security.MessageDigest.getInstance("SHA-256").digest(keyFile.readBytes()).joinToString(""){"%02x".format(it)}
                File(context.cacheDir,"restore-restart-proof").writeText("${android.os.Process.myPid()}\n$hash\n$uri")
                tap("restore_commit")
                Thread.sleep(15_000)
                fail("host probe must terminate the old process, including this runner")
            }
            // The real process handoff is tested externally: clicking commit kills this runner.
            tap("restore_back");waitFor("settings_restore")
            compose.waitUntil(30_000){File(context.noBackupFilesDir,"restore").listFiles().orEmpty().none{it.isDirectory}}
            val count=graph.db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM money_movement").use{it.moveToFirst();it.getLong(0)}
            assertEquals(1L,count)
            assertFalse(File(context.noBackupFilesDir,"restore/RESTORE_COMMITTING").exists())
        }finally {android.provider.DocumentsContract.deleteDocument(resolver,uri)}
    }
}
