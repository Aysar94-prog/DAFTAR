package app.daftar.work

import android.accessibilityservice.AccessibilityServiceInfo
import android.graphics.*
import android.net.Uri
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.platform.app.InstrumentationRegistry
import app.daftar.MainActivity
import app.daftar.data.attachment.*
import app.daftar.data.backup.*
import app.daftar.data.ops.*
import app.daftar.domain.Outcome
import app.daftar.domain.check.*
import app.daftar.domain.debt.OriginationType
import app.daftar.domain.metrics.Period
import app.daftar.domain.money.*
import app.daftar.domain.movement.*
import app.daftar.domain.obligation.ObligationType
import dagger.hilt.android.EntryPointAccessors
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*

/** Host-only stages of the existing RestoreFlowTest. Normal FULL runs keep their original path.
 * Commit intentionally kills instrumentation; a separate fresh runner must verify the result.
 */
internal class CrossDeviceRestoreProbe(
    private val compose: AndroidComposeTestRule<ActivityScenarioRule<MainActivity>, MainActivity>,
) {
    private val context get() = compose.activity.applicationContext
    private val graph get() = EntryPointAccessors.fromApplication(context, ReminderEntryPoint::class.java).ledgerGraph()
    private val exchange get() = requireNotNull(context.getExternalFilesDir(null))
    private val phrase = "correct horse battery staple"
    private val automation get() = InstrumentationRegistry.getInstrumentation().uiAutomation
    private fun file(name: String) = File(exchange, name)
    private fun key() = "UI:${UUID.randomUUID()}"
    private fun waitFor(tag: String) = compose.waitUntil(90_000) {
        compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes(atLeastOneRootRequired=false).isNotEmpty()
    }
    private fun tap(tag: String) {
        waitFor(tag)
        val scroll = hasAnyAncestor(SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsActions.ScrollBy))
        if (compose.onAllNodes(hasTestTag(tag) and scroll).fetchSemanticsNodes().isNotEmpty())
            compose.onNodeWithTag(tag).performScrollTo()
        compose.onNodeWithTag(tag).performClick()
    }
    fun run(stage: String) {
        automation.serviceInfo = automation.serviceInfo.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        }
        when(stage) {
            "capture" -> { enroll("482916"); runBlocking { seed() }; capture("482916") }
            "activate" -> { enroll("739284"); activate() }
            "verify" -> { unlock(); verify() }
            "reexport" -> { unlock(); capture("739284") }
            else -> error("Unknown host cross-restore stage")
        }
    }
    private fun enroll(pin: String) {
        waitFor("screen_intro"); compose.onNodeWithText("ابدأ").performClick()
        waitFor("screen_pin_SETUP_ENTER"); pin.forEach { tap("key_$it") }
        waitFor("screen_pin_SETUP_CONFIRM"); pin.forEach { tap("key_$it") }
        tap("onboarding_new"); tap("currency_JOD"); tap("setup_finish"); waitFor("screen_HOME")
    }
    private fun unlock() {
        waitFor("screen_pin_UNLOCK"); "739284".forEach { tap("key_$it") }; waitFor("screen_HOME")
    }
    private fun <T> Outcome<OpResult<T>, OpError>.ok(): T {
        assertTrue(toString(), this is Outcome.Ok)
        return (this as Outcome.Ok).value.value
    }
    private fun image(index: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(1400,620,Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap).also { it.drawColor(Color.WHITE) }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {color=Color.BLACK;textSize=46f}
        canvas.drawText("FICTIONAL TEST CHEQUE $index",55f,80f,paint)
        canvas.drawText("Date: 23/11/2026",55f,180f,paint)
        canvas.drawText("Amount: USD 100.25",55f,310f,paint)
        canvas.drawText("Pay: TEST RECIPIENT",55f,410f,paint)
        canvas.drawText("Cheque No: 0001000",55f,530f,paint)
        return java.io.ByteArrayOutputStream().also {
            bitmap.compress(Bitmap.CompressFormat.JPEG,90,it);bitmap.recycle()
        }.toByteArray()
    }
    private fun pdf(): ByteArray {
        val document = android.graphics.pdf.PdfDocument()
        val page = document.startPage(android.graphics.pdf.PdfDocument.PageInfo.Builder(300,400,1).create())
        page.canvas.drawText("FICTIONAL RESTORED PDF",20f,70f,Paint().apply {textSize=14f})
        document.finishPage(page)
        return java.io.ByteArrayOutputStream().also {document.writeTo(it);document.close()}.toByteArray()
    }
    private suspend fun seed() {
        val ops = graph.ops; val today=graph.clock.today()
        ops.enableCurrency(Currency.USD,false)
        val movement=ops.recordMovement(key(),NewMovement(Direction.IN,Classification.INCOME,
            "sys.income.salary",Money(123456,Currency.JOD),today)).ok()
        ops.recordMovement(key(),NewMovement(Direction.IN,Classification.INCOME,
            "sys.income.salary",Money(5000,Currency.USD),today)).ok()
        ops.setOpeningBalance(key(),Money(-123,Currency.USD),today).ok()
        val debt=ops.createDebt(key(),NewDebt(OriginationType.CASH_BORROWED,"Synthetic lender",Money(10000,Currency.JOD),today)).ok()
        val fields=CheckFields(number="cross-active",amount=Money(6000,Currency.JOD),dueDate=today.plusDays(40),
            purpose=CheckPurpose.LOAN_PRINCIPAL_REPAYMENT,classification=Classification.PRINCIPAL_OUT)
        val active=ops.createCheckDraft(key(),fields).ok();ops.activateCheck(key(),active,1,fields).ok()
        ops.linkDebtCheck(key(),debt,active,CheckLinkType.COVERS,Money(6000,Currency.JOD)).ok()
        ops.settleDebt(key(),debt,1,Money(8000,Currency.JOD),today).ok()
        val purchase=ops.createDebt(key(),NewDebt(OriginationType.CREDIT_PURCHASE,"Synthetic supplier",Money(9000,Currency.JOD),today,
            categoryId="sys.expense.food")).ok();ops.settleDebt(key(),purchase,1,Money(3000,Currency.JOD),today).ok()
        val sale=ops.createDebt(key(),NewDebt(OriginationType.CREDIT_SALE,"Synthetic customer",Money(7000,Currency.USD),today,
            categoryId="sys.income.salary")).ok();ops.settleDebt(key(),sale,1,Money(2000,Currency.USD),today).ok()
        val old=ops.createDebt(key(),NewDebt(OriginationType.CASH_LENT,"Synthetic closed",Money(3000,Currency.JOD),today,preExisting=true)).ok()
        ops.closeDebtManually(key(),old,1,"Synthetic historical close").ok()
        val reversed=ops.recordMovement(key(),NewMovement(Direction.OUT,Classification.OTHER_OUTFLOW,null,Money(500,Currency.USD),today)).ok()
        ops.reverseMovement(key(),reversed,1).ok()
        val obligation=ops.createObligation(key(),NewObligation(ObligationType.BILL,"Synthetic bill",Money(2000,Currency.JOD),
            "sys.expense.food",today.plusDays(40))).ok()
        ops.payObligation(obligation,0,1,Money(1500,Currency.JOD),today).ok()
        val service=requireNotNull(graph.attachments())
        var check="";var pdfId=""
        repeat(200) { index ->
            val bytes=if(index==199)pdf()else image(index)
            val staged=service.stage({bytes.inputStream()},bytes.size.toLong(),
                if(index==199)"application/pdf"else "image/jpeg",if(index==0)"CHECK"else "GENERAL",
                ImportSource.DOCUMENT_PICKER) as ImportOutcome.Staged
            val id=requireNotNull(service.commit(staged.staged.jobId,if(index==199)"CrossDevice PDF"else "CrossDevice image $index",
                if(index==0)"CHECK"else "GENERAL"))
            ops.attachDocument(key(),movement,id).ok()
            if(index==0)check=ops.createCheckDraft(key(),imageDocumentId=id,draftCurrency=Currency.USD).ok()
            if(index==199)pdfId=id
        }
        // Host sidecar locates the same synthetic draft/PDF after activation and re-export.
        val review=requireNotNull(graph.checkOcr()?.run(check,Currency.USD))
        assertTrue(review.suggestions.any {it.field=="AMOUNT" && it.suggestedValue=="100.25"});review.bitmap.recycle()
        file("identity.json").writeText(JSONObject().put("checkId",check).put("pdfId",pdfId).toString())
    }
    private fun walk(n: AccessibilityNodeInfo?, predicate: (AccessibilityNodeInfo)->Boolean): AccessibilityNodeInfo? {
        if(n==null)return null
        if(predicate(n))return n
        for(i in 0 until n.childCount)walk(n.getChild(i),predicate)?.let{return it}
        return null
    }
    private fun node(predicate:(AccessibilityNodeInfo)->Boolean)=automation.windows.firstNotNullOfOrNull {walk(it.root,predicate)}
    private fun exportUi(pin:String):Uri {
        val previousUris=context.contentResolver.persistedUriPermissions.map{it.uri}.toSet()
        tap("open_settings");tap("settings_export");waitFor("backup_pin")
        compose.onNodeWithTag("backup_pin").performTextInput(pin);tap("backup_authorize")
        waitFor("backup_passphrase");compose.onNodeWithTag("backup_passphrase").performTextInput(phrase)
        compose.onNodeWithTag("backup_confirmation").performTextInput(phrase)
        tap("backup_acknowledge");tap("backup_destination")
        val name="daftar-cross-${UUID.randomUUID()}.daftar"
        compose.waitUntil(45_000){node {it.viewIdResourceName?.endsWith("/title")==true}!=null}
        node {it.viewIdResourceName?.endsWith("/title")==true}!!.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,
            Bundle().apply {putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,name)})
        compose.waitUntil(45_000){node {it.viewIdResourceName?.endsWith("/button1")==true}?.isEnabled==true}
        node {it.viewIdResourceName?.endsWith("/button1")==true}!!.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        waitFor("backup_size")
        val candidates=context.contentResolver.persistedUriPermissions.map{it.uri}.associateWith {uri->
            context.contentResolver.query(uri,arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),null,null,null)?.use {
                if(it.moveToFirst())it.getString(0)else null
            }
        }
        file("export-provider.json").writeText(JSONObject().put("requestedName",name)
            .put("documents",JSONObject(candidates.mapKeys{it.key.toString()})).toString(2))
        return candidates.entries.singleOrNull{it.value==name}?.key
            ?: candidates.keys.filter{it !in previousUris}.single()
    }
    private fun financials():String=runBlocking {
        val period=Period(graph.clock.today().minusYears(10),graph.clock.today().plusYears(10))
        graph.ledger.totals(period).entries.sortedBy{it.key.code}.joinToString()+"|"+
            graph.ledger.recordedBalances(graph.clock.today()).entries.sortedBy{it.key.code}.joinToString()
    }
    private fun digest(rows:List<String>):String=MessageDigest.getInstance("SHA-256")
        .digest(rows.sorted().joinToString("\n").toByteArray()).joinToString(""){"%02x".format(it.toInt() and 255)}
    private fun capture(pin:String) {
        val uri=exportUi(pin)
        try {
            context.contentResolver.openInputStream(uri)!!.use {input->file("outbound.daftar").outputStream().use {input.copyTo(it)}}
            val rows=linkedMapOf<String,MutableList<String>>()
            val manifest=BackupReader(file("outbound.daftar").inputStream(),phrase.toCharArray()).read(object:BackupVisitor {
                override fun onTableStart(name:String){rows[name]=mutableListOf()}
                override fun onTableRow(name:String,row:Map<String,JsonValue>){rows.getValue(name)+=JsonValue.Obj(row).toJson()}
            })
            val identity=if(file("identity.json").exists())JSONObject(file("identity.json").readText())
                else JSONObject(file("incoming-proof.json").readText()).getJSONObject("identity")
            val proof=JSONObject().put("identity",identity).put("financials",financials())
                .put("rows",JSONObject(rows.mapValues {digest(it.value)}))
                .put("documentCount",manifest.table("document")!!.rows)
                .put("attachments",JSONObject(manifest.attachments.associate {it.privateFileId to "${it.sizeBytes}:${it.sha256}"}))
            assertEquals(200L,manifest.table("document")!!.rows)
            file("outbound-proof.json").writeText(proof.toString(2))
        }finally{android.provider.DocumentsContract.deleteDocument(context.contentResolver,uri)}
    }
    private fun wrappedKeyHash():String=MessageDigest.getInstance("SHA-256")
        .digest(app.daftar.data.security.SecureDirs(context).dbPassphraseFile().readBytes())
        .joinToString(""){"%02x".format(it.toInt() and 255)}
    private fun activate() {
        runBlocking {graph.ops.recordMovement(key(),NewMovement(Direction.OUT,Classification.OTHER_OUTFLOW,null,
            Money(321,Currency.JOD),graph.clock.today())).ok()}
        // Publish foreign bytes through the real SAF document provider, then use the ordinary picker.
        val uri=exportUi("739284")
        context.contentResolver.openOutputStream(uri,"wt")!!.use {out->file("incoming.daftar").inputStream().use {it.copyTo(out)}}
        val name=context.contentResolver.query(uri,arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),null,null,null)!!.use {
            it.moveToFirst();it.getString(0)
        }
        tap("backup_back");tap("settings_restore");tap("restore_pick")
        compose.waitUntil(45_000){node {it.text?.toString()==name}!=null}
        var target=node {it.text?.toString()==name}!!
        while(!target.isClickable && target.parent!=null)target=target.parent
        assertTrue(target.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        compose.waitUntil(60_000){
            node {it.viewIdResourceName?.endsWith("/action_menu_select")==true && it.isEnabled}
                ?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            compose.onAllNodes(hasTestTag("restore_phrase")).fetchSemanticsNodes(atLeastOneRootRequired=false).isNotEmpty()
        }
        compose.onNodeWithTag("restore_phrase").performTextInput(phrase);tap("restore_inspect");waitFor("restore_summary")
        compose.onNodeWithTag("restore_warning").assertExists()
        compose.onNodeWithTag("restore_commit").assertIsNotEnabled()
        compose.onNodeWithTag("restore_confirmation").performTextInput("استبدل")
        compose.onNodeWithTag("restore_commit").assertIsEnabled()
        File(context.cacheDir,"cross-target-proof.json").writeText(JSONObject().put("oldPid",android.os.Process.myPid())
            .put("oldKeyHash",wrappedKeyHash()).put("uri",uri.toString()).toString())
        tap("restore_commit");Thread.sleep(15_000)
        fail("Commit should terminate this instrumentation; host must verify from a fresh process")
    }
    private fun verify()=runBlocking {
        val target=JSONObject(File(context.cacheDir,"cross-target-proof.json").readText())
        val expected=JSONObject(file("incoming-proof.json").readText())
        assertNotEquals(target.getInt("oldPid"),android.os.Process.myPid())
        assertNotEquals(target.getString("oldKeyHash"),wrappedKeyHash())
        assertEquals(expected.getString("financials"),financials())
        DatabaseBackupSource(graph.db,requireNotNull(graph.documentStore()),JsonValue.obj()).use {source->
            val tables=source.tables()
            val files=source.attachments()
            val tableDigests=tables.associate {table->table.name to digest(table.rows.map {JsonValue.Obj(it).toJson()}.toList())}
            val expectedRows=expected.getJSONObject("rows")
            assertEquals(BackupTables.EXPORTED.toSet(),tableDigests.keys)
            for(table in BackupTables.EXPORTED)assertEquals("table $table",expectedRows.getString(table),tableDigests.getValue(table))
            val expectedFiles=expected.getJSONObject("attachments")
            assertEquals(200,expectedFiles.length())
            assertEquals(expectedFiles.keys().asSequence().toSet(),files.map{it.privateFileId}.toSet())
            // Verify all private content after activation, independently of candidate preparation.
            for(id in expectedFiles.keys()) {
                val parts=expectedFiles.getString(id).split(':')
                assertTrue(graph.documentStore()!!.verifyStored(id,parts[0].toLong(),parts[1]) is StoreResult.Ok)
            }
        }
        val identity=expected.getJSONObject("identity")
        val pdf=graph.db.documentDao().find(identity.getString("pdfId"))!!
        DocumentFiles(graph.documentStore()!!,context.cacheDir).image(pdf).also {
            assertEquals(300,it.width);assertEquals(400,it.height);it.recycle()
        }
        // Open a restored PDF in the real document-detail UI; the renderer supplies document_image.
        tap("tab_DOCUMENTS");waitFor("document_search")
        compose.onNodeWithTag("document_search").performTextInput("CrossDevice PDF")
        tap("document_${pdf.id}");waitFor("screen_document_detail");waitFor("document_image")
        compose.onNodeWithTag("document_corrupt").assertDoesNotExist()
        val checkId=identity.getString("checkId")
        val before=graph.db.checkDao().find(checkId)
        val money=financials()
        val review=requireNotNull(graph.checkOcr()?.run(checkId,Currency.USD))
        assertTrue("Restored cheque amount OCR",review.suggestions.any{it.field=="AMOUNT"&&it.suggestedValue=="100.25"})
        assertTrue(review.lines.any{it.text.contains("FICTIONAL",ignoreCase=true)})
        review.bitmap.recycle()
        assertEquals(before,graph.db.checkDao().find(checkId));assertEquals(money,financials())
        assertFalse(File(context.noBackupFilesDir,"restore/RESTORE_COMMITTING").exists())
        assertTrue(File(context.noBackupFilesDir,"restore").listFiles().orEmpty().none {it.isDirectory})
        file("verification.json").writeText(JSONObject().put("status","passed").put("newPid",android.os.Process.myPid())
            .put("oldPid",target.getInt("oldPid")).put("documentsVerified",200).put("allTableDigests",true)
            .put("pdfUiOpened",true).put("restoredChequeOcrAmount","100.25").put("financialsUnchangedByOcr",true).toString(2))
        android.provider.DocumentsContract.deleteDocument(context.contentResolver,Uri.parse(target.getString("uri")))
    }
}
