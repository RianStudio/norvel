package app.rianstudio.norvel.client

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.test.platform.app.InstrumentationRegistry
import com.rianstudio.designsystem.theme.Product
import com.rianstudio.designsystem.theme.RianTheme
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import app.rianstudio.norvel.core.ui.ThemePreferences

class CreateAccountTaskTest {
    private val runner = InstrumentationRegistry.getInstrumentation()
    private val automation get() = runner.uiAutomation

    private fun roots(): List<AccessibilityNodeInfo> {
        if (Build.VERSION.SDK_INT >= 33) automation.clearCache()
        val list = automation.windows.asReversed().mapNotNull { it.root }
        return list.ifEmpty { listOfNotNull(automation.rootInActiveWindow) }
    }

    private fun node(match: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        fun visit(n: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (n == null || !n.isVisibleToUser) return null
            if (match(n)) return n
            for (i in 0 until n.childCount) visit(n.getChild(i))?.let { return it }
            return null
        }
        return roots().firstNotNullOfOrNull { visit(it) }
    }

    private fun awaitNode(label: String, match: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo {
        val end = SystemClock.elapsedRealtime() + 8_000
        do {
            node(match)?.let { return it }
            SystemClock.sleep(80)
        } while (SystemClock.elapsedRealtime() < end)
        error("Missing $label")
    }

    private fun visible(label: String) = awaitNode(label) { it.text?.toString() == label }

    private fun visibleContains(part: String) = awaitNode(part) { it.text?.toString()?.contains(part) == true }

    private fun scrollTree(action: Int): Boolean {
        fun visit(n: AccessibilityNodeInfo?): Boolean {
            if (n == null || !n.isVisibleToUser) return false
            if (n.isScrollable && n.performAction(action)) return true
            for (i in 0 until n.childCount) if (visit(n.getChild(i))) return true
            return false
        }
        return roots().any { visit(it) }
    }

    private fun awaitWithScroll(label: String, match: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo {
        val end = SystemClock.elapsedRealtime() + 10_000
        var step = 0
        while (SystemClock.elapsedRealtime() < end) {
            node(match)?.let { return it }
            val action = if ((step / 4) % 2 == 0) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            scrollTree(action)
            step++
            SystemClock.sleep(120)
        }
        error("Missing $label after scrolling")
    }

    private fun click(label: String) {
        val target = awaitWithScroll("enabled $label") { n ->
            n.text?.toString() == label &&
                generateSequence(n) { it.parent }.firstOrNull { it.isClickable }?.isEnabled == true
        }.let { n -> generateSequence(n) { it.parent }.first { it.isClickable } }
        assertTrue(target.performAction(AccessibilityNodeInfo.ACTION_CLICK))
    }

    private fun scrollAndClick(label: String) = click(label)

    private fun fillLabeledField(label: String, value: String) {
        val target = awaitWithScroll("field $label") { n ->
            (n.isEditable && (n.text?.toString() == label || n.hintText?.toString() == label)) ||
                (n.text?.toString() == label && generateSequence(n) { it.parent }.any { it.isEditable })
        }
        val editable = if (target.isEditable) target else generateSequence(target) { it.parent }.first { it.isEditable }
        assertTrue(editable.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
        }))
    }

    private fun record(id: String, content: String, revision: Int = 1) = MemoryRecord(
        id = id,
        content = content,
        source = "device",
        sourceId = id,
        createdAt = 1_800_000_000_000L,
        updatedAt = 1_800_000_000_000L,
        revision = revision,
    )

