package app.rianstudio.norvel.client

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.test.platform.app.InstrumentationRegistry
import com.rianstudio.designsystem.theme.RianTheme
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import app.rianstudio.norvel.companion.CompanionChat
import app.rianstudio.norvel.companion.CompanionChatPane
import app.rianstudio.norvel.companion.CompanionNoteRef
import app.rianstudio.norvel.companion.CompanionReferenceCandidate
import app.rianstudio.norvel.companion.CompanionReferenceDetail
import app.rianstudio.norvel.companion.CompanionSpeaker
import app.rianstudio.norvel.companion.CompanionSpeechPhase
import app.rianstudio.norvel.companion.CompanionSpeechState
import app.rianstudio.norvel.companion.CreatedCompanionTask
import app.rianstudio.norvel.companion.Dialogue
import app.rianstudio.norvel.companion.DialogueChannel
import app.rianstudio.norvel.companion.DialogueFailure
import app.rianstudio.norvel.companion.DialogueUsage
import app.rianstudio.norvel.companion.Exchange
import app.rianstudio.norvel.companion.MAX_COMPANION_TASK_INSTRUCTION_BYTES
import app.rianstudio.norvel.companion.SavedCompanionNote

class CompanionChatTest {
    private val runner = InstrumentationRegistry.getInstrumentation()
    private val automation get() = runner.uiAutomation

    private fun node(match: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        fun visit(n: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (n == null || !n.isVisibleToUser) return null
            if (match(n)) return n
            for (i in 0 until n.childCount) visit(n.getChild(i))?.let { return it }
            return null
        }
        if (Build.VERSION.SDK_INT >= 33) automation.clearCache()
        return visit(automation.rootInActiveWindow)
    }

