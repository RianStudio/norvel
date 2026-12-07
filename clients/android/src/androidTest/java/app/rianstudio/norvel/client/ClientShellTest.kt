package app.rianstudio.norvel.client

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.rianstudio.designsystem.theme.Product
import com.rianstudio.designsystem.theme.RianTheme
import java.time.Instant
import java.util.UUID
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import app.rianstudio.norvel.core.account.AccountApi
import app.rianstudio.norvel.core.account.AccountDevice
import app.rianstudio.norvel.core.account.AccountMemoryKeys
import app.rianstudio.norvel.core.account.AccountSessionActions
import app.rianstudio.norvel.core.account.AccountSessionState
import app.rianstudio.norvel.core.account.DeviceDetail
import app.rianstudio.norvel.companion.CompanionNoteRef
import app.rianstudio.norvel.companion.CreatedCompanionTask
import app.rianstudio.norvel.companion.Dialogue
import app.rianstudio.norvel.companion.DialogueChannel
import app.rianstudio.norvel.companion.Exchange
import app.rianstudio.norvel.companion.SavedCompanionNote
import app.rianstudio.norvel.core.ui.AppLanguage
import app.rianstudio.norvel.core.ui.LanguagePreferences
import app.rianstudio.norvel.core.ui.NorvelListDetailPane
import app.rianstudio.norvel.core.ui.NorvelWindowClass
import app.rianstudio.norvel.core.ui.ThemePreferences

class ClientShellTest {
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

    private fun visibleContains(part: String) = awaitNode(part) { it.text?.toString()?.contains(part) == true }

    private fun click(label: String) {
        val target = awaitNode("enabled $label") { n ->
            (n.text?.toString() == label || n.contentDescription?.toString() == label) &&
                generateSequence(n) { it.parent }.firstOrNull { it.isClickable }?.isEnabled == true
        }.let { n -> generateSequence(n) { it.parent }.first { it.isClickable } }
        assertTrue(target.performAction(AccessibilityNodeInfo.ACTION_CLICK))
    }