    @Test
    fun sourceSearchSelectsAcrossPagesPreservesSelectionOnQueryChangeAndCreatesTask() {
        val ctx = runner.targetContext
        ThemePreferences.prefs(ctx).edit().clear().commit()
        val activity = runner.startActivitySync(
            Intent(ctx, ClientAccountActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as ClientAccountActivity

        val idBudget = "00000000-0000-4000-8000-000000000101"
        val idDownlight = "00000000-0000-4000-8000-000000000102"
        val idTile = "00000000-0000-4000-8000-000000000103"
        val budgetFull = "客厅照明预算：计划更换主灯与筒灯。"
        val downlightFull = "包装说明：客厅筒灯报价 12.50 元，数量 8 只。"
        val downlightExcerpt = "…客厅筒灯报价 12.50 元…"
        val tileFull = "浴室瓷砖备选方案。"

        val nonEmptyListQueries = java.util.concurrent.CopyOnWriteArrayList<String>()
        val sourceSearchCalls = java.util.concurrent.CopyOnWriteArrayList<Pair<String, Int>>()
        var createdRefs: List<SourceRef>? = null
        var createdInstruction: String? = null

        val gateway = object : AccountTaskCreationGateway {
            override suspend fun listMemories(cursor: String?, query: String): MemoryPage {
                if (query.isNotEmpty()) nonEmptyListQueries += query
                return MemoryPage(
                    records = listOf(record(idBudget, budgetFull), record(idTile, tileFull)),
                    next = null,
                    supportsSearch = true,
                    supportsSourceSearch = true,
                )
            }

            override suspend fun searchSources(query: String, offset: Int): TaskSourcePage {
                sourceSearchCalls += query to offset
                return when (query to offset) {
                    "客厅照明" to 0 -> TaskSourcePage(
                        items = listOf(TaskSourceCandidateRow(idBudget, 1, budgetFull, related = false)),
                        nextOffset = 10,
                    )
                    "客厅照明" to 10 -> TaskSourcePage(
                        items = listOf(TaskSourceCandidateRow(idDownlight, 2, downlightExcerpt, related = true)),
                        nextOffset = null,
                    )
                    "瓷砖" to 0 -> TaskSourcePage(
                        items = listOf(TaskSourceCandidateRow(idTile, 1, tileFull, related = false)),
                        nextOffset = null,
                    )
                    else -> TaskSourcePage(emptyList(), null)
                }
            }

            override suspend fun getMemory(id: String): MemoryRecord = when (id) {
                idBudget -> record(idBudget, budgetFull, revision = 1)
                idDownlight -> record(idDownlight, downlightFull, revision = 2)
                idTile -> record(idTile, tileFull, revision = 1)
                else -> error("Unexpected id $id")
            }

            override suspend fun createTask(taskId: String, instruction: String, refs: List<SourceRef>) {
                createdInstruction = instruction
                createdRefs = refs
            }
        }

        try {
            runner.runOnMainSync {
                activity.setContent {
                    RianTheme(product = Product.Norvel) {
                        var doneId by remember { mutableStateOf<String?>(null) }
                        if (doneId == null) {
                            CreateAccountTask(gateway, dismiss = {}, created = { doneId = it })
                        } else {
                            Text("已创建任务：$doneId")
                        }
                    }
                }
            }
            visible(budgetFull)

            fillLabeledField("搜索笔记正文", "客厅照明")
            click("搜索笔记")
            val searchDeadline = SystemClock.elapsedRealtime() + 8_000
            while (sourceSearchCalls.isEmpty() && SystemClock.elapsedRealtime() < searchDeadline) {
                SystemClock.sleep(50)
            }
            visible(budgetFull)
            assertTrue(nonEmptyListQueries.isEmpty())
            assertEquals(listOf("客厅照明" to 0), sourceSearchCalls.toList())

            scrollAndClick(budgetFull)
            visible("已选 1 / 16 条笔记")

            scrollAndClick("下一页笔记")
            visible("相关笔记")
            visible(downlightExcerpt)
            assertEquals(listOf("客厅照明" to 0, "客厅照明" to 10), sourceSearchCalls)
            scrollAndClick(downlightExcerpt)
            visible("已选 2 / 16 条笔记")

            fillLabeledField("搜索笔记正文", "瓷砖")
            click("搜索笔记")
            visible(tileFull)
            visible("已选 2 / 16 条笔记")

            click("核对已选笔记")
            visible("查看未变化的笔记（2）")
            click("查看未变化的笔记（2）")
            visible(downlightFull)
            click("返回编辑")

            fillLabeledField("整理要求", "整理客厅采购清单")
            click("创建任务")
            visibleContains("已创建任务：")

            assertEquals("整理客厅采购清单", createdInstruction)
            assertEquals(setOf(SourceRef(idBudget, 1), SourceRef(idDownlight, 2)), createdRefs?.toSet())
            assertTrue(nonEmptyListQueries.isEmpty())
        } finally {
            runner.runOnMainSync { activity.finish() }
        }
    }

    @Test
    fun legacyHostFallsBackToMemoryListAndConflictOpensSourceReview() {
        val ctx = runner.targetContext
        ThemePreferences.prefs(ctx).edit().clear().commit()
        val activity = runner.startActivitySync(
            Intent(ctx, ClientAccountActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as ClientAccountActivity

        val idBudget = "00000000-0000-4000-8000-000000000201"
        val budgetV1 = "旧版客厅照明预算"
        val budgetV2 = "更新后客厅照明预算"
        var currentRevision = 1
        var searchSourceCalled = false
        val createAttempts = mutableListOf<List<SourceRef>>()

        val gateway = object : AccountTaskCreationGateway {
            override suspend fun listMemories(cursor: String?, query: String): MemoryPage = MemoryPage(
                records = listOf(record(idBudget, if (currentRevision == 1) budgetV1 else budgetV2, currentRevision)),
                next = null,
                supportsSearch = true,
                supportsSourceSearch = false,
            )

            override suspend fun searchSources(query: String, offset: Int): TaskSourcePage {
                searchSourceCalled = true
                throw ProtocolFailure("UNKNOWN_OPERATION")
            }

            override suspend fun getMemory(id: String): MemoryRecord =
                record(idBudget, if (currentRevision == 1) budgetV1 else budgetV2, currentRevision)

            override suspend fun createTask(taskId: String, instruction: String, refs: List<SourceRef>) {
                createAttempts += refs
                if (refs.single().revision < currentRevision) throw ProtocolFailure("CONFLICT")
            }
        }

        try {
            runner.runOnMainSync {
                activity.setContent {
                    RianTheme(product = Product.Norvel) {
                        var doneId by remember { mutableStateOf<String?>(null) }
                        if (doneId == null) {
                            CreateAccountTask(gateway, dismiss = {}, created = { doneId = it })
                        } else {
                            Text("完成任务：$doneId")
                        }
                    }
                }
            }
            visible(budgetV1)
            fillLabeledField("搜索笔记正文", "客厅")
            click("搜索笔记")
            visible(budgetV1)
            assertFalse(searchSourceCalled)

            scrollAndClick(budgetV1)
            fillLabeledField("整理要求", "核对照明预算")
            currentRevision = 2
            click("创建任务")

            visible("应用核对结果")
            visible(budgetV2)
            click("采用版本 2")
            click("应用核对结果")
            visible("已选 1 / 16 条笔记")
            click("创建任务")
            visibleContains("完成任务：")

            assertEquals(2, createAttempts.size)
            assertEquals(listOf(SourceRef(idBudget, 1)), createAttempts[0])
            assertEquals(listOf(SourceRef(idBudget, 2)), createAttempts[1])
        } finally {
            runner.runOnMainSync { activity.finish() }
        }
    }
}