    private fun awaitNode(label: String, match: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo {
        val end = SystemClock.elapsedRealtime() + 8000
        do {
            node(match)?.let { return it }
            SystemClock.sleep(80)
        } while (SystemClock.elapsedRealtime() < end)
        error("Missing $label")
    }

    private fun visible(label: String) = awaitNode(label) {
        it.text?.toString() == label || it.contentDescription?.toString() == label
    }

    private fun awaitGone(label: String, match: (AccessibilityNodeInfo) -> Boolean) {
        val end = SystemClock.elapsedRealtime() + 4_000
        while (SystemClock.elapsedRealtime() < end) {
            if (node(match) == null) return
            SystemClock.sleep(80)
        }
        assertNull(node(match))
    }

    private fun clickable(label: String): AccessibilityNodeInfo =
        visible(label).let { n -> generateSequence(n) { it.parent }.first { it.isClickable } }

    private fun click(label: String) {
        val end = SystemClock.elapsedRealtime() + 8_000
        do {
            val target = node { n ->
                (n.text?.toString() == label || n.contentDescription?.toString() == label) &&
                    generateSequence(n) { it.parent }.firstOrNull { it.isClickable }?.isEnabled == true
            }?.let { n -> generateSequence(n) { it.parent }.firstOrNull { it.isClickable } }
            if (target != null && target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return
            SystemClock.sleep(80)
        } while (SystemClock.elapsedRealtime() < end)
        error("Failed to click $label")
    }

    private fun scrollForward(): Boolean {
        fun advance(n: AccessibilityNodeInfo?): Boolean {
            if (n == null || !n.isVisibleToUser) return false
            if (n.isScrollable && n.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) return true
            for (i in 0 until n.childCount) if (advance(n.getChild(i))) return true
            return false
        }
        return advance(automation.rootInActiveWindow)
    }

    private fun scrollVisible(label: String) {
        val end = SystemClock.elapsedRealtime() + 10_000
        while (SystemClock.elapsedRealtime() < end) {
            node { n -> n.text?.toString() == label || n.contentDescription?.toString() == label }?.let { return }
            scrollForward()
            SystemClock.sleep(150)
        }
        error("Missing $label after scrolling")
    }

    private fun scrollAndClick(label: String) {
        val end = SystemClock.elapsedRealtime() + 10_000
        while (SystemClock.elapsedRealtime() < end) {
            node { n ->
                (n.text?.toString() == label || n.contentDescription?.toString() == label) &&
                    generateSequence(n) { it.parent }.firstOrNull { it.isClickable }?.isEnabled == true
            }?.let { n ->
                val target = generateSequence(n) { it.parent }.first { it.isClickable }
                assertTrue(target.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                return
            }
            scrollForward()
            SystemClock.sleep(150)
        }
        error("Missing clickable $label after scrolling")
    }

    private fun type(text: String) {
        val field = awaitNode("composer") { it.isEditable && it.isEnabled }
        assertTrue(field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }))
    }

    @Test
    fun sendingInAFullConversationShowsTheNewReply() {
        val activity = runner.startActivitySync(
            Intent(runner.targetContext, ClientAccountActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as ClientAccountActivity
        val previous = (1..6).map {
            Exchange(UUID.randomUUID().toString(), "Old question $it", "Paragraph body.\n".repeat(12))
        }
        val host = object : DialogueChannel {
            override suspend fun read() = Dialogue(12, previous, true)
            override suspend fun verify() = Unit
            override suspend fun send(id: UUID, revision: Long, question: String, progress: (String) -> Unit): Dialogue {
                return Dialogue(14, previous.takeLast(1) + Exchange(id.toString(), question, "New answer is here."), true)
            }
            override suspend fun updateSummary(revision: Long, summary: String) = error("Unused in test")
            override suspend fun compress(revision: Long) = error("Unused in test")
        }
        try {
            runner.runOnMainSync { activity.setContent { RianTheme { CompanionChat { host } } } }
            click("Chat with Norvel")
            type("What should we talk about?")
            click("Send")
            visible("New answer is here.")
        } finally {
            runner.runOnMainSync { activity.finish() }
        }
    }

    @Test
    fun reopenSameConversationAndInterruptNextAnswer() {
        val ctx = runner.targetContext
        val activity = runner.startActivitySync(
            Intent(ctx, ClientAccountActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as ClientAccountActivity
        val finish = CompletableDeferred<Unit>()
        val fail = CompletableDeferred<Unit>()
        var state = Dialogue(0, emptyList(), true)
        val host = object : DialogueChannel {
            override suspend fun read() = state
            override suspend fun verify() = Unit
            override suspend fun send(id: UUID, revision: Long, question: String, progress: (String) -> Unit): Dialogue {
                assertEquals(state.revision, revision)
                progress("First paragraph.")
                if (question == "Second question") {
                    fail.await()
                    throw IOException()
                }
                finish.await()
                state = Dialogue(2, listOf(Exchange(id.toString(), question, "First paragraph. Full answer.")), true)
                return state
            }
            override suspend fun updateSummary(revision: Long, summary: String) = error("Unused in test")
            override suspend fun compress(revision: Long) = error("Unused in test")
        }
        try {
            runner.runOnMainSync { activity.setContent { RianTheme { CompanionChat { host } } } }
            click("Chat with Norvel")
            type("First question")
            click("Send")
            visible("First paragraph.")
            visible("Replying…")
            finish.complete(Unit)
            awaitGone("Replying…") { it.text?.toString() == "Replying…" }
            visible("First paragraph. Full answer.")
            click("Back")
            click("Chat with Norvel")
            visible("First question")
            type("Second question")
            click("Send")
            visible("First paragraph.")
            fail.complete(Unit)
            visible("Interrupted")
            visible("First paragraph. Full answer.")
        } finally {
            runner.runOnMainSync { activity.finish() }
        }
    }

    @Test
    fun retryInterruptedTurnReusesOriginalIdAndFreshRevision() {
        val activity = runner.startActivitySync(
            Intent(runner.targetContext, ClientAccountActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as ClientAccountActivity
        var state = Dialogue(0, emptyList(), true)
        val attempts = mutableListOf<Pair<UUID, Long>>()
        val host = object : DialogueChannel {
            override suspend fun read() = state
            override suspend fun verify() = Unit
            override suspend fun send(id: UUID, revision: Long, question: String, progress: (String) -> Unit): Dialogue {
                attempts += id to revision
                if (attempts.size == 1) {
                    withContext(Dispatchers.IO) { progress("First paragraph.") }
                    delay(120)
                    state = state.copy(revision = 1L)
                    throw IOException("network dropped")
                }
                assertEquals(attempts[0].first, id)
                assertEquals(1L, revision)
                val reply = "Full answer after retry."
                state = Dialogue(revision + 1, listOf(Exchange(id.toString(), question, reply)), true)
                return state
            }
            override suspend fun updateSummary(revision: Long, summary: String) = error("Unused in test")
            override suspend fun compress(revision: Long) = error("Unused in test")
        }
        try {
            runner.runOnMainSync { activity.setContent { RianTheme { CompanionChat { host } } } }
            click("Chat with Norvel")
            type("Will you remind me tomorrow morning?")
            click("Send")
            visible("Interrupted")
            visible("Retry")
            visible("Restore to Input")
            click("Retry")
            awaitGone("Interrupted") { it.text?.toString() == "Interrupted" }
            visible("Full answer after retry.")
            assertNull(node { it.text?.toString() == "Retry" })
            assertEquals(2, attempts.size)
            assertEquals(attempts[0].first, attempts[1].first)
            assertEquals(0L, attempts[0].second)
            assertEquals(1L, attempts[1].second)
        } finally {
            runner.runOnMainSync { activity.finish() }
        }
    }

    @Test
    fun retryReconcilesLateHostCommitWithoutDoubleGeneration() {
        val activity = runner.startActivitySync(
            Intent(runner.targetContext, ClientAccountActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as ClientAccountActivity
        var readCalls = 0
        var modelCalls = 0
        var committed = Dialogue(0, emptyList(), true)
        val attemptIds = mutableListOf<UUID>()
        val host = object : DialogueChannel {
            override suspend fun read(): Dialogue {
                readCalls++
                return if (readCalls <= 2) Dialogue(if (readCalls == 1) 0 else 1, emptyList(), true) else committed
            }

            override suspend fun verify() = Unit

            override suspend fun send(id: UUID, revision: Long, question: String, progress: (String) -> Unit): Dialogue {
                attemptIds += id
                if (attemptIds.size == 1) {
                    modelCalls++
                    committed = Dialogue(2, listOf(Exchange(id.toString(), question, "Host committed reply late.")), true)
                    throw IOException("reply lost")
                }
                assertEquals(attemptIds[0], id)
                assertEquals(1L, revision)
                return committed
            }

            override suspend fun updateSummary(revision: Long, summary: String) = error("Unused in test")
            override suspend fun compress(revision: Long) = error("Unused in test")
        }
        try {
            runner.runOnMainSync { activity.setContent { RianTheme { CompanionChat { host } } } }
            click("Chat with Norvel")
            type("Help me note Wednesday's meeting")
            click("Send")
            visible("Did not receive a complete reply. Host conversation has been synced.")
            visible("Interrupted")
            click("Retry")
            awaitGone("Interrupted") { it.text?.toString() == "Interrupted" }
            visible("Host committed reply late.")
            assertEquals(1, modelCalls)
        } finally {
            runner.runOnMainSync { activity.finish() }
        }
    }

    @Test
    fun stopDuringGenerationAndRestoreDraftAndOverLimitNotice() {
        val activity = runner.startActivitySync(
            Intent(runner.targetContext, ClientAccountActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as ClientAccountActivity
        val hold = CompletableDeferred<Unit>()
        var state = Dialogue(0, emptyList(), true)
        var stoppedFirst = false
        val host = object : DialogueChannel {
            override suspend fun read() = state
            override suspend fun verify() = Unit
            override suspend fun send(id: UUID, revision: Long, question: String, progress: (String) -> Unit): Dialogue {
                if (!stoppedFirst) {
                    stoppedFirst = true
                    state = state.copy(revision = 1L)
                    progress("Thinking")
                    hold.await()
                }
                val answer = "A walk sounds good, remember to bring water."
                state = Dialogue(revision + 1, listOf(Exchange(id.toString(), question, answer)), true)
                return state
            }
            override suspend fun updateSummary(revision: Long, summary: String) = error("Unused in test")
            override suspend fun compress(revision: Long) = error("Unused in test")
        }
        try {
            runner.runOnMainSync { activity.setContent { RianTheme { CompanionChat { host } } } }
            click("Chat with Norvel")
            visible("No recent messages yet. Send a message to start chatting with Norvel on this host.")
            type("\u6d4b".repeat(683))
            visible("Message cannot exceed 2,048 bytes.")
            assertFalse(clickable("Send").isEnabled)
            type("Going for a walk tonight?")
            click("Send")
            visible("Replying…")
            visible("Stop")
            click("Stop")
            visible("Stopped receiving. Any sent message may still be processed in the cloud; you can retry or edit it in the input box.")
            visible("Interrupted")
            click("Restore to Input")
            awaitNode("restored draft") {
                it.isEditable && it.text?.toString() == "Going for a walk tonight?"
            }
            assertNull(node { it.text?.toString() == "Interrupted" })
            click("Send")
            awaitGone("Replying…") { it.text?.toString() == "Replying…" }
            visible("A walk sounds good, remember to bring water.")
        } finally {
            hold.cancel()
            runner.runOnMainSync { activity.finish() }
        }
    }

    @Test
    fun viewAndCorrectCompanionSummaryWithConflictAndLengthCheck() {
        val activity = runner.startActivitySync(
            Intent(runner.targetContext, ClientAccountActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as ClientAccountActivity
        val initialTurns = listOf(Exchange(UUID.randomUUID().toString(), "What's for lunch?", "Tomato egg noodles."))
        var state = Dialogue(14L, initialTurns, enabled = false, summary = "Old summary: reply on Friday.")
        val updateAttempts = mutableListOf<Pair<Long, String>>()
        val host = object : DialogueChannel {
            override suspend fun read() = state
            override suspend fun verify() = Unit
            override suspend fun send(id: UUID, revision: Long, question: String, progress: (String) -> Unit) =
                error("Unused in test")

            override suspend fun updateSummary(revision: Long, summary: String): Dialogue {
                updateAttempts += revision to summary
                if (updateAttempts.size == 1) {
                    state = state.copy(revision = 15L, summary = "Background-compressed synced content")
                    throw IOException("conflict")
                }
                assertEquals(15L, revision)
                assertEquals("New summary: moved Acme client reply to next Monday.", summary)
                state = state.copy(revision = 16L, summary = summary)
                return state
            }

            override suspend fun compress(revision: Long) = error("Unused in test")
        }
        try {
            runner.runOnMainSync { activity.setContent { RianTheme { CompanionChat { host } } } }
            click("Chat with Norvel")
            visible("Enable cloud chat on the host account page to send messages.")
            click("Shared Memory")
            visible("Old summary: reply on Friday.")
            visible("Enable cloud chat on the host account page to compress 1 recent turn into Shared Memory.")
            assertFalse(clickable("Compress Recent Chat").isEnabled)
            click("Edit Summary")
            type("\u6d4b".repeat(1366))
            visible("Summary cannot exceed 4,096 bytes.")
            assertFalse(clickable("Save Summary").isEnabled)
            type("New summary: moved Acme client reply to next Monday.")
            click("Save Summary")
            visible("Summary was not saved. Latest host state synced; review and retry.")
            click("Save Summary")
            visible("Summary saved.")
            visible("New summary: moved Acme client reply to next Monday.")
            assertEquals(2, updateAttempts.size)
            assertEquals(14L, updateAttempts[0].first)
            assertEquals(15L, updateAttempts[1].first)
            click("Back to Chat")
            visible("Tomato egg noodles.")
        } finally {
            runner.runOnMainSync { activity.finish() }
        }
    }

    @Test
    fun compressOnDemandFromSummaryPanelAndReconcileLostReply() {
        val activity = runner.startActivitySync(
            Intent(runner.targetContext, ClientAccountActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as ClientAccountActivity
        val turns = listOf(
            Exchange(UUID.randomUUID().toString(), "Reply to Acme client on Friday", "Okay, keeping Friday for now."),
            Exchange(UUID.randomUUID().toString(), "Move reply to next Monday", "Understood, moved to next Monday."),
        )
        var state = Dialogue(4L, turns, enabled = true, summary = "Morning to-dos.")
        var compressCalls = 0
        val host = object : DialogueChannel {
            override suspend fun read() = state
            override suspend fun verify() = Unit
            override suspend fun send(id: UUID, revision: Long, question: String, progress: (String) -> Unit) =
                error("Unused in test")

            override suspend fun updateSummary(revision: Long, summary: String) = error("Unused in test")

            override suspend fun compress(revision: Long): Dialogue {
                compressCalls++
                assertEquals(4L, revision)
                state = Dialogue(6L, emptyList(), enabled = true, summary = "Merged summary: moved Acme client reply to next Monday.")
                throw IOException("reply lost")
            }
        }
        try {
            runner.runOnMainSync { activity.setContent { RianTheme { CompanionChat { host } } } }
            click("Chat with Norvel")
            click("Shared Memory")
            visible("2 recent turns ready to merge into Shared Memory (uses cloud inference).")
            click("Compress Recent Chat")
            visible("Compress recent chat into Shared Memory?")
            click("Cancel")
            assertEquals(0, compressCalls)
            click("Compress Recent Chat")
            visible("Compress recent chat into Shared Memory?")
            click("Compress")
            visible("Host completed compression and synced the latest summary.")
            visible("Merged summary: moved Acme client reply to next Monday.")
            visible("No recent chat turns to compress.")
            assertFalse(clickable("Compress Recent Chat").isEnabled)
            assertEquals(1, compressCalls)
            click("Back to Chat")
            visible("Earlier conversations are archived in Shared Memory. Send a message to pick up where you left off.")
        } finally {
            runner.runOnMainSync { activity.finish() }
        }
    }

    @Test
    fun structuredDialogueFailuresShowActionableReasonAndClearOnLock() {
        val activity = runner.startActivitySync(
            Intent(runner.targetContext, ClientAccountActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as ClientAccountActivity
        val turns = listOf(Exchange(UUID.randomUUID().toString(), "What's for dinner?", "Tomato egg noodles."))
        val state = Dialogue(3L, turns, enabled = true, summary = "Lunch plans.")
        var sendAttempts = 0
        val host = object : DialogueChannel {
            override suspend fun read() = state
            override suspend fun verify() = Unit
            override suspend fun send(id: UUID, revision: Long, question: String, progress: (String) -> Unit): Dialogue {
                sendAttempts++
                if (sendAttempts == 1) throw DialogueFailure("MODEL_AUTHENTICATION")
                throw DialogueFailure("DEVICE_LOCKED")
            }

            override suspend fun updateSummary(revision: Long, summary: String) = error("Unused in test")

            override suspend fun compress(revision: Long): Dialogue {
                throw DialogueFailure("CONVERSATION_BUSY")
            }
        }
        try {
            runner.runOnMainSync { activity.setContent { RianTheme { CompanionChat { host } } } }
            click("Chat with Norvel")
            visible("Tomato egg noodles.")
            type("Walk tonight")
            click("Send")
            visible("The host's cloud model API key is invalid. Re-enable it on the host with a valid key.")
            click("Shared Memory")
            click("Compress Recent Chat")
            click("Compress")
            visible("Host is busy processing this conversation. Try again shortly.")
            click("Back to Chat")
            visible("Tomato egg noodles.")
            type("Try another line")
            click("Send")
            visible("Host is locked. Unlock the host device and tap Refresh.")
            assertNull(node { it.text?.toString() == "Tomato egg noodles." })
        } finally {
            runner.runOnMainSync { activity.finish() }
        }
    }

    @Test
    fun providerLabelAndUsageDisplayAndClearOnRefreshFailureAndStop() {
        val activity = runner.startActivitySync(
            Intent(runner.targetContext, ClientAccountActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as ClientAccountActivity
        val provider = "Google AI Studio (gemini-3.8-flash)"
        var state = Dialogue(0L, emptyList(), enabled = true, providerLabel = provider)
        var failNextSend = false
        val holdSend = CompletableDeferred<Unit>()
        var blockSend = false
        val host = object : DialogueChannel {
            override suspend fun read() = state
            override suspend fun verify() = Unit
            override suspend fun send(id: UUID, revision: Long, question: String, progress: (String) -> Unit): Dialogue {
                if (failNextSend) {
                    failNextSend = false
                    throw DialogueFailure("MODEL_TIMEOUT")
                }
                if (blockSend) {
                    blockSend = false
                    progress("Halfway answer")
                    holdSend.await()
                }
                state = Dialogue(
                    revision = revision + 2,
                    recent = state.recent + Exchange(id.toString(), question, "Okay, noted."),
                    enabled = true,
                    summary = state.summary,
                    providerLabel = provider,
                    lastUsage = DialogueUsage(120, 28, 40),
                )
                return state
            }

            override suspend fun updateSummary(revision: Long, summary: String) = error("Unused in test")

            override suspend fun compress(revision: Long): Dialogue {
                state = Dialogue(
                    revision = revision + 2,
                    recent = emptyList(),
                    enabled = true,
                    summary = "Compressed to Monday reply.",
                    providerLabel = provider,
                    lastUsage = DialogueUsage(300, 55, null),
                )
                return state
            }
        }
        try {
            runner.runOnMainSync { activity.setContent { RianTheme { CompanionChat { host } } } }
            click("Chat with Norvel")
            visible("Hi, I'm Norvel")
            assertNull(node { it.text?.toString()?.contains("Active cloud model:") == true })

            type("Reply to Acme client on Friday")
            click("Send")
            visible("Okay, noted.")
            assertNull(node { it.text?.toString()?.contains("Usage ·") == true })

            click("Refresh")
            visible("Okay, noted.")

            failNextSend = true
            type("Trigger timeout failure")
            click("Send")
            visible("Timed out waiting for the cloud model. You can retry or try again later.")

            blockSend = true
            type("Trigger manual stop")
            click("Send")
            visible("Stop")
            click("Stop")
            visible("Interrupted")
            click("Restore to Input")

            click("Shared Memory")
            visible("Active cloud model: $provider")
            click("Compress Recent Chat")
            visible("Compress recent chat into Shared Memory?")
            awaitNode("dialog with provider name") { it.text?.toString()?.contains(provider) == true }
            click("Compress")
            visible("Recent chat compressed into Shared Memory.")
            visible("Usage · Input 300, Output 55 tokens")

            click("Refresh")
            click("Shared Memory")
            awaitGone("Usage ·") { it.text?.toString()?.contains("Usage ·") == true }
        } finally {
            holdSend.cancel()
            runner.runOnMainSync { activity.finish() }
        }
    }

    @Test
    fun saveChatTurnAsNoteSupportsSourceSwitchLengthCheckIdempotentRetryAndLockClear() {
        val activity = runner.startActivitySync(
            Intent(runner.targetContext, ClientAccountActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as ClientAccountActivity
        val turns = listOf(Exchange(UUID.randomUUID().toString(), "Sapphire material arrives at Dock 4 next Tuesday morning", "Okay, noted Dock 4 for Tuesday morning."))
        val state = Dialogue(2L, turns, enabled = true, summary = "Morning to-dos.")
        var prepareCalls = 0
        val commitRequests = mutableListOf<Pair<String, String>>()
        val preparedId = "11111111-2222-4333-8444-555555555555"
        var commitMode = "io_fail_once"
        val host = object : DialogueChannel {
            override val supportsSaveNote = true
            override suspend fun read() = state
            override suspend fun verify() = Unit
            override suspend fun send(id: UUID, revision: Long, question: String, progress: (String) -> Unit) =
                error("Unused in test")

            override suspend fun updateSummary(revision: Long, summary: String) = error("Unused in test")
            override suspend fun compress(revision: Long) = error("Unused in test")

            override suspend fun prepareSaveNote(): String {
                prepareCalls++
                return preparedId
            }

            override suspend fun commitSaveNote(requestId: String, content: String): SavedCompanionNote {
                commitRequests += requestId to content
                return when (commitMode) {
                    "io_fail_once" -> {
                        commitMode = "ok"
                        throw IOException("receipt lost")
                    }
                    "locked" -> throw DialogueFailure("DEVICE_LOCKED")
                    else -> SavedCompanionNote("abcdef12-3456-4789-8000-000000000000", 1)
                }
            }
        }
        try {
            runner.runOnMainSync { activity.setContent { RianTheme { CompanionChat { host } } } }
            click("Chat with Norvel")
            visible("Sapphire material arrives at Dock 4 next Tuesday morning")

            click("Save as Note")
            visible("Save as Encrypted Note?")
            awaitNode("pre-filled question note") { it.isEditable && it.text?.toString() == "Sapphire material arrives at Dock 4 next Tuesday morning" }

            click("Norvel's reply")
            awaitNode("switched answer note") { it.isEditable && it.text?.toString() == "Okay, noted Dock 4 for Tuesday morning." }

            type("\u6d4b".repeat(1366))
            visible("Note cannot exceed 4,096 bytes.")
            assertFalse(clickable("Save").isEnabled)

            click("My message")
            type("Verified note: receive sapphire material at Dock 4 Tuesday morning")
            click("Save")
            visible("No save confirmation received. Tap Retry Save to verify without duplicating.")
            click("Retry Save")

            visible("Saved as encrypted note (ID abcdef12).")
            assertEquals(1, prepareCalls)
            assertEquals(2, commitRequests.size)
            assertEquals(preparedId, commitRequests[0].first)
            assertEquals(preparedId, commitRequests[1].first)
            assertEquals("Verified note: receive sapphire material at Dock 4 Tuesday morning", commitRequests[0].second)
            assertEquals(commitRequests[0].second, commitRequests[1].second)

            commitMode = "locked"
            click("Save as Note")
            visible("Save as Encrypted Note?")
            click("Save")
            visible("Host is locked. Unlock the host device and tap Refresh.")
            assertNull(node { it.text?.toString() == "Save as Encrypted Note?" })
            assertNull(node { it.text?.toString() == "Sapphire material arrives at Dock 4 next Tuesday morning" })
        } finally {
            runner.runOnMainSync { activity.finish() }
        }
    }

    @Test
    fun readAloudControlsToggleSwitchAutoStopAndErrorState() {
        val activity = runner.startActivitySync(
            Intent(runner.targetContext, ClientAccountActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as ClientAccountActivity
        val turn1 = Exchange("turn-1", "First message", "1. Living room downlight costs 12.50. Any spare bulbs?")
        val turn2 = Exchange("turn-2", "Second message", "Okay, no new orders before Friday.")
        var turns = listOf(turn1, turn2)
        val speakCalls = mutableListOf<Pair<String, String>>()
        val stopNotices = mutableListOf<String>()
        var released = false
        var failNextSpeak = false
        val speaker = object : CompanionSpeaker {
            override var state by mutableStateOf(CompanionSpeechState())
                private set

            override fun speak(turnId: String, text: String) {
                speakCalls += turnId to text
                if (failNextSpeak) {
                    failNextSpeak = false
                    state = CompanionSpeechState(
                        notice = "No offline speech pack installed on this device; read-aloud is unavailable.",
                        isError = true,
                    )
                    return
                }
                state = CompanionSpeechState(
                    turnId = turnId,
                    phase = CompanionSpeechPhase.READING,
                    notice = "Reading aloud offline…",
                    isError = false,
                )
            }

            override fun stop(notice: String) {
                stopNotices += notice
                state = CompanionSpeechState(notice = notice, isError = false)
            }

            override fun release() {
                released = true
                state = CompanionSpeechState()
            }
        }
        val host = object : DialogueChannel {
            override val supportsSaveNote = true
            override suspend fun read() = Dialogue(4L, turns, enabled = true, summary = "Shared Memory summary.")
            override suspend fun verify() = Unit
            override suspend fun send(id: UUID, revision: Long, question: String, progress: (String) -> Unit): Dialogue {
                turns = turns + Exchange(id.toString(), question, "Third answer.")
                return Dialogue(revision + 2, turns, enabled = true, summary = "Shared Memory summary.")
            }
            override suspend fun updateSummary(revision: Long, summary: String) = error("Unused in test")
            override suspend fun compress(revision: Long) = error("Unused in test")
        }
        try {
            runner.runOnMainSync {
                activity.setContent {
                    RianTheme {
                        CompanionChat(speakerFactory = { _, _ -> speaker }) { host }
                    }
                }
            }
            click("Chat with Norvel")
            awaitNode("turn1 body") { it.text?.toString()?.contains("Living room downlight costs 12.50. Any spare bulbs?") == true }
            visible(turn2.answer)

            // 1. Start reading and toggle stop via inline button.
            click("Read Aloud")
            visible("Reading aloud offline…")
            visible("Stop Reading")
            assertEquals(1, speakCalls.size)
            val firstRead = speakCalls.single()
            click("Stop Reading")
            visible("Reading stopped.")
            assertNull(node { it.text?.toString() == "Stop Reading" })

            // 2. Start reading first turn again, then switch directly to the other turn.
            click("Read Aloud")
            visible("Stop Reading")
            click("Read Aloud")
            assertEquals(3, speakCalls.size)
            assertFalse(speakCalls.last().first == firstRead.first)
            val secondExpected = if (firstRead.first == turn1.id) turn2 else turn1
            assertEquals(secondExpected.id to secondExpected.answer, speakCalls.last())
            visible("Reading aloud offline…")

            // 3. Stop via bottom composer button.
            click("Stop Reading")
            visible("Reading stopped.")
            assertFalse(speaker.state.active)

            // 4. Opening summary stops playback.
            click("Read Aloud")
            visible("Stop Reading")
            click("Shared Memory")
            visible("Shared Memory summary.")
            assertFalse(speaker.state.active)
            click("Back to Chat")

            // 5. Opening save-note stops playback.
            click("Read Aloud")
            visible("Stop Reading")
            click("Save as Note")
            visible("Save as Encrypted Note?")
            assertFalse(speaker.state.active)
            click("Cancel")

            // 6. Refresh stops playback.
            click("Read Aloud")
            visible("Stop Reading")
            click("Refresh")
            visible(turn2.answer)
            assertFalse(speaker.state.active)

            // 7. Sending a new message stops playback cleanly.
            click("Read Aloud")
            visible("Stop Reading")
            type("Going for a walk after dinner?")
            click("Send")
            visible("Third answer.")
            assertFalse(speaker.state.active)

            // 8. Missing offline Mandarin voice reports error cleanly and refresh clears notice.
            failNextSpeak = true
            click("Read Aloud")
            visible("No offline speech pack installed on this device; read-aloud is unavailable.")
            assertFalse(speaker.state.active)
            click("Refresh")
            awaitGone("speech error notice") { it.text?.toString() == "No offline speech pack installed on this device; read-aloud is unavailable." }

            // 9. Closing chat dialog releases speaker.
            click("Back")
            awaitNode("reopened launcher button") { it.text?.toString() == "Chat with Norvel" }
            assertTrue(released)
        } finally {
            runner.runOnMainSync { activity.finish() }
        }
    }

    @Test
    fun markdownRenderingFormatsTextWithoutRawMarkersAndBlocksUntrustedLinks() {
        val ctx = runner.targetContext
        val activity = runner.startActivitySync(
            Intent(ctx, ClientAccountActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as ClientAccountActivity
        val mdTurn = Exchange(
            id = "md-1",
            question = "Show me the schedule summary",
            answer = "## Progress Summary\n\n- **Key findings** verified\n- Verification `code-token`\n- [Untrusted link](https://example.invalid)",
        )
        val host = object : DialogueChannel {
            override suspend fun read() = Dialogue(
                revision = 2,
                recent = listOf(mdTurn),
                enabled = true,
                summary = "**Summary highlight** saved",
            )
            override suspend fun verify() = Unit
            override suspend fun send(id: UUID, revision: Long, question: String, progress: (String) -> Unit) = error("Unused")
            override suspend fun updateSummary(revision: Long, summary: String) = error("Unused")
            override suspend fun compress(revision: Long) = error("Unused")
        }
        try {
            runner.runOnMainSync { activity.setContent { RianTheme { CompanionChat { host } } } }
            click("Chat with Norvel")
            awaitNode("heading") { it.text?.toString()?.contains("Progress Summary") == true }
            awaitNode("bold item") { it.text?.toString()?.contains("Key findings verified") == true }
            awaitNode("code token") { it.text?.toString()?.contains("code-token") == true }
            val linkNode = awaitNode("link text") { it.text?.toString()?.contains("Untrusted link") == true }
            assertNull(node { it.text?.toString()?.contains("**") == true })
            linkNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            SystemClock.sleep(300)
            // Untrusted link must stay inside the app via NoOpUriHandler.
            awaitNode("heading") { it.text?.toString()?.contains("Progress Summary") == true }

            click("Shared Memory")
            awaitNode("rendered summary") { it.text?.toString()?.contains("Summary highlight saved") == true }
            assertNull(node { it.text?.toString()?.contains("**") == true })
            click("Back to Chat")
            awaitNode("heading") { it.text?.toString()?.contains("Progress Summary") == true }
        } finally {
            runner.runOnMainSync { activity.finish() }
        }
    }

    @Test
    fun switchingHostProviderPreservesHistoryAndShowsInheritanceNotice() {
        val ctx = runner.targetContext
        val activity = runner.startActivitySync(
            Intent(ctx, ClientAccountActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as ClientAccountActivity
        var providerLabel = "DeepSeek (deepseek-flash)"
        val turn1 = Exchange("t-switch-1", "When should we reply this weekend?", "Originally Friday, noted for now.")
        var current = Dialogue(
            revision = 2L,
            recent = listOf(turn1),
            enabled = true,
            summary = "## Current Commitments\nReply to emails Monday morning.",
            providerLabel = providerLabel,
        )
        var reloadTrigger by mutableStateOf(0)
        val channel = object : DialogueChannel {
            override suspend fun read() = current.copy(providerLabel = providerLabel)
            override suspend fun verify() = Unit
            override suspend fun send(id: UUID, revision: Long, question: String, progress: (String) -> Unit): Dialogue {
                val updated = current.copy(
                    revision = revision + 2L,
                    recent = current.recent + Exchange(id.toString(), question, "New model continuing chat."),
                    providerLabel = providerLabel,
                )
                current = updated
                return updated
            }
            override suspend fun updateSummary(revision: Long, summary: String) = current
            override suspend fun compress(revision: Long) = current
        }
        try {
            runner.runOnMainSync {
                activity.setContent {
                    RianTheme {
                        CompanionChatPane(
                            connect = { channel },
                            reloadSignal = reloadTrigger,
                        )
                    }
                }
            }
            visible("Originally Friday, noted for now.")
            click("Shared Memory")
            scrollVisible("Active cloud model: DeepSeek (deepseek-flash)")
            scrollAndClick("Back to Chat")

            providerLabel = "Google AI Studio (gemini-3.8-flash)"
            runner.runOnMainSync { reloadTrigger++ }

            visible("Switched to Google AI Studio (gemini-3.8-flash). Continuing the same conversation with all memories preserved.")
            visible("Originally Friday, noted for now.")
            click("Shared Memory")
            scrollVisible("Active cloud model: Google AI Studio (gemini-3.8-flash)")
        } finally {
            runner.runOnMainSync { activity.finish() }
        }
    }

    @Test
    fun structuredProfileCardsSectionedEditAndTurnTimestamps() {
        val ctx = runner.targetContext
        val activity = runner.startActivitySync(
            Intent(ctx, ClientAccountActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as ClientAccountActivity
        val now = System.currentTimeMillis()
        var current = Dialogue(
            revision = 1L,
            recent = listOf(Exchange(UUID.randomUUID().toString(), "Good morning, having an Americano today.", "Good morning, noted your black Americano.", at = now)),
            enabled = true,
            summary = "",
            providerLabel = "DeepSeek (deepseek-flash)",
        )
        val channel = object : DialogueChannel {
            override suspend fun read() = current
            override suspend fun verify() = Unit
            override suspend fun send(id: UUID, revision: Long, question: String, progress: (String) -> Unit) =
                error("Unused in test")
            override suspend fun updateSummary(revision: Long, summary: String): Dialogue {
                assertEquals(current.revision, revision)
                current = current.copy(revision = revision + 1L, summary = summary)
                return current
            }
            override suspend fun compress(revision: Long) = error("Unused in test")
        }

        fun editableNodes(): List<AccessibilityNodeInfo> {
            val found = mutableListOf<AccessibilityNodeInfo>()
            fun visit(n: AccessibilityNodeInfo?) {
                if (n == null || !n.isVisibleToUser) return
                if (n.isEditable && n.isEnabled) found += n
                for (i in 0 until n.childCount) visit(n.getChild(i))
            }
            if (Build.VERSION.SDK_INT >= 33) automation.clearCache()
            visit(automation.rootInActiveWindow)
            return found
        }

        fun scrollUntilVisible(label: String, forward: Boolean = true) {
            val action = if (forward) {
                AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            } else {
                AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            }
            repeat(4) {
                if (node { it.text?.toString() == label } != null) return
                val container = node { it.isScrollable } ?: return@repeat
                container.performAction(action)
                SystemClock.sleep(150)
            }
        }

        try {
            runner.runOnMainSync {
                activity.setContent { RianTheme { CompanionChatPane(connect = { channel }) } }
            }
            visible("Good morning, noted your black Americano.")
            awaitNode("today timestamp") { it.text?.toString()?.startsWith("Today ") == true }

            click("Shared Memory")
            awaitNode("window metric") { it.text?.toString()?.startsWith("Short-term window: 1 / 6 turns") == true }
            awaitNode("summary metric") { it.text?.toString() == "Long-term profile: 0 / 4,096 bytes" }

            click("Edit Summary")
            visible("Sections")
            visible("Raw Markdown")
            awaitNode("four section fields") {
                editableNodes().size >= 2
            }
            val fields = editableNodes()
            assertTrue(fields[0].performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "Call me Alex, likes black Americano.")
            }))
            assertTrue(fields[1].performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "Direct and concise replies.")
            }))

            click("Raw Markdown")
            awaitNode("raw markdown field") {
                val raw = it.text?.toString().orEmpty()
                it.isEditable && "## About You" in raw && "## Rapport" in raw
            }
            click("Sections")
            awaitNode("sectioned round-trip") {
                it.isEditable && it.text?.toString() == "Call me Alex, likes black Americano."
            }

            scrollUntilVisible("Save Summary", forward = true)
            click("Save Summary")
            scrollUntilVisible("Summary saved.", forward = false)
            visible("Summary saved.")
            visible("About You")
            visible("Call me Alex, likes black Americano.")
            visible("Rapport")
            visible("Direct and concise replies.")
            assertTrue(current.summary.contains("## About You"))
            assertTrue(current.summary.contains("## Rapport"))
        } finally {
            runner.runOnMainSync { activity.finish() }
        }
    }

    @Test
    fun explicitNoteReferencesAttachPreviewSendAndHandleStaleRevision() {
        val ctx = runner.targetContext
        val activity = runner.startActivitySync(
            Intent(ctx, ClientAccountActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as ClientAccountActivity
        val note1 = CompanionReferenceCandidate("m-ref-1", 1, "Living room downlight is 25 each, need 8.", related = false)
        val note2 = CompanionReferenceCandidate("m-ref-2", 2, "Balcony light order cancelled.", related = true)
        var current = Dialogue(revision = 0L, recent = emptyList(), enabled = true, supportsReferences = true)
        val recordedSends = mutableListOf<List<CompanionNoteRef>>()
        var failFirstRefSend = true
        val channel = object : DialogueChannel {
            override val supportsReferenceNotes = true
            override suspend fun read() = current
            override suspend fun verify() = Unit
            override suspend fun searchReferences(query: String): List<CompanionReferenceCandidate> =
                if (query.isBlank()) listOf(note1, note2) else listOf(note1, note2).filter { query in it.excerpt }
            override suspend fun readReference(memoryId: String): CompanionReferenceDetail = when (memoryId) {
                note1.memoryId -> CompanionReferenceDetail(note1.memoryId, note1.revision, note1.excerpt, "device")
                else -> CompanionReferenceDetail(note2.memoryId, note2.revision, note2.excerpt, "client")
            }
            override suspend fun send(id: UUID, revision: Long, question: String, progress: (String) -> Unit) =
                sendWithReferences(id, revision, question, emptyList(), progress)
            override suspend fun sendWithReferences(
                id: UUID,
                revision: Long,
                question: String,
                references: List<CompanionNoteRef>,
                progress: (String) -> Unit,
            ): Dialogue {
                recordedSends += references
                if (references.isNotEmpty() && failFirstRefSend) {
                    failFirstRefSend = false
                    throw DialogueFailure("REFERENCE_STALE")
                }
                val answer = if (references.isNotEmpty()) "Verified 8 downlights for 200 total." else "Normal everyday reply."
                current = current.copy(
                    revision = revision + 2L,
                    recent = current.recent + Exchange(id.toString(), question, answer),
                )
                return current
            }
            override suspend fun updateSummary(revision: Long, summary: String) = error("Unused")
            override suspend fun compress(revision: Long) = error("Unused")
        }

        try {
            runner.runOnMainSync {
                activity.setContent { RianTheme { CompanionChatPane(connect = { channel }) } }
            }
            val moreButton = awaitNode("More options") { n ->
                n.contentDescription?.toString() == "More options" &&
                    generateSequence(n) { it.parent }.firstOrNull { it.isClickable }?.isEnabled == true
            }.let { n -> generateSequence(n) { it.parent }.first { it.isClickable } }
            assertTrue(moreButton.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            visible("Cite Notes")
            click("Cite Notes")
            visible("Cite Encrypted Notes")
            visible("Living room downlight is 25 each, need 8.")
            type("downlight")
            click("Search")
            awaitGone("filtered away note2") { it.text?.toString() == "Balcony light order cancelled." }

            val box = awaitNode("candidate checkbox") { it.isCheckable && it.isEnabled }
            assertTrue(box.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            awaitNode("picked metric") { it.text?.toString()?.startsWith("Selected 1 / 3") == true }
            click("Attach Selected")

            awaitNode("attached banner") { it.text?.toString()?.startsWith("1 encrypted note attached") == true }
            visible("Clear")

            type("Compare this quote")
            click("Send")
            visible("A selected encrypted note was modified or deleted, so nothing was sent. Reopen \"Cite Notes\" to review or clear your selection.")
            awaitNode("restored draft") { it.isEditable && it.text?.toString() == "Compare this quote" }
            awaitNode("retained attachment") { it.text?.toString()?.startsWith("1 encrypted note attached") == true }

            click("Send")
            visible("Verified 8 downlights for 200 total.")
            awaitGone("cleared attachment after send") { it.text?.toString()?.startsWith("1 encrypted note attached") == true }

            type("Walk later tonight?")
            click("Send")
            visible("Normal everyday reply.")

            assertEquals(3, recordedSends.size)
            assertEquals(listOf(CompanionNoteRef("m-ref-1", 1)), recordedSends[0])
            assertEquals(listOf(CompanionNoteRef("m-ref-1", 1)), recordedSends[1])
            assertEquals(emptyList<CompanionNoteRef>(), recordedSends[2])
        } finally {
            runner.runOnMainSync { activity.finish() }
        }
    }

    @Test
    fun dueReviewBannerAndRetryAfterCountdownDisplayAndClearOnRetry() {
        val ctx = runner.targetContext
        val activity = runner.startActivitySync(
            Intent(ctx, ClientAccountActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as ClientAccountActivity
        var openedReviews = false
        var sendAttempts = 0
        var state = Dialogue(revision = 0L, recent = emptyList(), enabled = true, dueReviewCount = 2)
        val channel = object : DialogueChannel {
            override suspend fun read() = state
            override suspend fun verify() = Unit
            override suspend fun send(id: UUID, revision: Long, question: String, progress: (String) -> Unit): Dialogue {
                sendAttempts++
                if (sendAttempts == 1) {
                    throw DialogueFailure("MODEL_RATE_LIMIT", retryAfterSeconds = 30)
                }
                state = Dialogue(
                    revision = revision + 2L,
                    recent = listOf(Exchange(id.toString(), question, "Normal reply after rate limit lifted.")),
                    enabled = true,
                    dueReviewCount = 2,
                )
                return state
            }
            override suspend fun updateSummary(revision: Long, summary: String) = error("Unused")
            override suspend fun compress(revision: Long) = error("Unused")
        }
        try {
            runner.runOnMainSync {
                activity.setContent {
                    RianTheme {
                        CompanionChatPane(
                            connect = { channel },
                            onOpenDueReviews = { openedReviews = true },
                        )
                    }
                }
            }
            visible("2 review reminders due")
            click("Review Now")
            assertTrue(openedReviews)

            type("Afternoon email review")
            click("Send")
            visible("Cloud model rate limit reached. Try again in about 30 s.")
            awaitNode("countdown advisory") { it.text?.toString()?.startsWith("Try again in ") == true }
            SystemClock.sleep(1_300)
            // Must never auto-retry a billable call.
            assertEquals(1, sendAttempts)

            click("Retry")
            visible("Normal reply after rate limit lifted.")
            awaitGone("cleared countdown") { it.text?.toString()?.startsWith("Try again in ") == true }
            assertEquals(2, sendAttempts)
        } finally {
            runner.runOnMainSync { activity.finish() }
        }
    }

    @Test
    fun saveNoteConvertToTaskWithReminderRetryAndOpenDetail() {
        val ctx = runner.targetContext
        val activity = runner.startActivitySync(
            Intent(ctx, ClientAccountActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as ClientAccountActivity
        val taskIds = mutableListOf<UUID>()
        val reminderCalls = mutableListOf<Pair<UUID, Long>>()
        var openedTaskId: String? = null
        val channel = object : DialogueChannel {
            override val supportsSaveNote = true
            override val supportsCreateTask = true
            override suspend fun read() = Dialogue(
                revision = 4L,
                recent = listOf(Exchange("t-task-1", "Organize Acme contract quote tomorrow morning", "Got it, noted for tomorrow morning.")),
                enabled = true,
            )
            override suspend fun verify() = Unit
            override suspend fun send(id: UUID, revision: Long, question: String, progress: (String) -> Unit) = read()
            override suspend fun updateSummary(revision: Long, summary: String) = read()
            override suspend fun compress(revision: Long) = read()
            override suspend fun prepareSaveNote() = "req-client-note-1"
            override suspend fun commitSaveNote(requestId: String, content: String): SavedCompanionNote {
                assertEquals("req-client-note-1", requestId)
                return SavedCompanionNote("22222222-2222-4222-8222-222222222222", 1)
            }
            override suspend fun createTaskFromNote(
                taskId: UUID,
                instruction: String,
                note: CompanionNoteRef,
            ): CreatedCompanionTask {
                taskIds += taskId
                if (taskIds.size == 1) throw IOException("network-drop-on-create")
                return CreatedCompanionTask(taskId.toString(), 1)
            }
            override suspend fun setTaskReminder(
                taskId: String,
                expectedRevision: Int,
                reminderToken: UUID,
                dueAtEpochMillis: Long,
            ): Long {
                assertEquals(1, expectedRevision)
                reminderCalls += reminderToken to dueAtEpochMillis
                if (reminderCalls.size == 1) throw IOException("network-drop-on-reminder")
                return dueAtEpochMillis
            }
        }
        try {
            runner.runOnMainSync {
                activity.setContent {
                    RianTheme {
                        CompanionChatPane(
                            connect = { channel },
                            onOpenTask = { id -> openedTaskId = id },
                        )
                    }
                }
            }
            visible("Got it, noted for tomorrow morning.")
            click("Save as Note")
            click("Save")
            visible("Saved as encrypted note (ID 22222222).")

            click("Turn into Task")
            visible("Linked encrypted note (ID 22222222 · v1)")

            // Enforce 4,096 byte limit on instruction.
            type("a".repeat(MAX_COMPANION_TASK_INSTRUCTION_BYTES + 1))
            visible("Instructions cannot exceed 4,096 bytes.")
            assertFalse(clickable("Create Task").isEnabled)
            type("Organize: review Acme contract quote")
            click("In 1 hour")

            // First create call fails -> retry reuses exact same taskId.
            click("Create Task")
            visible("No task creation confirmation received. Tap Retry Task Creation to verify with the same ID.")
            assertEquals(1, taskIds.size)

            // Retry create succeeds, then first reminder fails -> task is not created a 2nd time, retry reminder reuses token & dueAt.
            click("Retry Task Creation")
            awaitNode("reminder retry error") { it.text?.toString()?.contains("No reminder confirmation received") == true }
            assertEquals(2, taskIds.size)
            assertEquals(taskIds[0], taskIds[1])
            assertEquals(1, reminderCalls.size)

            click("Retry Reminder")
            val createdId = taskIds[0].toString()
            awaitNode("created banner") { it.text?.toString()?.startsWith("Created task (ID ${createdId.take(8)}), review at ") == true }
            assertEquals(2, taskIds.size)
            assertEquals(2, reminderCalls.size)
            assertEquals(reminderCalls[0].first, reminderCalls[1].first)
            assertEquals(reminderCalls[0].second, reminderCalls[1].second)

            click("View Task")
            assertEquals(createdId, openedTaskId)
        } finally {
            runner.runOnMainSync { activity.finish() }
        }
    }
}
