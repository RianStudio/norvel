package app.rianstudio.norvel.ui

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.test.platform.app.InstrumentationRegistry
import com.rianstudio.designsystem.theme.Product
import com.rianstudio.designsystem.theme.RianTheme
import java.util.UUID
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import app.rianstudio.norvel.core.account.AccountApi
import app.rianstudio.norvel.core.account.AccountMemoryKeys
import app.rianstudio.norvel.core.account.AccountSessionActions
import app.rianstudio.norvel.core.account.AccountSessionState
import app.rianstudio.norvel.core.account.AiQuotaStatus
import app.rianstudio.norvel.core.account.ManagedAiCatalog
import app.rianstudio.norvel.core.account.ManagedModelOption
import app.rianstudio.norvel.core.account.RegisteredDevice
import app.rianstudio.norvel.chat.ModelProvider
import app.rianstudio.norvel.companion.CompanionDictationController
import app.rianstudio.norvel.companion.CompanionDictationPhase
import app.rianstudio.norvel.companion.CompanionDictationState
import app.rianstudio.norvel.companion.CompanionNoteRef
import app.rianstudio.norvel.companion.CreatedCompanionTask
import app.rianstudio.norvel.companion.Dialogue
import app.rianstudio.norvel.companion.DialogueChannel
import app.rianstudio.norvel.companion.Exchange
import app.rianstudio.norvel.companion.SavedCompanionNote
import app.rianstudio.norvel.core.ui.AppLanguage
import app.rianstudio.norvel.core.ui.LanguagePreferences
import app.rianstudio.norvel.core.ui.ThemePreferences

class DeviceShellTest {
    private val runner = InstrumentationRegistry.getInstrumentation()
    private val automation get() = runner.uiAutomation

    @Before
    fun pinEnglishLocale() {
        val ctx = runner.targetContext
        ThemePreferences.prefs(ctx).edit().clear().commit()
        LanguagePreferences.write(ctx, AppLanguage.EN)
    }