    private fun scrollAndClick(label: String) {
        val end = SystemClock.elapsedRealtime() + 10_000
        while (SystemClock.elapsedRealtime() < end) {
            node { n ->
                n.text?.toString() == label &&
                    generateSequence(n) { it.parent }.firstOrNull { it.isClickable }?.isEnabled == true
            }?.let { n ->
                val target = generateSequence(n) { it.parent }.first { it.isClickable }
                assertTrue(target.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                return
            }
            fun scrollForward(n: AccessibilityNodeInfo?): Boolean {
                if (n == null || !n.isVisibleToUser) return false
                if (n.isScrollable && n.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) return true
                for (i in 0 until n.childCount) if (scrollForward(n.getChild(i))) return true
                return false
            }
            scrollForward(automation.rootInActiveWindow)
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
    fun embeddedChatAndThreeTabAdaptiveShellWorkAcrossSections() {
        val ctx = runner.targetContext
        ThemePreferences.prefs(ctx).edit().clear().commit()
        LanguagePreferences.write(ctx, AppLanguage.EN)
        val activity = runner.startActivitySync(
            Intent(ctx, ClientAccountActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as ClientAccountActivity

        val hostId = UUID.randomUUID()
        val hostDevice = AccountDevice(hostId, "Demo Phone", true)
        val keys = AccountMemoryKeys()
        val api = AccountApi("https://127.0.0.1")
        var dialogueState = Dialogue(
            revision = 2L,
            recent = listOf(Exchange("t-1", "Earlier question", "This is an earlier reply.")),
            enabled = true,
            summary = "Saved Shared Memory.",
            providerLabel = "Google AI Studio (gemini-3.8-flash)",
        )
        val channel = object : DialogueChannel {
            override suspend fun read() = dialogueState
            override suspend fun verify() = Unit
            override suspend fun send(id: UUID, revision: Long, question: String, progress: (String) -> Unit): Dialogue {
                dialogueState = dialogueState.copy(
                    revision = revision + 2,
                    recent = dialogueState.recent + Exchange(id.toString(), question, "Direct reply on new screen."),
                )
                return dialogueState
            }
            override suspend fun updateSummary(revision: Long, summary: String) = dialogueState
            override suspend fun compress(revision: Long) = dialogueState
        }
        val state = AccountSessionState(
            username = "trial-user",
            api = api,
            keys = keys,
            devices = listOf(hostDevice),
            detail = DeviceDetail(hostDevice, Instant.now(), false, null),
            registeredDevice = null,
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
        try {
            runner.runOnMainSync {
                activity.setContent {
                    RianTheme(product = Product.Norvel) {
                        ClientShell(
                            state = state,
                            actions = actions,
                            directReview = false,
                            focusGeneration = 0,
                            companionConnect = { { channel } },
                            openPairingActivity = {},
                            tasksPane = { _, _, _, windowClass, section, sectionControls, _, onStateChanged ->
                                var picked by remember(section) { mutableStateOf<String?>(null) }
                                LaunchedEffect(picked) {
                                    onStateChanged(picked != null, if (picked != null) ({ picked = null }) else null) {}
                                }
                                NorvelListDetailPane(
                                    windowClass = windowClass,
                                    hasSelection = picked != null,
                                    listPane = {
                                        Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                            sectionControls()
                                            OutlinedButton(onClick = { picked = "task-demo" }) {
                                                Text("List item: ${section.label}")
                                            }
                                        }
                                    },
                                    detailPane = {
                                        Column(Modifier.fillMaxSize().padding(16.dp)) {
                                            Text("Detail body: ${picked.orEmpty()}")
                                        }
                                    },
                                    emptyDetail = {
                                        Column(Modifier.fillMaxSize().padding(16.dp)) {
                                            Text("Two-pane placeholder hint")
                                        }
                                    },
                                )
                            },
                        )
                    }
                }
            }
            // Home opens straight into full-screen embedded CompanionChatPane (no bottom nav / rail).
            visible("Demo Phone · Online")
            visible("This is an earlier reply.")
            assertNull(node { it.text?.toString() == "Chat" })
            visible("Tasks")
            visible("Settings")
            type("Inline send directly")
            click("Send")
            visible("Direct reply on new screen.")

            click("Shared Memory")
            visible("Saved Shared Memory.")
            click("Back to Chat")

            // Open Tasks from top-right button and check segmented control + dual-pane detail behavior.
            click("Tasks")
            visible("All Tasks")
            visible("Review Queue")
            visible("Notes")
            visible("List item: All Tasks")
            click("List item: All Tasks")
            visible("Detail body: task-demo")
            if (ctx.resources.configuration.screenWidthDp >= 600) {
                visible("List item: All Tasks")
            } else {
                click("Back")
            }

            click("Review Queue")
            visible("List item: Review Queue")
            click("Back")
            visible("Direct reply on new screen.")

            // Open User Settings from top-right button and check RianStudio settings + appearance preference.
            click("Settings")
            visible("Settings")
            visible("Demo Phone")
            visibleContains(hostId.toString())
            scrollAndClick("Dark")
            assertEquals("dark", ThemePreferences.read(ctx).storageValue)
            scrollAndClick("Follow System")
            assertEquals("system", ThemePreferences.read(ctx).storageValue)
            scrollAndClick("Sign Out")
            click("Back")
            visible("Direct reply on new screen.")
        } finally {
            ThemePreferences.prefs(ctx).edit().clear().commit()
            api.close()
            runner.runOnMainSync { activity.finish() }
        }
    }

    @Test
    fun multiDevicePickerShowsWhenMultipleDevicesAndNoneSelected() {
        val ctx = runner.targetContext
        val activity = runner.startActivitySync(
            Intent(ctx, ClientAccountActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as ClientAccountActivity
        val dev1 = AccountDevice(UUID.randomUUID(), "Living Room Host", true)
        val dev2 = AccountDevice(UUID.randomUUID(), "Study Host", false)
        val api = AccountApi("https://127.0.0.1")
        var pickedId: UUID? = null
        val state = AccountSessionState(
            username = "multi-user",
            api = api,
            keys = AccountMemoryKeys(),
            devices = listOf(dev1, dev2),
            detail = null,
            registeredDevice = null,
            busy = false,
            presenceIssue = false,
            message = "",
        )
        val actions = AccountSessionActions(
            refreshDevices = {},
            selectDevice = { id, _ -> pickedId = id },
            clearSelection = {},
            signOut = {},
        )
        try {
            runner.runOnMainSync {
                activity.setContent {
                    RianTheme(product = Product.Norvel) {
                        ClientShell(
                            state = state,
                            actions = actions,
                            directReview = false,
                            focusGeneration = 0,
                            companionConnect = { error("Unused") },
                            openPairingActivity = {},
                        )
                    }
                }
            }
            visible("Select Host Device")
            visible("Living Room Host")
            click("Study Host")
            assertEquals(dev2.id, pickedId)
        } finally {
            api.close()
            runner.runOnMainSync { activity.finish() }
        }
    }

    @Test
    fun dueReviewBannerInChatNavigatesToReviewListSection() {
        val ctx = runner.targetContext
        val activity = runner.startActivitySync(
            Intent(ctx, ClientAccountActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as ClientAccountActivity
        val hostDevice = AccountDevice(UUID.randomUUID(), "Demo Phone", true)
        val api = AccountApi("https://127.0.0.1")
        val channel = object : DialogueChannel {
            override suspend fun read() = Dialogue(1L, emptyList(), enabled = true, dueReviewCount = 1)
            override suspend fun verify() = Unit
            override suspend fun send(id: UUID, revision: Long, question: String, progress: (String) -> Unit) = read()
            override suspend fun updateSummary(revision: Long, summary: String) = read()
            override suspend fun compress(revision: Long) = read()
        }
        val state = AccountSessionState(
            username = "review-bridge-user",
            api = api,
            keys = AccountMemoryKeys(),
            devices = listOf(hostDevice),
            detail = DeviceDetail(hostDevice, Instant.now(), false, null),
            registeredDevice = null,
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
        try {
            runner.runOnMainSync {
                activity.setContent {
                    RianTheme(product = Product.Norvel) {
                        ClientShell(
                            state = state,
                            actions = actions,
                            directReview = false,
                            focusGeneration = 0,
                            companionConnect = { { channel } },
                            openPairingActivity = {},
                            tasksPane = { _, _, _, _, section, sectionControls, _, onStateChanged ->
                                LaunchedEffect(section) { onStateChanged(false, null) {} }
                                Column(Modifier.fillMaxSize().padding(16.dp)) {
                                    sectionControls()
                                    Text("Current section: ${section.label}")
                                }
                            },
                        )
                    }
                }
            }
            visible("1 review reminder due")
            click("Review Now")
            visible("Current section: Review Queue")
        } finally {
            api.close()
            runner.runOnMainSync { activity.finish() }
        }
    }

    @Test
    fun createdTaskBannerInChatNavigatesToAllTasksSection() {
        val ctx = runner.targetContext
        val activity = runner.startActivitySync(
            Intent(ctx, ClientAccountActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as ClientAccountActivity
        val hostDevice = AccountDevice(UUID.randomUUID(), "Demo Phone", true)
        val api = AccountApi("https://127.0.0.1")
        val channel = object : DialogueChannel {
            override val supportsSaveNote = true
            override val supportsCreateTask = true
            override suspend fun read() = Dialogue(
                1L,
                listOf(Exchange("t-shell-task-1", "Verify contract clause details", "Noted the request to verify contract clauses.")),
                enabled = true,
            )
            override suspend fun verify() = Unit
            override suspend fun send(id: UUID, revision: Long, question: String, progress: (String) -> Unit) = read()
            override suspend fun updateSummary(revision: Long, summary: String) = read()
            override suspend fun compress(revision: Long) = read()
            override suspend fun prepareSaveNote() = "req-shell-note-1"
            override suspend fun commitSaveNote(requestId: String, content: String) =
                SavedCompanionNote("33333333-3333-4333-8333-333333333333", 1)
            override suspend fun createTaskFromNote(
                taskId: UUID,
                instruction: String,
                note: CompanionNoteRef,
            ) = CreatedCompanionTask(taskId.toString(), 1)
        }
        val state = AccountSessionState(
            username = "task-nav-user",
            api = api,
            keys = AccountMemoryKeys(),
            devices = listOf(hostDevice),
            detail = DeviceDetail(hostDevice, Instant.now(), false, null),
            registeredDevice = null,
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
        try {
            runner.runOnMainSync {
                activity.setContent {
                    RianTheme(product = Product.Norvel) {
                        ClientShell(
                            state = state,
                            actions = actions,
                            directReview = false,
                            focusGeneration = 0,
                            companionConnect = { { channel } },
                            openPairingActivity = {},
                            tasksPane = { _, _, _, _, section, sectionControls, _, onStateChanged ->
                                LaunchedEffect(section) { onStateChanged(false, null) {} }
                                Column(Modifier.fillMaxSize().padding(16.dp)) {
                                    sectionControls()
                                    Text("Current section: ${section.label}")
                                }
                            },
                        )
                    }
                }
            }
            visible("Noted the request to verify contract clauses.")
            click("Save as Note")
            click("Save")
            click("Turn into Task")
            click("Create Task")
            click("View Task")
            visible("Current section: All Tasks")
        } finally {
            api.close()
            runner.runOnMainSync { activity.finish() }
        }
    }

    @Test
    fun memoryListPaneSupportsCreatingNewNoteAndHidesWriteDuringPendingReview() {
        val ctx = runner.targetContext
        val activity = runner.startActivitySync(
            Intent(ctx, ClientAccountActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as ClientAccountActivity
        val savedNotes = mutableListOf<String>()
        try {
            runner.runOnMainSync {
                activity.setContent {
                    RianTheme(product = Product.Norvel) {
                        val draftState = remember { androidx.compose.foundation.text.input.TextFieldState() }
                        var reviewLocked by remember { mutableStateOf(false) }
                        var screen by remember {
                            mutableStateOf<MemoryScreen>(
                                MemoryScreen.Page(MemoryPage(emptyList(), null, supportsSearch = false)),
                            )
                        }
                        Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            when (val current = screen) {
                                is MemoryScreen.Page -> {
                                    OutlinedButton(onClick = { reviewLocked = !reviewLocked }) {
                                        Text(if (reviewLocked) "Clear review lock" else "Simulate pending review")
                                    }
                                    MemoryListPane(
                                        page = current.page,
                                        laterPage = false,
                                        list = {},
                                        read = {},
                                        write = if (reviewLocked) null else {
                                            { screen = MemoryScreen.Draft }
                                        },
                                        filtered = false,
                                    )
                                }
                                MemoryScreen.Draft -> MemoryDraft(
                                    draft = draftState,
                                    save = { text ->
                                        savedNotes += text
                                        screen = MemoryScreen.Committed(
                                            MutationReceipt("44444444-4444-4444-8444-444444444444", 1, false),
                                            removed = false,
                                        )
                                    },
                                    cancel = { screen = MemoryScreen.Page(MemoryPage(emptyList(), null, false)) },
                                )
                                is MemoryScreen.Committed -> MemoryCommitted(current) {
                                    screen = MemoryScreen.Page(MemoryPage(emptyList(), null, false))
                                }
                                else -> Unit
                            }
                        }
                    }
                }
            }
            // During unconfirmed review lock, "Add Memory" must be hidden.
            visible("Add Memory")
            click("Simulate pending review")
            visible("Clear review lock")
            assertNull(node { it.text?.toString() == "Add Memory" })
            click("Clear review lock")
            click("Add Memory")

            visible("Save to Device")
            assertFalse(awaitNode("disabled save") { it.text?.toString() == "Save to Device" }.let { n ->
                generateSequence(n) { it.parent }.firstOrNull { it.isClickable }?.isEnabled ?: false
            })
            val field = awaitNode("note input") { it.isEditable && it.isEnabled }
            assertTrue(field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "  Encrypted note created from client  ")
            }))
            click("Save to Device")
            visible("Saved on device · v1")
            visible("44444444-4444-4444-8444-444444444444")
            assertEquals(listOf("Encrypted note created from client"), savedNotes)
            click("Back to Memory List")
            visible("Add Memory")
        } finally {
            runner.runOnMainSync { activity.finish() }
        }
    }

    @Test
    fun hostDeviceStatusScreenDisplaysTelemetryAndReturnsToChat() {
        val ctx = runner.targetContext
        ThemePreferences.prefs(ctx).edit().clear().commit()
        LanguagePreferences.write(ctx, AppLanguage.EN)
        val activity = runner.startActivitySync(
            Intent(ctx, ClientAccountActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as ClientAccountActivity

        val hostId = UUID.randomUUID()
        val hostDevice = AccountDevice(hostId, "Demo Tablet", true)
        val keys = AccountMemoryKeys()
        val api = AccountApi("https://127.0.0.1")
        val channel = object : DialogueChannel {
            override suspend fun read() = Dialogue(1L, emptyList(), enabled = true)
            override suspend fun verify() = Unit
            override suspend fun send(id: UUID, revision: Long, question: String, progress: (String) -> Unit) = read()
            override suspend fun updateSummary(revision: Long, summary: String) = read()
            override suspend fun compress(revision: Long) = read()
        }
        val status = HostDeviceStatus(
            sampledAt = 1_760_000_123_000L,
            battery = HostBatteryStatus(
                levelPercent = 82,
                charging = true,
                status = "charging",
                powerSource = "ac",
                temperatureC = 32.4,
                voltageMv = 4210,
                health = "good",
                powerSaveMode = false,
                ignoringBatteryOptimizations = true,
            ),
            network = HostNetworkStatus(
                type = "wifi",
                metered = false,
                downstreamKbps = 120_000,
                upstreamKbps = 45_000,
                wifiLinkSpeedMbps = 866,
                wifiFrequencyMhz = 5220,
                wifiRssiDbm = -48,
                wifiStandard = "wifi6",
                rxBytesPerSec = 524_288L,
                txBytesPerSec = 65_536L,
            ),
            storage = HostStorageStatus(
                totalBytes = 128L * 1024L * 1024L * 1024L,
                availableBytes = 64L * 1024L * 1024L * 1024L,
                usedBytes = 64L * 1024L * 1024L * 1024L,
            ),
            memory = HostMemoryStatus(
                totalBytes = 12L * 1024L * 1024L * 1024L,
                availableBytes = 5L * 1024L * 1024L * 1024L,
                usedBytes = 7L * 1024L * 1024L * 1024L,
                lowMemory = false,
                thresholdBytes = 256L * 1024L * 1024L,
                appHeapUsedBytes = 96L * 1024L * 1024L,
                appHeapMaxBytes = 512L * 1024L * 1024L,
            ),
            thermal = HostThermalStatus(status = "none", batteryTempC = 32.4),
            system = HostSystemStatus(
                model = "Demo Tablet",
                androidVersion = "15",
                sdkInt = 35,
                cpuCores = 8,
                uptimeMs = 93_780_000L,
                screenOn = true,
                deviceLocked = false,
                standbyActive = true,
                chargingKeepAlive = true,
                pushWakeReady = true,
            ),
        )
        val state = AccountSessionState(
            username = "telemetry-user",
            api = api,
            keys = keys,
            devices = listOf(hostDevice),
            detail = DeviceDetail(hostDevice, Instant.now(), false, null),
            registeredDevice = null,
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
        try {
            runner.runOnMainSync {
                activity.setContent {
                    RianTheme(product = Product.Norvel) {
                        ClientShell(
                            state = state,
                            actions = actions,
                            directReview = false,
                            focusGeneration = 0,
                            companionConnect = { { channel } },
                            openPairingActivity = {},
                            fetchHostStatus = { { status } },
                        )
                    }
                }
            }
            visible("Demo Tablet · Online")
            click("Device Status")
            visible("Host Device Status")
            visible("82")
            visible("Charging · AC Adapter")
            visible("Wi-Fi 6 · 5 GHz")
            visibleContains("512.0 KB/s")
            click("Back")
            visible("Demo Tablet · Online")
            visibleContains("82% Charging · Wi-Fi")
        } finally {
            ThemePreferences.prefs(ctx).edit().clear().commit()
            api.close()
            runner.runOnMainSync { activity.finish() }
        }
    }
}
