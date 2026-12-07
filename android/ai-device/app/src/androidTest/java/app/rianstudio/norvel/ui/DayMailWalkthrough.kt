package app.rianstudio.norvel.ui

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Intent
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.RectF
import android.view.MotionEvent
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import java.security.MessageDigest
import java.util.Base64
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import app.rianstudio.norvel.storage.DeviceStore
import app.rianstudio.norvel.storage.listLocalTasks
import app.rianstudio.norvel.core.tasks.citationAtLineEnd

class DayMailWalkthrough {
    private val morning = "Morning decision: check delivery date before replying to client."
    private val bulletin = "Daytime web excerpt: Azure batch estimated to ship Friday afternoon, tracking number pending."
    private val unrelated = "Lunch note: Maple Bistro has lychee iced tea."
    private val instruction = "Write a two-line reply to the client: first confirm delivery date is checked, then give Azure batch shipping time. Cite the matching source at the end of each line."
    private val runner = InstrumentationRegistry.getInstrumentation()
    private val context = runner.targetContext
    private val ui by lazy { ForegroundControls(runner.uiAutomation) }
    private val store by lazy { DeviceStore(context) }

    private fun fill(label: String, value: String) {
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value) }
        repeat(20) {
            var node: AccessibilityNodeInfo? = ui.visible(label)
            while (node != null && !node.isEditable) node = node.parent
            if (node?.isEnabled == true && node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return
            SystemClock.sleep(150)
        }
        error("Unable to fill $label")
    }

    private fun enter(label: String, forward: Boolean = true) {
        ui.scrollTo(label, forward)
        ui.click(label)
    }

    private fun secret(name: String): String {
        val file = File(context.filesDir, name)
        return try { file.readText().trim() } finally { check(file.delete()) }
    }

    private fun launch() {
        val intent = checkNotNull(context.packageManager.getLaunchIntentForPackage(context.packageName))
        runner.startActivitySync(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
    }

    @Test fun prepareFromLauncher() {
        assumeTrue(context.packageName == "app.rianstudio.norvel.daymail")
        launch()
        enter("Open Local Workspace")
        enter("Initialize Device")
        for (note in listOf(morning, bulletin, unrelated)) {
            ui.scrollTo("Memory content", false)
            fill("Memory content", note)
            enter("Save Memory")
            ui.scrollTo(note, true)
        }
        enter("Manage Memories")
        enter("Tasks")
        enter("New Task")
        fill("Instructions", instruction)
        enter(morning)
        enter(bulletin, false)
        enter("Create Task", false)
        ui.visible(instruction)
        val task = runBlocking { store.listLocalTasks(null, 10).single() }
        val detail = runBlocking { store.localTaskDetail(task.taskId) }
        assertEquals(setOf(morning, bulletin), detail.sources.map { it.content }.toSet())
        assertNull(detail.draft)
    }

    @Test fun pasteBulletinIntoWorkspace() {
        assumeTrue(context.packageName == "app.rianstudio.norvel.daymail")
        launch()
        enter("Open Local Workspace")
        ui.scrollTo("Memory content", false)
        var field: AccessibilityNodeInfo? = ui.visible("Memory content")
        while (field != null && !field.isEditable) field = field.parent
        val input = checkNotNull(field)
        assertTrue(input.performAction(AccessibilityNodeInfo.ACTION_FOCUS))
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        assumeTrue("Preserve the device owner's clipboard", !clipboard.hasPrimaryClip())
        val label = "daymail-" + UUID.randomUUID()
        val text = "Delivery update: second batch moved to next Monday."
        try {
            clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
            assertTrue(input.performAction(AccessibilityNodeInfo.ACTION_PASTE))
            ui.visible(text)
            enter("Save Memory")
            ui.scrollTo(text, true)
            assertEquals(text, runBlocking { store.listLocalMemories(null, 2, text).items.single().content })
            runner.sendStatus(1, Bundle().apply { putString("dayMailPaste", "verified") })
        } finally {
            if (clipboard.primaryClipDescription?.label == label) clipboard.clearPrimaryClip()
        }
    }

    @Test fun generateOnDevice() {
        assumeTrue(context.packageName == "app.rianstudio.norvel.daymail" &&
            InstrumentationRegistry.getArguments().getString("liveDraft") == "yes")
        launch()
        fill("Username", secret("day-user"))
        fill("Password", secret("day-password"))
        enter("Sign In & Register Device")
        enter("Assign Local Task")
        enter(instruction)
        enter("Assign")
        ui.visible("Selected task assigned to this account")
        enter("Generate Draft")
        fill("DeepSeek API Key", secret("day-key"))
        enter("Enable Session")
        enter(instruction)
        ui.visible("Draft saved. View it in task details.", 110_000)
        val task = runBlocking { store.listLocalTasks(null, 10).single() }
        val detail = runBlocking { store.localTaskDetail(task.taskId) }
        val draft = checkNotNull(detail.draft)
        val line = draft.content.lines().first { it.contains("Friday afternoon", ignoreCase = true) }
        val sources = checkNotNull(citationAtLineEnd(line, detail.sources.size)).numbers.map { detail.sources[it - 1] }
        assertTrue(sources.any { it.content == bulletin && it.revision == 1 })
        assertFalse(draft.content.contains("Maple") || draft.content.contains("lychee"))
        assertNull(draft.savedMemoryId)
        enter("View Draft")
        ui.visible("Task ID ${task.taskId}")
        ui.scrollTo(draft.content, true)
        val citationOffset = draft.content.indexOf(line) + line.lastIndexOf('[') + 1
        tapCharacter(draft.content, citationOffset)
        ui.visible("Cited Notes")
        ui.visible(bulletin)
        val sourceNumber = detail.sources.indexOfFirst { it.content == bulletin } + 1
        ui.visible("Source [$sourceNumber] · v1")
        ui.click("Close")
        val decision = "Azure batch estimated to ship Friday afternoon; will reply to client after confirming tracking number."
        enter("Review & Save as Memory")
        fill("Memory content", decision)
        ui.click("Save")
        ui.scrollTo("Draft saved as memory", false)
        val saved = runBlocking { store.localTaskDetail(task.taskId).draft?.savedMemoryId }
        assertEquals(decision, runBlocking { store.getMemory(UUID.fromString(saved)) {}.content })
        verifyMailHandoff(task.taskId, draft.content)
    }

    private fun verifyMailHandoff(taskId: String, original: String) {
        val editor = "net.thunderbird.android/com.fsck.k9.activity.MessageCompose"
        val address = "approved@example.invalid"
        val edited = original.lines().filter { it.isNotBlank() }
            .joinToString("\n") { it.substringBeforeLast('[').trimEnd() } + "\nTracking number will follow once confirmed."
        enter("Open Draft in Mail")
        fill("Recipient email", address)
        enter("Edit Email Body")
        fill("Email body", edited)
        enter(editor)
        ui.visible("To: $address")
        ui.visible(edited)
        ui.click("Cancel")
        assertNull(runBlocking { store.lastMailHandoff(taskId) })
        enter("Open Draft in Mail")
        fill("Recipient email", address)
        enter("Edit Email Body")
        fill("Email body", edited)
        enter(editor)
        ui.visible("Subject: Task Draft")
        ui.visible(edited)
        ui.click("Open Mail Composer")
        acceptOneTimeEditorPrompt(edited)
        val automation = runner.uiAutomation
        automation.serviceInfo = automation.serviceInfo.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        }
        assertEquals("net.thunderbird.android", ui.visible(edited).packageName.toString())
        val root = checkNotNull(automation.rootInActiveWindow)
        fun field(id: String) = root.findAccessibilityNodeInfosByViewId("net.thunderbird.android:id/$id").single().text.toString()
        assertEquals(address, field("to").trimEnd().removeSuffix(","))
        assertEquals("Task Draft", field("subject"))
        assertEquals(edited, field("message_content"))
        assertTrue(automation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
        ui.visible("Discard message?")
        ui.click("Discard")
        ui.visible("Task ID $taskId")
        val receipt = checkNotNull(runBlocking { store.lastMailHandoff(taskId) })
        assertEquals("opened", receipt.outcome)
        assertEquals(address, receipt.address)
        assertEquals(Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(edited.encodeToByteArray())), receipt.bodyDigest)
        assertEquals(original, runBlocking { store.localTaskDetail(taskId).draft?.content })
    }
    // Some devices ask for a second, system-owned confirmation on the app switch.
    private fun acceptOneTimeEditorPrompt(edited: String) {
        val until = SystemClock.elapsedRealtime() + 20_000
        while (SystemClock.elapsedRealtime() < until) {
            val root = runner.uiAutomation.rootInActiveWindow
            if (root?.packageName == "net.thunderbird.android" && ui.find(root, edited) != null) return
            if (root?.packageName == "android") {
                val open = ui.find(root, "Open") ?: ui.find(root, "\u6253\u5f00")
                val hasAlways = ui.find(root, "Always allow") ?: ui.find(root, "\u603b\u662f\u5141\u8bb8")
                if (hasAlways != null && open != null && (ui.find(root, "Cancel") ?: ui.find(root, "\u53d6\u6d88")) != null) {
                    ui.click(if (ui.find(root, "Open") != null) "Open" else "\u6253\u5f00")
                    return
                }
            }
            SystemClock.sleep(200)
        }
    }

    private fun tapCharacter(text: String, offset: Int) {
        val node = ui.visible(text)
        val key = AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_KEY
        assertTrue(node.refreshWithExtraData(key, Bundle().apply {
            putInt(AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_ARG_START_INDEX, offset)
            putInt(AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_ARG_LENGTH, 1)
        }))
        @Suppress("DEPRECATION")
        val rect = checkNotNull(node.extras.getParcelableArray(key)?.firstOrNull() as? RectF)
        tapScreen(rect.centerX(), rect.centerY())
    }

    private fun tapScreen(x: Float, y: Float) {
        val down = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
            event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
            try { assertTrue(runner.uiAutomation.injectInputEvent(event, true)) } finally { event.recycle() }
        }
    }

}