    @After
    fun clearAppearancePrefs() {
        ThemePreferences.prefs(runner.targetContext).edit().clear().commit()
    }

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
        assertNull("Still present: $label", node(match))
    }

    private fun visibleContains(part: String) = awaitNode(part) { it.text?.toString()?.contains(part) == true }

    private fun click(label: String) {
        val target = awaitNode("enabled $label") { n ->
            (n.text?.toString() == label || n.contentDescription?.toString() == label) &&
                generateSequence(n) { it.parent }.firstOrNull { it.isClickable }?.isEnabled == true
        }.let { n -> generateSequence(n) { it.parent }.first { it.isClickable } }
        assertTrue(target.performAction(AccessibilityNodeInfo.ACTION_CLICK))
    }

    private fun scrollAndClick(label: String) {
        fun performScroll(n: AccessibilityNodeInfo?, action: Int): Boolean {
            if (n == null || !n.isVisibleToUser) return false
            if (n.isScrollable && n.performAction(action)) return true
            for (i in 0 until n.childCount) if (performScroll(n.getChild(i), action)) return true
            return false
        }
        val end = SystemClock.elapsedRealtime() + 10_000
        var direction = AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        while (SystemClock.elapsedRealtime() < end) {
            node { n ->
                n.text?.toString() == label &&
                    generateSequence(n) { it.parent }.firstOrNull { it.isClickable }?.isEnabled == true
            }?.let { n ->
                val target = generateSequence(n) { it.parent }.first { it.isClickable }
                assertTrue(target.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                return
            }
            if (!performScroll(automation.rootInActiveWindow, direction)) {
                direction = if (direction == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) {
                    AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                } else {
                    AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                }
                performScroll(automation.rootInActiveWindow, direction)
            }
            SystemClock.sleep(150)
        }
        error("Missing clickable $label after scrolling")
    }

    private fun scrollVisible(label: String) {
        fun performScroll(n: AccessibilityNodeInfo?, action: Int): Boolean {
            if (n == null || !n.isVisibleToUser) return false
            if (n.isScrollable && n.performAction(action)) return true
            for (i in 0 until n.childCount) if (performScroll(n.getChild(i), action)) return true
            return false
        }
        val end = SystemClock.elapsedRealtime() + 10_000
        var direction = AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        while (SystemClock.elapsedRealtime() < end) {
            node { n -> n.text?.toString() == label }?.let { return }
            if (!performScroll(automation.rootInActiveWindow, direction)) {
                direction = if (direction == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) {
                    AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                } else {
                    AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                }
                performScroll(automation.rootInActiveWindow, direction)
            }
            SystemClock.sleep(150)
        }
        error("Missing $label after scrolling")
    }

    private fun type(label: String?, text: String) {
        val field = if (label == null) {
            awaitNode("composer") { it.isEditable && it.isEnabled }
        } else {
            var n: AccessibilityNodeInfo? = visible(label)
            while (n != null && !n.isEditable) n = n.parent
            checkNotNull(n)
        }
        assertTrue(field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }))
    }

    @Test
    fun hostThreeTabShellOpensDirectlyIntoEmbeddedChatAndSwitchesWorkspaceAndHost() {
        val ctx = runner.targetContext
        ThemePreferences.prefs(ctx).edit().clear().commit()
        LanguagePreferences.write(ctx, AppLanguage.EN)
        val activity = runner.startActivitySync(
            Intent(ctx, DeviceAccountActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as DeviceAccountActivity

        val hostId = UUID.randomUUID()
        val api = AccountApi("https://127.0.0.1")
        var registered by mutableStateOf(RegisteredDevice(hostId, "Demo Phone"))
        var followUpProvider by mutableStateOf<ModelProvider?>(null)
        var dialogueState = Dialogue(
            revision = 2L,
            recent = listOf(Exchange("t-1", "Good morning", "Good morning, host is ready.")),
            enabled = true,
            summary = "Shared Memory summary on host.",
            providerLabel = "Google AI Studio (gemini-3.8-flash)",
        )
        val channel = object : DialogueChannel {
            override suspend fun read() = dialogueState
            override suspend fun verify() = Unit
            override suspend fun send(id: UUID, revision: Long, question: String, progress: (String) -> Unit): Dialogue {
                dialogueState = dialogueState.copy(
                    revision = revision + 2,
                    recent = dialogueState.recent + Exchange(id.toString(), question, "Host direct reply complete."),
                )
                return dialogueState
            }
            override suspend fun updateSummary(revision: Long, summary: String) = dialogueState
            override suspend fun compress(revision: Long) = dialogueState
        }
        var cloudRequested = false
        var draftTasksOpened = false
        var memoriesOpened = false
        var personaMemoryOpened = false
        var e2eeSyncOpened = false
        var signedOut = false
        val actions = AccountSessionActions(
            refreshDevices = {},
            selectDevice = { _, _ -> },
            clearSelection = {},
            signOut = { signedOut = true },
            renameDevice = { newName -> registered = registered.copy(name = newName) },
        )
        try {
            runner.runOnMainSync {
                activity.setContent {
                    RianTheme(product = Product.Norvel) {
                        DeviceShell(
                            state = AccountSessionState(
                                username = "demo-host",
                                api = api,
                                keys = AccountMemoryKeys(),
                                devices = emptyList(),
                                detail = null,
                                registeredDevice = registered,
                                busy = false,
                                presenceIssue = false,
                                message = "",
                            ),
                            actions = actions,
                            followUpProvider = followUpProvider,
                            followUpGeneration = 0,
                            onRequestEnableCloud = {
                                cloudRequested = true
                                followUpProvider = ModelProvider.GOOGLE_AI_STUDIO
                            },
                            onDisableCloud = { followUpProvider = null },
                            companionConnect = { { channel } },
                            openLocalDevice = {},
                            openMemories = { memoriesOpened = true },
                            openDraftTasks = { _ -> draftTasksOpened = true },
                            openLocalVoice = {},
                            openLocalVision = {},
                            openLegacyChat = {},
                            openBackup = {},
                            openPersonaMemory = { personaMemoryOpened = true },
                            openE2eeSync = { e2eeSyncOpened = true },
                            workspaceAccountControls = { Column { Text("Task assignment controls demo") } },
                            reminderSettings = { Text("Reminder settings placeholder") },
                        )
                    }
                }
            }
            // Tab 1 opens directly into embedded CompanionChatPane + cloud strip.
            visible("Device ready · Cloud model not enabled")
            visible("Good morning, host is ready.")
            click("Enable Cloud Chat")
            assertTrue(cloudRequested)
            awaitGone("Cloud model not enabled") { it.text?.toString() == "Device ready · Cloud model not enabled" }
            type(null, "Check host direct chat")
            click("Send")
            visible("Host direct reply complete.")

            click("Shared Memory")
            visible("Shared Memory summary on host.")
            click("Back to Chat")

            // Switch to Tab 2 Memory & Tasks and check sections and callbacks.
            click("Memory")
            click("Open Tasks")
            assertTrue(draftTasksOpened)
            visible("Tasks & Reviews")
            scrollAndClick("Memories & Notes")
            assertTrue(memoriesOpened)
            scrollAndClick("Persona & Episodic Memory")
            assertTrue(personaMemoryOpened)
            scrollVisible("Task assignment controls demo")

            // Switch to Tab 3 Me and check identity, cloud toggle, rename, ID reveal, advanced companion expand, theme switch, RianStudio card, and sign-out.
            click("Me")
            visible("Disable Cloud Chat")
            visible("This device is registered to this account")
            visible("Demo Phone")
            scrollAndClick("Show Device ID")
            visibleContains(hostId.toString())
            scrollAndClick("Rename Device")
            type("Device name", "Living Room Host")
            click("Save Name")
            visible("Living Room Host")

            scrollAndClick("E2EE Cloud Sync")
            assertTrue(e2eeSyncOpened)

            scrollAndClick("Show Dedicated Device & Companion Mode")
            scrollVisible("Keep Connected While Locked")
            scrollAndClick("Hide Dedicated Device & Companion Mode")

            scrollAndClick("Dark")
            assertEquals("dark", ThemePreferences.read(ctx).storageValue)
            scrollAndClick("Follow System")
            assertEquals("system", ThemePreferences.read(ctx).storageValue)

            scrollVisible("Norvel is designed and maintained by RianStudio.")
            scrollAndClick("Sign Out")
            assertTrue(signedOut)
        } finally {
            ThemePreferences.prefs(ctx).edit().clear().commit()
            api.close()
            runner.runOnMainSync { activity.finish() }
        }
    }

    @Test
    fun unregisteredHostShowsRecoveryState() {
        val ctx = runner.targetContext
        val activity = runner.startActivitySync(
            Intent(ctx, DeviceAccountActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as DeviceAccountActivity
        val api = AccountApi("https://127.0.0.1")
        var retried = false
        val actions = AccountSessionActions(
            refreshDevices = { retried = true },
            selectDevice = { _, _ -> },
            clearSelection = {},
            signOut = {},
        )
        try {
            runner.runOnMainSync {
                activity.setContent {
                    RianTheme(product = Product.Norvel) {
                        DeviceShell(
                            state = AccountSessionState(
                                username = "demo-host",
                                api = api,
                                keys = AccountMemoryKeys(),
                                devices = emptyList(),
                                detail = null,
                                registeredDevice = null,
                                busy = false,
                                presenceIssue = false,
                                message = "",
                            ),
                            actions = actions,
                            followUpProvider = null,
                            followUpGeneration = 0,
                            onRequestEnableCloud = {},
                            onDisableCloud = {},
                            companionConnect = { error("Unused") },
                            openLocalDevice = {},
                            openMemories = {},
                            openDraftTasks = {},
                            openLocalVoice = {},
                            openLocalVision = {},
                            openLegacyChat = {},
                            openBackup = {},
                            workspaceAccountControls = {},
                            reminderSettings = { Text("Reminder settings placeholder") },
                        )
                    }
                }
            }
            visible("Signed in, but this device is not registered yet.")
            click("Register Device")
            assertTrue(retried)
        } finally {
            api.close()
            runner.runOnMainSync { activity.finish() }
        }
    }

    @Test
    fun pairingQrCardRendersScannableHttpsOriginOnly() {
        val ctx = runner.targetContext
        val activity = runner.startActivitySync(
            Intent(ctx, DeviceAccountActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as DeviceAccountActivity
        try {
            runner.runOnMainSync {
                activity.setContent {
                    RianTheme(product = Product.Norvel) {
                        Column {
                            PairingQrCard("https://192.168.1.88:44319")
                            PairingQrCard("http://insecure.local")
                        }
                    }
                }
            }
            visible("Scan to fill in this device's LAN pairing URL (still verify fingerprint and pairing code)")
            awaitNode("HTTPS QR contentDescription") {
                it.contentDescription?.toString() == "LAN pairing QR code: https://192.168.1.88:44319"
            }
            assertNull(node { it.contentDescription?.toString()?.contains("insecure.local") == true })
        } finally {
            runner.runOnMainSync { activity.finish() }
        }
    }

    @Test
    fun hostUnifiedChatDictationPopulatesEditableDraftAndStopsOnTabSwitch() {
        val ctx = runner.targetContext
        val activity = runner.startActivitySync(
            Intent(ctx, DeviceAccountActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as DeviceAccountActivity
        val api = AccountApi("https://127.0.0.1")
        val hostId = UUID.randomUUID()
        val registered = RegisteredDevice(hostId, "Demo Phone")
        var sentText: String? = null
        val channel = object : DialogueChannel {
            private var dialogue = Dialogue(
                revision = 1L,
                enabled = true,
                providerLabel = "Local voice test host",
                summary = "",
                recent = listOf(Exchange("t0", "Hi", "Ready.")),
            )

            override suspend fun read() = dialogue
            override suspend fun verify() = Unit
            override suspend fun send(id: UUID, revision: Long, question: String, progress: (String) -> Unit): Dialogue {
                sentText = question
                val updated = dialogue.copy(
                    revision = revision + 1L,
                    recent = dialogue.recent + Exchange(id.toString(), question, "Voice-to-text sent."),
                )
                dialogue = updated
                return updated
            }
            override suspend fun updateSummary(revision: Long, summary: String) = dialogue
            override suspend fun compress(revision: Long) = dialogue
        }
        val fakeDictation = object : CompanionDictationController {
            override var state by mutableStateOf(CompanionDictationState())
            private var callback: ((String) -> Unit)? = null
            var releaseCalls = 0
            override fun toggle(onTranscript: (String) -> Unit) {
                if (state.phase == CompanionDictationPhase.IDLE) {
                    callback = onTranscript
                    state = CompanionDictationState(
                        phase = CompanionDictationPhase.LISTENING,
                        preview = "Tomorrow morning",
                        notice = "Microphone is on. Please speak (up to 30 seconds).",
                    )
                } else {
                    state = CompanionDictationState(notice = "Voice input added to message box. Review before sending.")
                    callback?.invoke("Help me organize the living room list")
                }
            }
            override fun stop(notice: String) {
                state = CompanionDictationState(notice = notice)
            }
            override fun release() {
                releaseCalls++
                state = CompanionDictationState()
            }
        }
        val actions = AccountSessionActions(
            refreshDevices = {},
            selectDevice = { _, _ -> },
            clearSelection = {},
            signOut = {},
        )
        try {
            runner.runOnMainSync {
                activity.setContent {
                    RianTheme(product = Product.Norvel) {
                        DeviceShell(
                            state = AccountSessionState(
                                username = "demo-host",
                                api = api,
                                keys = AccountMemoryKeys(),
                                devices = emptyList(),
                                detail = null,
                                registeredDevice = registered,
                                busy = false,
                                presenceIssue = false,
                                message = "",
                            ),
                            actions = actions,
                            followUpProvider = ModelProvider.GOOGLE_AI_STUDIO,
                            followUpGeneration = 0,
                            onRequestEnableCloud = {},
                            onDisableCloud = {},
                            companionConnect = { { channel } },
                            openLocalDevice = {},
                            openMemories = {},
                            openDraftTasks = {},
                            openLocalVoice = {},
                            openLocalVision = {},
                            openLegacyChat = {},
                            openBackup = {},
                            workspaceAccountControls = {},
                            reminderSettings = { Text("Reminder settings placeholder") },
                            dictationFactory = { _, _ -> fakeDictation },
                        )
                    }
                }
            }
            visible("Ready.")
            click("Voice input")
            visible("Stop speaking")
            visible("Listening: Tomorrow morning")
            assertEquals(null, sentText)
            click("Stop speaking")
            visible("Voice input added to message box. Review before sending.")
            visible("Help me organize the living room list")
            assertEquals(null, sentText)
            click("Send")
            visible("Voice-to-text sent.")
            assertEquals("Help me organize the living room list", sentText)

            click("Voice input")
            visible("Stop speaking")
            click("Memory")
            visible("Tasks & Reviews")
            assertTrue(fakeDictation.releaseCalls >= 1)
        } finally {
            api.close()
            runner.runOnMainSync { activity.finish() }
        }
    }

    @Test
    fun switchingCloudModelKeepsConversationAndDraftAndRemovesLegacyChatEntry() {
        val ctx = runner.targetContext
        val activity = runner.startActivitySync(
            Intent(ctx, DeviceAccountActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as DeviceAccountActivity
        val api = AccountApi("https://127.0.0.1")
        val hostId = UUID.randomUUID()
        val registered = RegisteredDevice(hostId, "Demo Phone")
        var followUpProvider by mutableStateOf<ModelProvider?>(ModelProvider.DEEPSEEK)
        var followUpGeneration by mutableStateOf(0)
        val dialogueState = Dialogue(
            revision = 3L,
            recent = listOf(Exchange("t-1", "When do we reply this weekend?", "Originally Friday, noted for now.")),
            enabled = true,
            summary = "## About You\nUser's name is Alex.\n## Current Commitments\nReply Monday morning.",
            providerLabel = ModelProvider.DEEPSEEK.displayName,
        )
        val channel = object : DialogueChannel {
            override suspend fun read() = dialogueState.copy(providerLabel = followUpProvider?.displayName)
            override suspend fun verify() = Unit
            override suspend fun send(id: UUID, revision: Long, question: String, progress: (String) -> Unit) = dialogueState
            override suspend fun updateSummary(revision: Long, summary: String) = dialogueState
            override suspend fun compress(revision: Long) = dialogueState
        }
        val actions = AccountSessionActions(
            refreshDevices = {},
            selectDevice = { _, _ -> },
            clearSelection = {},
            signOut = {},
        )
        try {
            runner.runOnMainSync {
                activity.setContent {
                    RianTheme(product = Product.Norvel) {
                        DeviceShell(
                            state = AccountSessionState(
                                username = "demo-host",
                                api = api,
                                keys = AccountMemoryKeys(),
                                devices = emptyList(),
                                detail = null,
                                registeredDevice = registered,
                                busy = false,
                                presenceIssue = false,
                                message = "",
                            ),
                            actions = actions,
                            followUpProvider = followUpProvider,
                            followUpGeneration = followUpGeneration,
                            onRequestEnableCloud = {},
                            onRequestSwitchCloud = {
                                followUpProvider = ModelProvider.GOOGLE_AI_STUDIO
                                followUpGeneration++
                            },
                            onDisableCloud = { followUpProvider = null },
                            companionConnect = { { channel } },
                            openLocalDevice = {},
                            openMemories = {},
                            openDraftTasks = {},
                            openLocalVoice = {},
                            openLocalVision = {},
                            openBackup = {},
                            workspaceAccountControls = {},
                            reminderSettings = { Text("Reminder settings placeholder") },
                        )
                    }
                }
            }
            visible("Originally Friday, noted for now.")
            click("Shared Memory")
            scrollVisible("Active cloud model: DeepSeek (deepseek-flash)")
            scrollAndClick("Back to Chat")

            click("Me")
            scrollVisible("Cloud model enabled: DeepSeek (deepseek-flash)")
            scrollAndClick("Switch Model")
            scrollVisible("Cloud model enabled: Google AI Studio (gemini-3.8-flash)")

            click("Chat")
            visible("Switched to Google AI Studio (gemini-3.8-flash). Continuing the same conversation with all memories preserved.")
            visible("Originally Friday, noted for now.")
            click("Shared Memory")
            scrollVisible("Active cloud model: Google AI Studio (gemini-3.8-flash)")
            scrollAndClick("Back to Chat")

            type(null, "Unsent draft message")
            runner.runOnMainSync {
                followUpProvider = ModelProvider.DEEPSEEK
                followUpGeneration++
            }
            visible("Switched to DeepSeek (deepseek-flash). Continuing the same conversation with all memories preserved.")
            visible("Unsent draft message")

            click("Memory")
            scrollVisible("Local Voice Tools")
            scrollVisible("Single Vision Query")
            assertNull(node { it.text?.toString() == "Classic Chat Tools" })

            click("Me")
            scrollVisible("Switch Model")
        } finally {
            api.close()
            runner.runOnMainSync { activity.finish() }
        }
    }

    @Test
    fun dueReviewBannerOpensHostReviewListDirectly() {
        val ctx = runner.targetContext
        val activity = runner.startActivitySync(
            Intent(ctx, DeviceAccountActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as DeviceAccountActivity
        val api = AccountApi("https://127.0.0.1")
        val registered = RegisteredDevice(UUID.randomUUID(), "Demo Phone")
        var openedReviewsFirst: Boolean? = null
        val channel = object : DialogueChannel {
            override suspend fun read() = Dialogue(
                revision = 1L,
                recent = emptyList(),
                enabled = true,
                dueReviewCount = 2,
            )
            override suspend fun verify() = Unit
            override suspend fun send(id: UUID, revision: Long, question: String, progress: (String) -> Unit) = read()
            override suspend fun updateSummary(revision: Long, summary: String) = read()
            override suspend fun compress(revision: Long) = read()
        }
        val actions = AccountSessionActions(
            refreshDevices = {},
            selectDevice = { _, _ -> },
            clearSelection = {},
            signOut = {},
        )
        try {
            runner.runOnMainSync {
                activity.setContent {
                    RianTheme(product = Product.Norvel) {
                        DeviceShell(
                            state = AccountSessionState(
                                username = "demo-host",
                                api = api,
                                keys = AccountMemoryKeys(),
                                devices = emptyList(),
                                detail = null,
                                registeredDevice = registered,
                                busy = false,
                                presenceIssue = false,
                                message = "",
                            ),
                            actions = actions,
                            followUpProvider = ModelProvider.DEEPSEEK,
                            followUpGeneration = 0,
                            onRequestEnableCloud = {},
                            onDisableCloud = {},
                            companionConnect = { { channel } },
                            openLocalDevice = {},
                            openMemories = {},
                            openDraftTasks = { reviewsFirst -> openedReviewsFirst = reviewsFirst },
                            openLocalVoice = {},
                            openLocalVision = {},
                            openBackup = {},
                            workspaceAccountControls = {},
                            reminderSettings = { Text("Reminder settings placeholder") },
                        )
                    }
                }
            }
            visible("2 review reminders due")
            click("Review Now")
            assertEquals(true, openedReviewsFirst)
        } finally {
            api.close()
            runner.runOnMainSync { activity.finish() }
        }
    }

    @Test
    fun saveNoteAndConvertToTaskOpensHostDraftTaskDetail() {
        val ctx = runner.targetContext
        val activity = runner.startActivitySync(
            Intent(ctx, DeviceAccountActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as DeviceAccountActivity
        val api = AccountApi("https://127.0.0.1")
        val registered = RegisteredDevice(UUID.randomUUID(), "Demo Phone")
        var openedTaskId: String? = null
        var recordedTaskId: UUID? = null
        var recordedInstruction: String? = null
        var recordedNote: CompanionNoteRef? = null
        val channel = object : DialogueChannel {
            override val supportsSaveNote = true
            override val supportsCreateTask = true
            override suspend fun read() = Dialogue(
                revision = 2L,
                recent = listOf(Exchange("t-save-task-1", "Confirm Acme delivery and reply Friday", "Sure, you can save this as a note first.")),
                enabled = true,
            )
            override suspend fun verify() = Unit
            override suspend fun send(id: UUID, revision: Long, question: String, progress: (String) -> Unit) = read()
            override suspend fun updateSummary(revision: Long, summary: String) = read()
            override suspend fun compress(revision: Long) = read()
            override suspend fun prepareSaveNote() = "req-host-note-1"
            override suspend fun commitSaveNote(requestId: String, content: String): SavedCompanionNote {
                assertEquals("req-host-note-1", requestId)
                return SavedCompanionNote("11111111-1111-4111-8111-111111111111", 1)
            }
            override suspend fun createTaskFromNote(
                taskId: UUID,
                instruction: String,
                note: CompanionNoteRef,
            ): CreatedCompanionTask {
                recordedTaskId = taskId
                recordedInstruction = instruction
                recordedNote = note
                return CreatedCompanionTask(taskId.toString(), 1)
            }
        }
        val actions = AccountSessionActions(
            refreshDevices = {},
            selectDevice = { _, _ -> },
            clearSelection = {},
            signOut = {},
        )
        try {
            runner.runOnMainSync {
                activity.setContent {
                    RianTheme(product = Product.Norvel) {
                        DeviceShell(
                            state = AccountSessionState(
                                username = "demo-host",
                                api = api,
                                keys = AccountMemoryKeys(),
                                devices = emptyList(),
                                detail = null,
                                registeredDevice = registered,
                                busy = false,
                                presenceIssue = false,
                                message = "",
                            ),
                            actions = actions,
                            followUpProvider = ModelProvider.DEEPSEEK,
                            followUpGeneration = 0,
                            onRequestEnableCloud = {},
                            onDisableCloud = {},
                            companionConnect = { { channel } },
                            openLocalDevice = {},
                            openMemories = {},
                            openDraftTasks = {},
                            openDraftTask = { id -> openedTaskId = id },
                            openLocalVoice = {},
                            openLocalVision = {},
                            openBackup = {},
                            workspaceAccountControls = {},
                            reminderSettings = { Text("Reminder settings placeholder") },
                        )
                    }
                }
            }
            visible("Sure, you can save this as a note first.")
            click("Save as Note")
            click("Save")
            visible("Saved as encrypted note (ID 11111111).")
            click("Turn into Task")
            visible("Linked encrypted note (ID 11111111 · v1)")
            click("Create Task")
            visible("View Task")
            val expectedTaskId = checkNotNull(recordedTaskId).toString()
            assertEquals("Organize: Confirm Acme delivery and reply Friday", recordedInstruction)
            assertEquals(CompanionNoteRef("11111111-1111-4111-8111-111111111111", 1), recordedNote)
            visible("Created task (ID ${expectedTaskId.take(8)}).")
            click("View Task")
            assertEquals(expectedTaskId, openedTaskId)
        } finally {
            api.close()
            runner.runOnMainSync { activity.finish() }
        }
    }

    @Test
    fun managedModelsQuotaRefreshAndDeleteAccountDialogWorkInMineTab() {
        val ctx = runner.targetContext
        val activity = runner.startActivitySync(
            Intent(ctx, DeviceAccountActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as DeviceAccountActivity
        val api = AccountApi("https://127.0.0.1")
        val registered = RegisteredDevice(UUID.randomUUID(), "Demo Tablet")
        val deepseek = ManagedModelOption(
            id = "deepseek/deepseek-chat",
            provider = "deepseek",
            model = "deepseek-chat",
            label = "DeepSeek (deepseek-chat)",
            supportsImages = false,
        )
        val gemini = ManagedModelOption(
            id = "gemini/gemini-2.5-flash",
            provider = "gemini",
            model = "gemini-2.5-flash",
            label = "Google AI Studio (gemini-2.5-flash)",
            supportsImages = true,
        )
        var catalog by mutableStateOf(
            ManagedAiCatalog(
                enabled = true,
                defaultModelId = deepseek.id,
                models = listOf(deepseek, gemini),
                quota = AiQuotaStatus(
                    tier = "free",
                    dailyRequestLimit = 30,
                    dailyRequestsUsed = 3,
                    monthlyTokenLimit = 150_000,
                    monthlyTokensUsed = 1_200,
                ),
            ),
        )
        var activeManaged by mutableStateOf<ManagedModelOption?>(deepseek)
        var quotaRefreshed = false
        val channel = object : DialogueChannel {
            override suspend fun read() = Dialogue(revision = 1L, recent = emptyList(), enabled = true)
            override suspend fun verify() = Unit
            override suspend fun send(id: UUID, revision: Long, question: String, progress: (String) -> Unit) = read()
            override suspend fun updateSummary(revision: Long, summary: String) = read()
            override suspend fun compress(revision: Long) = read()
        }
        val actions = AccountSessionActions(
            refreshDevices = {},
            selectDevice = { _, _ -> },
            clearSelection = {},
            signOut = {},
        )
        try {
            runner.runOnMainSync {
                activity.setContent {
                    RianTheme(product = Product.Norvel) {
                        DeviceShell(
                            state = AccountSessionState(
                                username = "trial-owner",
                                api = api,
                                keys = AccountMemoryKeys(),
                                devices = emptyList(),
                                detail = null,
                                registeredDevice = registered,
                                busy = false,
                                presenceIssue = false,
                                message = "",
                            ),
                            actions = actions,
                            followUpProvider = null,
                            followUpGeneration = 0,
                            managedCatalog = catalog,
                            activeManagedModel = activeManaged,
                            onSelectManagedModel = { chosen -> activeManaged = chosen },
                            onRefreshQuota = {
                                quotaRefreshed = true
                                catalog = catalog.copy(
                                    quota = catalog.quota?.copy(dailyRequestsUsed = 4),
                                )
                            },
                            onRequestEnableCloud = {},
                            onDisableCloud = {},
                            companionConnect = { { channel } },
                            openLocalDevice = {},
                            openMemories = {},
                            openDraftTasks = {},
                            openLocalVoice = {},
                            openLocalVision = {},
                            openBackup = {},
                            workspaceAccountControls = {},
                            reminderSettings = { Text("Reminder settings placeholder") },
                        )
                    }
                }
            }
            awaitGone("Cloud model not enabled") { it.text?.toString()?.contains("Cloud model not enabled") == true }
            click("Me")
            visible("Managed model ready")
            visible("Active managed model: DeepSeek (deepseek-chat)")
            scrollAndClick("Google AI Studio (gemini-2.5-flash)")
            scrollVisible("Active managed model: Google AI Studio (gemini-2.5-flash)")
            scrollVisible("Free · Today 3/30 · Month 1200/150000 tokens")
            scrollAndClick("Refresh Quota")
            assertTrue(quotaRefreshed)
            scrollVisible("Free · Today 4/30 · Month 1200/150000 tokens")
            scrollAndClick("Delete Account")
            visible("Current password")
            click("Cancel")
            awaitGone("Current password") { it.text?.toString() == "Current password" }
        } finally {
            api.close()
            runner.runOnMainSync { activity.finish() }
        }
    }

    @Test
    fun inAppLanguageSwitchUpdatesShellImmediately() {
        val ctx = runner.targetContext
        ThemePreferences.prefs(ctx).edit().clear().commit()
        LanguagePreferences.write(ctx, AppLanguage.EN)
        val activity = runner.startActivitySync(
            Intent(ctx, DeviceAccountActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as DeviceAccountActivity

        val hostId = UUID.randomUUID()
        val device = RegisteredDevice(hostId, "Locale Tablet")
        val api = AccountApi("https://127.0.0.1")
        val state = AccountSessionState(
            username = "locale-user",
            api = api,
            keys = null,
            devices = emptyList(),
            detail = null,
            registeredDevice = device,
            busy = false,
            presenceIssue = false,
            message = "",
        )
        val actions = AccountSessionActions(
            refreshDevices = {},
            selectDevice = { _, _ -> },
            clearSelection = {},
            signOut = {},
        )
        val channel = object : DialogueChannel {
            override suspend fun read() = Dialogue(revision = 1L, recent = emptyList(), enabled = true)
            override suspend fun verify() = Unit
            override suspend fun send(id: UUID, revision: Long, question: String, progress: (String) -> Unit) = read()
            override suspend fun updateSummary(revision: Long, summary: String) = read()
            override suspend fun compress(revision: Long) = read()
        }
        try {
            runner.runOnMainSync {
                activity.setContent {
                    RianTheme(product = Product.Norvel) {
                        DeviceShell(
                            state = state,
                            actions = actions,
                            followUpProvider = null,
                            followUpGeneration = 0,
                            onRequestEnableCloud = {},
                            onDisableCloud = {},
                            companionConnect = { { channel } },
                            openLocalDevice = {},
                            openMemories = {},
                            openDraftTasks = {},
                            openLocalVoice = {},
                            openLocalVision = {},
                            openBackup = {},
                            workspaceAccountControls = {},
                            reminderSettings = {},
                        )
                    }
                }
            }
            visible("Chat")
            visible("Memory")
            click("Me")
            scrollVisible("Language")

            scrollAndClick("简体中文")
            assertEquals(AppLanguage.ZH_CN, LanguagePreferences.read(ctx))
            visible("对话")
            visible("记忆")
            visible("我的")
            scrollVisible("语言")

            scrollAndClick("日本語")
            assertEquals(AppLanguage.JA, LanguagePreferences.read(ctx))
            visible("チャット")
            visible("メモリ")
            visible("マイページ")
            scrollVisible("言語")

            scrollAndClick("English")
            assertEquals(AppLanguage.EN, LanguagePreferences.read(ctx))
            visible("Chat")
            visible("Memory")
            visible("Me")
            scrollVisible("Language")
        } finally {
            api.close()
            runner.runOnMainSync { activity.finish() }
        }
    }
}
