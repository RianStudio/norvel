package app.rianstudio.norvel.ui

import android.content.Intent
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import app.rianstudio.norvel.R
import app.rianstudio.norvel.storage.DeviceStore

class MemoryActivityTest {
    @Test fun committedChangesRefreshLoadedPagesAndKeepExistingEditsOpen() {
        val runner = InstrumentationRegistry.getInstrumentation()
        val context = runner.targetContext
        assumeTrue(context.packageName == "app.rianstudio.norvel.remindercheck")
        val store = DeviceStore(context)
        val tag = "Room" + UUID.randomUUID().toString().take(8)
        val notes = runBlocking {
            store.initialize()
            (1..21).map { checkNotNull(store.save("$tag $it").latest) }
        }
        val ui = ForegroundControls(runner.uiAutomation)
        val activity = runner.startActivitySync(Intent(context, MemoryActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        fun fill(label: String, value: String) {
            var node: AccessibilityNodeInfo? = ui.visible(label)
            while (node != null && !node.isEditable) node = node.parent
            assertTrue(checkNotNull(node).performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
            }))
        }
        try {
            fill("Search memory text", tag)
            ui.click("Search")
            ui.scrollTo("Load More", true)
            ui.click("Load More")
            ui.scrollTo(notes.first().content, true)
            ui.scrollTo(notes[1].content, false)
            val revised = "$tag revised"
            runBlocking { store.correctMemory(notes[1].memoryId, 1, revised) }
            ui.visible(revised)
            ui.scrollTo(notes.first().content, true)
            ui.scrollTo("Search memory text", false)
            fill("Search memory text", revised)
            ui.click("Search")
            ui.scrollTo("Results for \"$revised\"", true)
            ui.scrollTo(revised, true)
            ui.scrollTo("Edit Memory", true)
            ui.click("Edit Memory")
            ui.visible("Current v2")
            val tentative = "Unsaved $tag"
            fill(context.getString(R.string.memory_label), tentative)
            runBlocking { store.correctMemory(notes[1].memoryId, 2, "Removed from search") }
            ui.visible(tentative)
            ui.click(context.getString(R.string.memory_confirm_save))
            ui.visible(context.getString(R.string.memory_conflict))
            ui.visible(tentative)
            ui.click(context.getString(R.string.memory_cancel))
            val empty = ui.scrollTo("No matching memories", true).window.root
            assertNull(ui.find(empty, tentative))
            assertTrue(runBlocking { store.listLocalMemories(null, 10, tentative).items.isEmpty() })
        } finally { runner.runOnMainSync { activity.finish() } }
    }

    @Test fun createNewNoteDirectlyFromMemoryActivityPersistsAndAppearsInList() {
        val runner = InstrumentationRegistry.getInstrumentation()
        val context = runner.targetContext
        val store = DeviceStore(context)
        runBlocking { store.initialize() }
        val tag = UUID.randomUUID().toString().take(8)
        val createdText = "Direct encrypted note-$tag"
        val canceledText = "Unpersisted draft-$tag"
        val ui = ForegroundControls(runner.uiAutomation)
        val activity = runner.startActivitySync(
            Intent(context, MemoryActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        fun fill(label: String, value: String) {
            var node: AccessibilityNodeInfo? = ui.visible(label)
            while (node != null && !node.isEditable) node = node.parent
            assertTrue(checkNotNull(node).performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
            }))
        }
        try {
            // 1. Cancel path never writes to encrypted store.
            ui.scrollTo(context.getString(R.string.memory_new), false)
            ui.click(context.getString(R.string.memory_new))
            ui.visible(context.getString(R.string.memory_review))
            fill(context.getString(R.string.memory_label), canceledText)
            ui.click(context.getString(R.string.memory_cancel))
            assertTrue(runBlocking { store.listLocalMemories(null, 10, canceledText).items.isEmpty() })

            // 2. Confirm save persists note and displays it in list.
            ui.click(context.getString(R.string.memory_new))
            ui.visible(context.getString(R.string.memory_review))
            fill(context.getString(R.string.memory_label), createdText)
            ui.click(context.getString(R.string.memory_confirm_save))
            ui.visible(context.getString(R.string.memory_saved))
            ui.scrollTo(createdText, true)
            assertTrue(runBlocking { store.listLocalMemories(null, 10, createdText).items.any { it.content == createdText } })
        } finally {
            runner.runOnMainSync { activity.finish() }
        }
    }
}
