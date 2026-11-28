package app.daftar.work

import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks

import android.accessibilityservice.AccessibilityServiceInfo
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.daftar.MainActivity
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ExportFlowTest {
    @org.junit.Before fun enableFrameworkAccessibilityChecks() { compose.enableAccessibilityChecks() }

    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private fun waitFor(tag: String) {
        try {
            compose.waitUntil(30_000) { compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty() }
        } catch (error: androidx.compose.ui.test.ComposeTimeoutException) {
            throw AssertionError("Timed out waiting for '$tag'. Current semantics tree:\n${compose.onRoot().printToString()}", error)
        }
    }
    private fun tap(tag: String) { waitFor(tag); compose.onNodeWithTag(tag).performScrollTo().performClick() }
    @Test fun pinReentryPassphraseConfirmationAndAcknowledgementGateDestination() {
        setupExport()
        compose.onNodeWithTag("backup_destination").assertDoesNotExist()
        compose.onNodeWithTag("backup_pin").performTextInput("111111"); tap("backup_authorize")
        waitFor("backup_result"); compose.onNodeWithTag("backup_destination").assertDoesNotExist()
        compose.onNodeWithTag("backup_pin").performTextInput("482916"); tap("backup_authorize")
        waitFor("backup_destination")
        compose.onNodeWithTag("backup_passphrase").performTextInput("1234567890")
        compose.onNodeWithTag("backup_confirmation").performTextInput("1234567890")
        tap("backup_acknowledge"); compose.onNodeWithTag("backup_destination").assertIsNotEnabled()
        compose.onNodeWithTag("backup_passphrase").performTextReplacement("correct horse battery staple")
        compose.onNodeWithTag("backup_destination").assertIsNotEnabled()
        compose.onNodeWithTag("backup_confirmation").performTextReplacement("correct horse battery staple")
        compose.onNodeWithTag("backup_destination").assertIsEnabled()
        val filename = "daftar-ui-${java.util.UUID.randomUUID()}.daftar"
        chooseDestination(filename)
        waitFor("backup_size")
        val context = compose.activity.applicationContext
        val resolver = context.contentResolver
        val document = resolver.persistedUriPermissions.map { it.uri }.first { uri ->
            resolver.query(uri, arrayOf(android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use {
                it.moveToFirst() && it.getString(0) == filename
            } == true
        }
        try {
            compose.onNodeWithTag("backup_name").assertTextEquals(context.getString(app.daftar.R.string.backup_name, filename))
            compose.onNodeWithTag("backup_date").assertExists()
            compose.onNodeWithTag("backup_result").assertTextEquals(context.getString(app.daftar.R.string.backup_success))
            resolver.openInputStream(document)!!.use {
                val manifest = app.daftar.data.backup.BackupReader(it, "correct horse battery staple".toCharArray()).read()
                org.junit.Assert.assertEquals(27, manifest.tables.size)
            }
        } finally { android.provider.DocumentsContract.deleteDocument(resolver, document) }
        tap("backup_back"); waitFor("settings_export"); compose.onNodeWithTag("settings_export").performClick()
        waitFor("backup_pin"); compose.onNodeWithTag("backup_destination").assertDoesNotExist()
    }

    // PIN is optional: with none set, export does not ask for one and goes straight to the passphrase step.
    @Test fun exportWithoutPinSkipsPinReentry() {
        waitFor("screen_intro"); compose.onNode(hasText("ابدأ")).performClick()
        waitFor("screen_pin_SETUP_ENTER"); compose.onNodeWithTag("pin_skip").performClick()
        app.daftar.test.chooseNewBook(compose,compose::waitUntil); waitFor("screen_currency_setup"); compose.onNodeWithTag("currency_JOD").performClick(); compose.onNodeWithTag("setup_finish").performClick()
        waitFor("open_settings"); compose.onNodeWithTag("open_settings").performClick(); waitFor("settings_export"); tap("settings_export"); waitFor("screen_export")
        waitFor("backup_passphrase")
        compose.onNodeWithTag("backup_pin").assertDoesNotExist()
    }

    @Test fun automaticLocalBackupCanBeOpenedAndEmailIsOffByDefault() {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val folderName = "Daftar-auto-test-${java.util.UUID.randomUUID()}"
        val path = "/sdcard/Documents/$folderName"
        fun shell(command: String) {
            ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand(command)).use { it.readBytes() }
        }
        shell("mkdir -p $path")
        val resolver = compose.activity.contentResolver
        val secret = "synthetic backup phrase 381"
        var backup: Uri? = null
        try {
            compose.activityRule.scenario.onActivity {
                it.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
            waitFor("screen_intro"); compose.onNode(hasText("ابدأ")).performClick()
            waitFor("screen_pin_SETUP_ENTER"); compose.onNodeWithTag("pin_skip").performClick()
            app.daftar.test.chooseNewBook(compose, compose::waitUntil)
            waitFor("screen_currency_setup"); compose.onNodeWithTag("currency_JOD").performClick()
            compose.onNodeWithTag("setup_finish").performClick()
            waitFor("open_settings"); compose.onNodeWithTag("open_settings").performClick()
            tap("automatic_backup_folder")
            automation.serviceInfo = automation.serviceInfo.apply {
                flags = flags or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            }
            fun find(node: AccessibilityNodeInfo?, matches: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
                if (node == null) return null
                if (matches(node)) return node
                for (i in 0 until node.childCount) find(node.getChild(i), matches)?.let { return it }
                return null
            }
            fun clickPicker(matches: (AccessibilityNodeInfo) -> Boolean): String? {
                var node: AccessibilityNodeInfo? = null
                compose.waitUntil(30_000) {
                    node = automation.windows.firstNotNullOfOrNull { find(it.root, matches) }
                    node != null
                }
                var target = node
                while (target != null && !target.isClickable) target = target.parent
                val label = target?.text?.toString()
                org.junit.Assert.assertTrue(target?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true)
                return label
            }
            clickPicker { it.text?.toString() == folderName }
            val pickLabel = clickPicker {
                it.viewIdResourceName in setOf("android:id/button1", "com.google.android.documentsui:id/action_menu_select") && it.isEnabled
            }
            clickPicker { it.viewIdResourceName == "android:id/button1" && it.isEnabled && it.text?.toString() != pickLabel }
            waitFor("automatic_backup_passphrase")
            compose.onNodeWithTag("automatic_backup_passphrase").performTextInput(secret)
            compose.onNodeWithTag("automatic_backup_confirmation").performTextInput(secret)
            compose.onNodeWithTag("automatic_backup_save").performClick()
            val context = compose.activity.applicationContext
            val count = context.getString(app.daftar.R.string.auto_backup_count, 1)
            compose.waitUntil(90_000) {
                compose.onAllNodes(hasTestTag("automatic_backup_count") and hasText(count))
                    .fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
            }
            compose.onNodeWithTag("automatic_backup_mail").assertTextEquals(context.getString(app.daftar.R.string.auto_backup_enable_mail))
            val tree = resolver.persistedUriPermissions.single {
                DocumentsContract.isTreeUri(it.uri) && DocumentsContract.getTreeDocumentId(it.uri).endsWith("/$folderName")
            }.uri
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            backup = resolver.query(children, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID), null, null, null)!!.use {
                org.junit.Assert.assertEquals(1, it.count)
                it.moveToFirst()
                DocumentsContract.buildDocumentUriUsingTree(tree, it.getString(0))
            }
            resolver.openInputStream(requireNotNull(backup))!!.use {
                val manifest = app.daftar.data.backup.BackupReader(it, secret.toCharArray()).read()
                org.junit.Assert.assertEquals(27, manifest.tables.size)
                org.junit.Assert.assertTrue(manifest.totalRows > 0)
            }
        } finally {
            backup?.let { DocumentsContract.deleteDocument(resolver, it) }
            shell("rmdir $path")
        }
    }

    private fun setupExport() {
        waitFor("screen_intro"); compose.onNode(hasText("ابدأ")).performClick()
        waitFor("screen_pin_SETUP_ENTER")
        "482916".forEach { compose.onNodeWithTag("key_$it").performClick() }
        waitFor("screen_pin_SETUP_CONFIRM")
        "482916".forEach { compose.onNodeWithTag("key_$it").performClick() }
        app.daftar.test.chooseNewBook(compose,compose::waitUntil); waitFor("screen_currency_setup"); compose.onNodeWithTag("currency_JOD").performClick(); compose.onNodeWithTag("setup_finish").performClick()
        waitFor("open_settings"); compose.onNodeWithTag("open_settings").performClick(); waitFor("settings_export"); tap("settings_export"); waitFor("screen_export")
    }
    private fun chooseDestination(filename: String) {
        // Drive the platform document picker through Android's accessibility API (no extra dependency).
        tap("backup_destination")
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        automation.serviceInfo = automation.serviceInfo.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        }
        fun find(node: AccessibilityNodeInfo?, id: String): AccessibilityNodeInfo? {
            if (node == null) return null
            if (node.viewIdResourceName?.endsWith("/$id") == true && (id != "title" || node.isEditable)) return node
            for (i in 0 until node.childCount) find(node.getChild(i), id)?.let { return it }
            return null
        }
        fun pickerNode(id: String) = automation.windows.firstNotNullOfOrNull { find(it.root, id) }
        compose.waitUntil(30_000) { pickerNode("title") != null }
        org.junit.Assert.assertTrue("Picker filename must accept text", pickerNode("title")!!.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, filename)
        }))
        compose.waitUntil(30_000) { pickerNode("title")?.text?.toString() == filename }
        compose.waitUntil(30_000) { pickerNode("button1")?.isEnabled == true }
        pickerNode("button1")!!.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    @Test fun cancellingExportDeletesSafDocumentAndNeverRecordsSuccess() {
        setupExport()
        compose.onNodeWithTag("backup_pin").performTextInput("482916"); tap("backup_authorize")
        waitFor("backup_passphrase")
        compose.onNodeWithTag("backup_passphrase").performTextInput("correct horse battery staple")
        compose.onNodeWithTag("backup_confirmation").performTextInput("correct horse battery staple")
        tap("backup_acknowledge")
        val filename = "daftar-cancel-${java.util.UUID.randomUUID()}.daftar"
        chooseDestination(filename)
        waitFor("backup_progress")
        val resolver = compose.activity.contentResolver
        val uri = resolver.persistedUriPermissions.map { it.uri }.first { candidate ->
            resolver.query(candidate, arrayOf(android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use {
                it.moveToFirst() && it.getString(0) == filename
            } == true
        }
        try {
            tap("backup_cancel")
            compose.waitUntil(30_000) {
                compose.onAllNodes(hasTestTag("backup_result") and hasText(compose.activity.getString(app.daftar.R.string.backup_cancelled)))
                    .fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("backup_size").assertDoesNotExist()
            val opened = runCatching { resolver.openInputStream(uri)?.use { true } ?: false }.getOrDefault(false)
            org.junit.Assert.assertFalse("cancelled destination must be deleted", opened)
            tap("backup_back")
            compose.onNodeWithTag("settings_last_export").assertTextEquals(compose.activity.getString(app.daftar.R.string.backup_never_exported))
        } finally { runCatching { android.provider.DocumentsContract.deleteDocument(resolver, uri) } }
    }
}
