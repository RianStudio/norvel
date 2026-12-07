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
        ui.scrollTo("打开本机工作区", true)
        ui.click("打开本机工作区")
        if (step == "morning") {
            ui.visible("初始化设备")
            ui.click("初始化设备")
        }
        ui.scrollTo("文字对话", true)
        ui.click("文字对话")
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
        ui.click("启用本次会话")
        val question = "早上那封邮件，我答应先做什么？只回答待办和标记，没有记录就回答没有记录。"
        val note = "早上的邮件：我答应先核对交期，内部标记是青梧47。"
        ui.visible("发送给 DeepSeek")
        edit(if (step == "morning") note else question)
        if (step == "recall") chooseRecall(ui)
        ui.click("发送给 DeepSeek")
        ui.scrollTo("保存我的消息为记忆", true)
        if (step == "morning") {
            ui.click("保存我的消息为记忆")
            ui.click("确认保存")
            ui.visible("已保存为记忆")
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
                        "baseline" -> line != question && line.contains("没有记录") && !line.contains("青梧47")
                        else -> line != note && line.contains("青梧47") && line.contains("核对交期")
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
                ui.scrollTo("查看本轮引用（1）", true)
                ui.click("查看本轮引用（1）")
                ui.visible("资料 1 · 版本 1 · 设备保存\n$note")
                ui.click("返回")
            }
        }
    }

    private fun chooseRecall(ui: ForegroundControls) {
        ui.click("回想本机记忆")
        ui.click("早上的邮件：我答应先核对交期，内部标记是青梧47。")
        ui.click("使用所选记忆")
        ui.scrollTo("发送给 DeepSeek", true)
    }
}
