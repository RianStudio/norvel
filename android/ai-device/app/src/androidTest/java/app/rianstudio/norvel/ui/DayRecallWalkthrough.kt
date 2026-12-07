package app.rianstudio.norvel.ui

import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class DayRecallWalkthrough {
    @Test fun walk() {
        val runner = InstrumentationRegistry.getInstrumentation()
        val context = runner.targetContext
        val args = InstrumentationRegistry.getArguments()
        val step = args.getString("dayStep")
        assumeTrue(step != null)
        require(step in setOf("morning", "baseline", "recall"))
        assumeTrue(context.packageName == "app.rianstudio.norvel.dayrecall")
        val keyFile = File(context.filesDir, "day-session")
        val key = keyFile.readText().trim()
        check(keyFile.delete())
        val ui = ForegroundControls(runner.uiAutomation)
        runner.startActivitySync(context.packageManager.getLaunchIntentForPackage(context.packageName)!!
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        ui.scrollTo("Open Local Workspace", true)
        ui.click("Open Local Workspace")
        if (step == "morning") {
            ui.visible("Initialize Device")
            ui.click("Initialize Device")
        }
        ui.scrollTo("Text Chat", true)
        ui.click("Text Chat")
        fun edit(text: String) {
            fun field(n: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
                if (n == null) return null
                if (n.isEditable && n.isVisibleToUser) return n
                for (i in 0 until n.childCount) field(n.getChild(i))?.let { return it }
                return null
            }
            val b = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
            assertTrue(field(runner.uiAutomation.rootInActiveWindow)!!.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, b))
        }
        ui.visible("DeepSeek API Key")
        edit(key)
        ui.click("Enable Session")
        val question = "What did I promise to do first for that morning email? Reply only with the action and tag, or say no record if none."
        val note = "Morning email: I promised to check delivery date first, internal tag Azure47."
        ui.visible("Send to DeepSeek")
        edit(if (step == "morning") note else question)
        if (step == "recall") chooseRecall(ui)
        ui.click("Send to DeepSeek")
        ui.scrollTo("Save my message as memory", true)
        if (step == "morning") {
            ui.click("Save my message as memory")
            ui.click("Save")
            ui.visible("Saved as memory")
        } else {
            val end = SystemClock.elapsedRealtime() + 15000
            var matched = false
            while (SystemClock.elapsedRealtime() < end) {
                val lines = mutableListOf<String>()
                fun collect(n: AccessibilityNodeInfo?) {
                    if (n == null) return
                    if (n.isVisibleToUser) n.text?.toString()?.let { lines.add(it) }
                    for (i in 0 until n.childCount) collect(n.getChild(i))
                }
                collect(runner.uiAutomation.rootInActiveWindow)
                matched = lines.any { line ->
                    when (step) {
                        "baseline" -> line != question && line.contains("no record", ignoreCase = true) && !line.contains("Azure47")
                        else -> line != note && line.contains("Azure47") && line.contains("delivery date", ignoreCase = true)
                    }
                }
                if (matched) break
                fun scroll(node: AccessibilityNodeInfo?): Boolean {
                    if (node == null) return false
                    if (node.isScrollable && !node.isEditable &&
                        node.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) return true
                    return (0 until node.childCount).any { scroll(node.getChild(it)) }
                }
                scroll(runner.uiAutomation.rootInActiveWindow)
                SystemClock.sleep(450)
            }
            assertTrue("Expected answer absent from the new conversation", matched)
            if (step == "recall") {
                ui.scrollTo("View Cited (1)", true)
                ui.click("View Cited (1)")
                ui.visible("Source 1 · v1 · Saved on device\n$note")
                ui.click("Back")
            }
        }
    }

    private fun chooseRecall(ui: ForegroundControls) {
        ui.click("Recall Local Memories")
        ui.click("Morning email: I promised to check delivery date first, internal tag Azure47.")
        ui.click("Use Selected")
        ui.scrollTo("Send to DeepSeek", true)
    }
}
