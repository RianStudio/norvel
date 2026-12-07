package app.rianstudio.norvel.ui

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.kyant.capsule.ContinuousRoundedRectangle
import com.rianstudio.designsystem.theme.RianDefaults
import com.rianstudio.designsystem.theme.RianMargin
import com.rianstudio.designsystem.theme.RianSegmentMeter
import com.rianstudio.designsystem.theme.RianStatusDot
import com.rianstudio.designsystem.theme.RianTheme
import com.rianstudio.designsystem.theme.RianType
import app.rianstudio.norvel.core.account.AccountSessionActions
import app.rianstudio.norvel.core.account.ChangePasswordDialog
import app.rianstudio.norvel.core.account.DeleteAccountDialog
import app.rianstudio.norvel.core.account.ManagedAiCatalog
import app.rianstudio.norvel.core.account.ManagedModelOption
import app.rianstudio.norvel.core.ui.NorvelCard
import app.rianstudio.norvel.core.account.AccountSessionState
import app.rianstudio.norvel.BuildConfig
import app.rianstudio.norvel.chat.ModelProvider
import app.rianstudio.norvel.companion.AndroidCompanionSpeaker
import app.rianstudio.norvel.companion.CompanionChatPane
import app.rianstudio.norvel.companion.CompanionDictationController
import app.rianstudio.norvel.companion.CompanionSpeaker
import app.rianstudio.norvel.companion.Dialogue
import app.rianstudio.norvel.companion.DialogueChannel
import app.rianstudio.norvel.design.R as DesignR
import app.rianstudio.norvel.core.ui.NorvelAboutSection
import app.rianstudio.norvel.core.ui.NorvelEmptyStateCard
import app.rianstudio.norvel.core.ui.NorvelHeroCard
import app.rianstudio.norvel.core.ui.NorvelNavItem
import app.rianstudio.norvel.core.ui.NorvelNavigationScaffold
import app.rianstudio.norvel.core.ui.NorvelSectionHeader
import app.rianstudio.norvel.core.ui.NorvelSegmentedGroup
import app.rianstudio.norvel.core.ui.NorvelSegmentedItem
import app.rianstudio.norvel.core.ui.NorvelStatusBanner
import app.rianstudio.norvel.core.ui.NorvelTopBar
import app.rianstudio.norvel.core.ui.ThemeMode
import app.rianstudio.norvel.core.ui.rememberThemeMode

internal enum class DeviceTab { CHAT, WORKSPACE, HOST }

@Suppress("UNUSED_PARAMETER")
@Composable
internal fun DeviceShell(
    state: AccountSessionState,
    actions: AccountSessionActions,
    followUpProvider: ModelProvider?,
    followUpGeneration: Int,
    followUpModelId: String? = followUpProvider?.modelId,
    configuredProviderCount: Int = 0,
    managedCatalog: ManagedAiCatalog? = null,
    activeManagedModel: ManagedModelOption? = null,
    onSelectManagedModel: (ManagedModelOption) -> Unit = {},
    onRefreshQuota: () -> Unit = {},
    standbyActive: Boolean = false,
    standbyBusy: Boolean = false,
    standbyNotice: String = "",
    standbyCharging: Boolean = false,
    standbyWifiLock: Boolean = false,
    standbyWakeLock: Boolean = false,
    pushWakeReady: Boolean = false,
    autoDockOnCharge: Boolean = false,
    ignoringBatteryOptimizations: Boolean = false,
    backgroundRestricted: Boolean = false,
    notificationsGranted: Boolean = true,
    onToggleStandby: () -> Unit = {},
    onOpenDockMode: () -> Unit = {},
    onToggleAutoDock: () -> Unit = {},
    onOpenBatterySettings: () -> Unit = {},
    onOpenNotificationSettings: () -> Unit = {},
    onRequestEnableCloud: () -> Unit,
    onRequestSwitchCloud: () -> Unit = onRequestEnableCloud,
    onDisableCloud: () -> Unit,
    companionConnect: () -> (suspend () -> DialogueChannel),
    openLocalDevice: (Boolean) -> Unit,
    openMemories: () -> Unit,
    openDraftTasks: (Boolean) -> Unit,
    openDraftTask: (String) -> Unit = {},
    openLocalVoice: () -> Unit,
    openLocalVision: () -> Unit,
    openLegacyChat: () -> Unit = {},
    openBackup: () -> Unit,
    openPersonaMemory: () -> Unit = {},
    openE2eeSync: () -> Unit = {},
    e2eeSyncSummary: String = "Passphrase-derived key · Tap to configure zero-knowledge sync",
    workspaceAccountControls: @Composable () -> Unit,
    reminderSettings: @Composable () -> Unit = { ReminderNoticeSettings() },
    speakerFactory: (Context, () -> Boolean) -> CompanionSpeaker = { context, hasFocus ->
        AndroidCompanionSpeaker(context, hasFocus)
    },
    dictationFactory: ((Context, () -> Boolean) -> CompanionDictationController)? = null,
) {
    val registered = state.registeredDevice
    if (registered == null) {
        UnregisteredHostScreen(state, actions, openLocalDevice, reminderSettings)
        return
    }

    var activeTab by remember { mutableStateOf(DeviceTab.CHAT) }
    var viewingSummary by remember { mutableStateOf(false) }
    var cachedDialogue by remember(state.api, registered.id) { mutableStateOf<Dialogue?>(null) }
    var cachedChannel by remember(state.api, registered.id) { mutableStateOf<DialogueChannel?>(null) }

    val navItems = remember {
        listOf(
            NorvelNavItem(
                route = DeviceTab.CHAT,
                label = "Chat",
                icon = DesignR.drawable.ic_rs_comment,
                selectedIcon = DesignR.drawable.ic_rs_comment_fill,
            ),
            NorvelNavItem(
                route = DeviceTab.WORKSPACE,
                label = "Memory",
                icon = DesignR.drawable.ic_rs_folder,
                selectedIcon = DesignR.drawable.ic_rs_folder_fill,
            ),
            NorvelNavItem(
                route = DeviceTab.HOST,
                label = "Me",
                icon = DesignR.drawable.ic_rs_person,
                selectedIcon = DesignR.drawable.ic_rs_person_fill,
            ),
        )
    }

    NorvelNavigationScaffold(
        current = activeTab,
        items = navItems,
        onSelect = { target ->
            viewingSummary = false
            activeTab = target
        },
        onReselect = {
            if (activeTab == DeviceTab.CHAT) viewingSummary = false
        },
        showNav = !(activeTab == DeviceTab.CHAT && viewingSummary),
    ) { _ ->
        when (activeTab) {
            DeviceTab.CHAT -> {
                CompanionChatPane(
                    connect = companionConnect(),
                    speakerFactory = speakerFactory,
                    dictationFactory = dictationFactory,
                    onBack = null,
                    onOpenDueReviews = { openDraftTasks(true) },
                    onOpenTask = openDraftTask,
                    onViewingSummaryChanged = { viewingSummary = it },
                    reloadSignal = followUpGeneration,
                    initialState = cachedDialogue,
                    onStateLoaded = { cachedDialogue = it },
                    initialChannel = cachedChannel,
                    onChannelReady = { cachedChannel = it },
                    headerBanner = {
                        val hasCloud = followUpProvider != null || activeManagedModel != null
                        if (!hasCloud || state.presenceIssue || state.message.isNotEmpty()) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (!hasCloud) {
                                    CloudAuthorizationStrip(
                                        followUpProvider = null,
                                        followUpModelId = null,
                                        managedEnabled = managedCatalog?.enabled == true,
                                        onRequestEnableCloud = onRequestEnableCloud,
                                        onRequestSwitchCloud = onRequestSwitchCloud,
                                        onDisableCloud = onDisableCloud,
                                    )
                                }
                                if (state.presenceIssue) {
                                    NorvelStatusBanner("Unable to update online presence. Retrying.", isError = false)
                                }
                                if (state.message.isNotEmpty()) {
                                    NorvelStatusBanner(state.message, isError = true)
                                }
                            }
                        }
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            }

            DeviceTab.WORKSPACE -> DeviceWorkspaceTab(
                state = state,
                openLocalDevice = { openLocalDevice(true) },
                openMemories = openMemories,
                openPersonaMemory = openPersonaMemory,
                openDraftTasks = openDraftTasks,
                openLocalVoice = openLocalVoice,
                openLocalVision = openLocalVision,
                workspaceAccountControls = workspaceAccountControls,
            )

            DeviceTab.HOST -> DeviceHostTab(
                state = state,
                registeredName = registered.name,
                registeredId = registered.id.toString(),
                actions = actions,
                followUpProvider = followUpProvider,
                followUpModelId = followUpModelId,
                configuredProviderCount = configuredProviderCount,
                managedCatalog = managedCatalog,
                activeManagedModel = activeManagedModel,
                onSelectManagedModel = onSelectManagedModel,
                onRefreshQuota = onRefreshQuota,
                standbyActive = standbyActive,
                standbyBusy = standbyBusy,
                standbyNotice = standbyNotice,
                standbyCharging = standbyCharging,
                standbyWifiLock = standbyWifiLock,
                standbyWakeLock = standbyWakeLock,
                pushWakeReady = pushWakeReady,
                autoDockOnCharge = autoDockOnCharge,
                ignoringBatteryOptimizations = ignoringBatteryOptimizations,
                backgroundRestricted = backgroundRestricted,
                notificationsGranted = notificationsGranted,
                onToggleStandby = onToggleStandby,
                onOpenDockMode = onOpenDockMode,
                onToggleAutoDock = onToggleAutoDock,
                onOpenBatterySettings = onOpenBatterySettings,
                onOpenNotificationSettings = onOpenNotificationSettings,
                onRequestEnableCloud = onRequestEnableCloud,
                onRequestSwitchCloud = onRequestSwitchCloud,
                onDisableCloud = onDisableCloud,
                openBackup = openBackup,
                openE2eeSync = openE2eeSync,
                e2eeSyncSummary = e2eeSyncSummary,
                reminderSettings = reminderSettings,
            )
        }
    }
}

@Composable
private fun CloudAuthorizationStrip(
    followUpProvider: ModelProvider?,
    followUpModelId: String?,
    managedEnabled: Boolean = false,
    onRequestEnableCloud: () -> Unit,
    onRequestSwitchCloud: () -> Unit,
    onDisableCloud: () -> Unit,
) {
    val activeModel = followUpModelId?.takeIf { it.isNotBlank() } ?: followUpProvider?.modelId
    Surface(
        Modifier.fillMaxWidth(),
        shape = ContinuousRoundedRectangle(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = RianDefaults.hairlineBorder(),
    ) {
        Column(
            Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (followUpProvider != null) {
                    RianStatusDot()
                } else {
                    Surface(
                        Modifier.size(28.dp),
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.surfaceContainer,
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                painterResource(DesignR.drawable.ic_rs_lock),
                                contentDescription = null,
                                modifier = Modifier.size(14.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                Text(
                    if (followUpProvider != null) {
                        "Cloud model enabled: ${followUpProvider.label} ($activeModel)"
                    } else {
                        "Device ready · Cloud model not enabled"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                if (followUpProvider == null) {
                    TextButton(
                        onClick = onRequestEnableCloud,
                        colors = RianDefaults.textButtonColors(),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(if (managedEnabled) "Use Managed Model" else "Enable Cloud Chat")
                    }
                }
            }
            if (followUpProvider != null) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(
                        onClick = onRequestSwitchCloud,
                        colors = RianDefaults.textButtonColors(),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text("Switch Model")
                    }
                    TextButton(
                        onClick = onDisableCloud,
                        colors = RianDefaults.textButtonColors(),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text("Disable Cloud Chat")
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DeviceWorkspaceTab(
    state: AccountSessionState,
    openLocalDevice: () -> Unit,
    openMemories: () -> Unit,
    openPersonaMemory: () -> Unit,
    openDraftTasks: (Boolean) -> Unit,
    openLocalVoice: () -> Unit,
    openLocalVision: () -> Unit,
    workspaceAccountControls: @Composable () -> Unit,
) {
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    Scaffold(
        modifier = Modifier.fillMaxSize().nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
        topBar = { NorvelTopBar(title = "Memory & Tasks", scrollBehavior = scrollBehavior) },
    ) { insets ->
        Box(
            Modifier.fillMaxSize().padding(insets).imePadding(),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                Modifier.widthIn(max = 840.dp).fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = RianMargin, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (state.presenceIssue) {
                    NorvelStatusBanner("Unable to update online status. Retrying.", isError = false)
                }
                if (state.message.isNotEmpty()) {
                    NorvelStatusBanner(state.message, isError = true)
                }
                NorvelHeroCard(
                    title = "Memory & Tasks",
                    metricValue = "Long-Term Memory",
                    metricUnit = null,
                    supporting = "Manage long-term memories, draft tasks, review reminders, and on-demand voice or vision queries in one place.",
                    actionLabel = "Open Tasks",
                    onAction = { openDraftTasks(false) },
                )

                NorvelSectionHeader("Tasks & Notes")
                NorvelSegmentedGroup {
                    NorvelSegmentedItem(
                        index = 0,
                        count = 4,
                        headline = "Tasks & Reviews",
                        supporting = "Create drafts, review citations, and save as encrypted memories",
                        leadingIcon = DesignR.drawable.ic_rs_list,
                        onClick = { openDraftTasks(false) },
                    )
                    NorvelSegmentedItem(
                        index = 1,
                        count = 4,
                        headline = "Due Review Queue",
                        supporting = "Handle due or snoozed review reminders",
                        leadingIcon = DesignR.drawable.ic_rs_bell,
                        onClick = { openDraftTasks(true) },
                    )
                    NorvelSegmentedItem(
                        index = 2,
                        count = 4,
                        headline = "Memories & Notes",
                        supporting = "Search, read, and edit local long-term memories",
                        leadingIcon = DesignR.drawable.ic_rs_file,
                        onClick = openMemories,
                    )
                    NorvelSegmentedItem(
                        index = 3,
                        count = 4,
                        headline = "Persona & Episodic Memory",
                        supporting = "View and tune Norvel's style anchors and episodic timeline",
                        leadingIcon = DesignR.drawable.ic_rs_person,
                        onClick = openPersonaMemory,
                    )
                }

                NorvelSectionHeader("Local Voice & Vision")
                NorvelSegmentedGroup {
                    NorvelSegmentedItem(
                        index = 0,
                        count = 2,
                        headline = "Local Voice Tools",
                        supporting = "Offline speech recognition and read-aloud testing (use the Chat tab for voice dialogue)",
                        leadingIcon = DesignR.drawable.ic_rs_comment,
                        onClick = openLocalVoice,
                    )
                    NorvelSegmentedItem(
                        index = 1,
                        count = 2,
                        headline = "Single Vision Query",
                        supporting = "Explicitly start camera preview and stop anytime",
                        leadingIcon = DesignR.drawable.ic_rs_camera,
                        onClick = openLocalVision,
                    )
                }

                NorvelSectionHeader("Local Workspace & Tasks")
                NorvelSegmentedGroup {
                    NorvelSegmentedItem(
                        index = 0,
                        count = 1,
                        headline = "Open Local Workspace",
                        supporting = "Quickly save local notes and inspect device status",
                        leadingIcon = DesignR.drawable.ic_rs_home,
                        onClick = openLocalDevice,
                    )
                }
                NorvelCard(shape = ContinuousRoundedRectangle(20.dp)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            "Generate drafts for account tasks, or assign unclaimed local tasks to this account.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        workspaceAccountControls()
                    }
                }
                Spacer(Modifier.height(16.dp))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun DeviceHostTab(
    state: AccountSessionState,
    registeredName: String,
    registeredId: String,
    actions: AccountSessionActions,
    followUpProvider: ModelProvider?,
    followUpModelId: String?,
    configuredProviderCount: Int,
    managedCatalog: ManagedAiCatalog? = null,
    activeManagedModel: ManagedModelOption? = null,
    onSelectManagedModel: (ManagedModelOption) -> Unit = {},
    onRefreshQuota: () -> Unit = {},
    standbyActive: Boolean,
    standbyBusy: Boolean,
    standbyNotice: String,
    standbyCharging: Boolean,
    standbyWifiLock: Boolean,
    standbyWakeLock: Boolean,
    pushWakeReady: Boolean,
    autoDockOnCharge: Boolean,
    ignoringBatteryOptimizations: Boolean,
    backgroundRestricted: Boolean,
    notificationsGranted: Boolean,
    onToggleStandby: () -> Unit,
    onOpenDockMode: () -> Unit,
    onToggleAutoDock: () -> Unit,
    onOpenBatterySettings: () -> Unit,
    onOpenNotificationSettings: () -> Unit,
    onRequestEnableCloud: () -> Unit,
    onRequestSwitchCloud: () -> Unit,
    onDisableCloud: () -> Unit,
    openBackup: () -> Unit,
    openE2eeSync: () -> Unit,
    e2eeSyncSummary: String,
    reminderSettings: @Composable () -> Unit,
) {
    val (themeMode, setThemeMode) = rememberThemeMode()
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    var showId by remember(registeredId) { mutableStateOf(false) }
    var nameDraft by remember(registeredId) { mutableStateOf<String?>(null) }
    var companionExpanded by remember(registeredId) { mutableStateOf(standbyActive) }
    var changePasswordOpen by remember { mutableStateOf(false) }
    var deleteAccountOpen by remember { mutableStateOf(false) }
    var passwordNotice by remember { mutableStateOf("") }

    Scaffold(
        modifier = Modifier.fillMaxSize().nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
        topBar = { NorvelTopBar(title = "Me", scrollBehavior = scrollBehavior) },
    ) { insets ->
        Box(
            Modifier.fillMaxSize().padding(insets).imePadding(),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                Modifier.widthIn(max = 840.dp).fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = RianMargin, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (state.busy) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = RianDefaults.progress)
                }
                if (state.presenceIssue) {
                    NorvelStatusBanner("Unable to update online status. Retrying.", isError = false)
                }
                if (state.message.isNotEmpty()) {
                    NorvelStatusBanner(state.message, isError = true)
                }

                val hasCloud = followUpProvider != null || activeManagedModel != null
                NorvelHeroCard(
                    title = if (state.presenceIssue) "Syncing online status…" else "Norvel · Online",
                    metricValue = registeredName,
                    metricUnit = when {
                        activeManagedModel != null -> "Managed model ready"
                        followUpProvider != null -> "Cloud model ready"
                        else -> "On-device ready"
                    },
                    supporting = "Account ${state.username.ifBlank { "current user" }} · Encrypted locally; your chats and long-term memories belong to you.",
                    actionLabel = when {
                        hasCloud -> "Disable Cloud Chat"
                        managedCatalog?.enabled == true -> "Use Managed Model"
                        else -> "Enable Cloud Chat"
                    },
                    onAction = if (hasCloud) onDisableCloud else onRequestEnableCloud,
                )

                NorvelSectionHeader("Account & Models")
                NorvelCard(shape = ContinuousRoundedRectangle(20.dp)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("This device is registered to this account", style = MaterialTheme.typography.titleSmall)
                        val draft = nameDraft
                        if (draft == null) {
                            Text(registeredName, style = MaterialTheme.typography.titleMedium)
                            if (showId) {
                                SelectionContainer {
                                    Text(
                                        "Device ID: $registeredId",
                                        style = RianType.mono,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton(
                                    onClick = { showId = !showId },
                                    colors = RianDefaults.textButtonColors(),
                                ) {
                                    Text(if (showId) "Hide Device ID" else "Show Device ID")
                                }
                                TextButton(
                                    onClick = { nameDraft = registeredName },
                                    enabled = !state.busy,
                                    colors = RianDefaults.textButtonColors(),
                                ) {
                                    Text("Rename Device")
                                }
                            }
                        } else {
                            OutlinedTextField(
                                value = draft,
                                onValueChange = { if (it.length <= 64) nameDraft = it },
                                label = { Text("Device name") },
                                singleLine = true,
                                enabled = !state.busy,
                                modifier = Modifier.fillMaxWidth(),
                                shape = MaterialTheme.shapes.medium,
                                colors = RianDefaults.textFieldColors(),
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    enabled = !state.busy && draft.isNotBlank(),
                                    onClick = {
                                        val target = draft.trim()
                                        if (target.isNotEmpty()) {
                                            actions.renameDevice(target)
                                            nameDraft = null
                                        }
                                    },
                                    shapes = ButtonDefaults.shapes(),
                                ) { Text("Save Name") }
                                TextButton(
                                    onClick = { nameDraft = null },
                                    enabled = !state.busy,
                                    colors = RianDefaults.textButtonColors(),
                                ) { Text("Cancel") }
                            }
                        }
                        if (managedCatalog?.enabled == true && managedCatalog.models.isNotEmpty()) {
                            Text(
                                if (activeManagedModel != null) {
                                    "Active managed model: ${activeManagedModel.label}"
                                } else {
                                    "Managed Cloud Models (no API key needed)"
                                },
                                style = MaterialTheme.typography.titleSmall,
                            )
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                managedCatalog.models.forEach { option ->
                                    FilterChip(
                                        selected = activeManagedModel?.id == option.id && followUpProvider == null,
                                        onClick = { onSelectManagedModel(option) },
                                        label = { Text(option.label) },
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    )
                                }
                            }
                            managedCatalog.quota?.let { q ->
                                Row(
                                    Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    val tierLabel = if (q.tier == "free") "Free" else q.tier
                                    Text(
                                        "$tierLabel · Today ${q.dailyRequestsUsed}/${q.dailyRequestLimit} · Month ${q.monthlyTokensUsed}/${q.monthlyTokenLimit} tokens",
                                        style = RianType.mono,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.weight(1f),
                                    )
                                    TextButton(
                                        onClick = onRefreshQuota,
                                        colors = RianDefaults.textButtonColors(),
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    ) {
                                        Text("Refresh Quota")
                                    }
                                }
                            }
                            TextButton(
                                onClick = onRequestSwitchCloud,
                                colors = RianDefaults.textButtonColors(),
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text("Bring Your Own API Key (Advanced)")
                            }
                        }
                        if (followUpProvider != null) {
                            val activeModel = followUpModelId?.takeIf { it.isNotBlank() } ?: followUpProvider.modelId
                            Text(
                                "Cloud model enabled: ${followUpProvider.label} ($activeModel)",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                if (configuredProviderCount > 0) {
                                    "$configuredProviderCount provider config${if (configuredProviderCount == 1) "" else "s"} saved locally. Switching providers or models keeps the same conversation and Shared Memory."
                                } else {
                                    "Switching cloud models keeps the same conversation, persona, and Shared Memory intact."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            TextButton(
                                onClick = onRequestSwitchCloud,
                                colors = RianDefaults.textButtonColors(),
                            ) {
                                Text("Switch Model")
                            }
                        } else if (configuredProviderCount > 0 && activeManagedModel == null) {
                            Text(
                                "$configuredProviderCount AI provider key${if (configuredProviderCount == 1) "" else "s"} saved locally. Enable from the Chat tab or above.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                NorvelSectionHeader("Backup & Reminders")
                NorvelSegmentedGroup {
                    NorvelSegmentedItem(
                        index = 0,
                        count = 2,
                        headline = "E2EE Cloud Sync",
                        supporting = e2eeSyncSummary,
                        leadingIcon = DesignR.drawable.ic_rs_refresh,
                        onClick = openE2eeSync,
                    )
                    NorvelSegmentedItem(
                        index = 1,
                        count = 2,
                        headline = "Encrypted Backup & Recovery",
                        supporting = "Export recovery-key backups or rehearse restoring local memories from ciphertext",
                        leadingIcon = DesignR.drawable.ic_rs_lock,
                        onClick = openBackup,
                    )
                }
                NorvelCard(shape = ContinuousRoundedRectangle(20.dp)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            "Due review reminders are processed after authorization and unlock. System battery policies may delay notification delivery.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        reminderSettings()
                    }
                }

                NorvelSectionHeader("Appearance")
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    ThemeMode.entries.forEachIndexed { index, mode ->
                        SegmentedButton(
                            selected = themeMode == mode,
                            onClick = { setThemeMode(mode) },
                            shape = SegmentedButtonDefaults.itemShape(index, ThemeMode.entries.size),
                        ) { Text(mode.label) }
                    }
                }

                NorvelSectionHeader("Advanced · Dedicated Device & Companion Mode")
                NorvelSegmentedGroup {
                    NorvelSegmentedItem(
                        index = 0,
                        count = 1,
                        headline = if (companionExpanded) "Hide Dedicated Device & Companion Mode" else "Show Dedicated Device & Companion Mode",
                        supporting = if (standbyActive) {
                            "Lock-screen standby active · Configure dock mode and power policies"
                        } else {
                            "Expand only if using a spare phone as a dedicated companion terminal"
                        },
                        leadingIcon = DesignR.drawable.ic_rs_tools,
                        onClick = { companionExpanded = !companionExpanded },
                    )
                }
                if (companionExpanded) {
                    HostSetupChecklistCard(
                        hasModel = followUpProvider != null,
                        standbyActive = standbyActive,
                        batteryUnrestricted = ignoringBatteryOptimizations && !backgroundRestricted,
                        autoDockOnCharge = autoDockOnCharge,
                        standbyBusy = standbyBusy || state.busy,
                        onConfigureModel = onRequestEnableCloud,
                        onEnableStandby = onToggleStandby,
                        onOpenBatterySettings = onOpenBatterySettings,
                        onEnableAutoDock = onToggleAutoDock,
                    )
                    if (standbyNotice.isNotEmpty()) {
                        NorvelStatusBanner(standbyNotice, isError = false)
                    }
                    if (backgroundRestricted) {
                        NorvelStatusBanner(
                            "Background execution is restricted by the system, which blocks network access when locked. Tap \"Battery Optimization\" below and set it to Unrestricted.",
                            isError = true,
                        )
                    }
                    val standbyLockSummary = buildList {
                        if (standbyWakeLock) add("CPU wake lock")
                        if (standbyWifiLock) add("Wi-Fi lock")
                        add("25s alarm fallback")
                    }.joinToString(" · ")
                    NorvelSegmentedGroup {
                        NorvelSegmentedItem(
                            index = 0,
                            count = 5,
                            headline = "Keep Connected While Locked",
                            supporting = when {
                                standbyActive && standbyCharging -> "Enabled · Plugged-in keep-alive ($standbyLockSummary)"
                                standbyActive -> "Enabled · Battery keep-alive ($standbyLockSummary · plugging in recommended)"
                                else -> "Disabled · Host disconnects when locked or leaving this page"
                            },
                            leadingIcon = DesignR.drawable.ic_rs_link,
                            enabled = !standbyBusy && !state.busy,
                            onClick = onToggleStandby,
                        )
                        NorvelSegmentedItem(
                            index = 1,
                            count = 5,
                            headline = "Enter Charging Dock Mode",
                            supporting = "Dimmed burn-in-safe clock · Keeps screen awake and standby active for plugged-in companion devices",
                            leadingIcon = DesignR.drawable.ic_rs_home,
                            onClick = onOpenDockMode,
                        )
                        NorvelSegmentedItem(
                            index = 2,
                            count = 5,
                            headline = "Auto-Dock When Charging",
                            supporting = if (autoDockOnCharge) {
                                "Enabled · Automatically launches Dock Mode when plugged in"
                            } else {
                                "Disabled · Use the entry above to start Dock Mode manually"
                            },
                            leadingIcon = DesignR.drawable.ic_rs_tools,
                            onClick = onToggleAutoDock,
                        )
                        NorvelSegmentedItem(
                            index = 3,
                            count = 5,
                            headline = "Battery Optimization",
                            supporting = when {
                                backgroundRestricted -> "Restricted by system (no background network) · Tap to allow in Settings"
                                ignoringBatteryOptimizations -> "Unrestricted · Less likely to be suspended when screen is off"
                                else -> "Battery-restricted · Tap to allow unrestricted background use in Settings"
                            },
                            leadingIcon = DesignR.drawable.ic_rs_tools,
                            onClick = onOpenBatterySettings,
                        )
                        NorvelSegmentedItem(
                            index = 4,
                            count = 5,
                            headline = "Standby Notification Permission",
                            supporting = if (notificationsGranted) {
                                "Allowed · Foreground standby notification keeps the service active"
                            } else {
                                "Not granted · Blocking notifications increases system kills; tap to allow in Settings"
                            },
                            leadingIcon = DesignR.drawable.ic_rs_bell,
                            onClick = onOpenNotificationSettings,
                        )
                    }
                    Text(
                        buildString {
                            append(
                                when {
                                    standbyActive && pushWakeReady -> "GMS remote wake registered (server can wake host when offline)."
                                    standbyActive -> "Running in local foreground standby (no GMS/Firebase wake config detected)."
                                    else -> "Enabling \"Keep Connected While Locked\" registers remote wake automatically when GMS and Firebase are configured."
                                },
                            )
                            append(" Using Dock Mode or locking the app in Recents is recommended; unconditional 24/7 residency on Android is not guaranteed.")
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }

                NorvelSectionHeader("About & Privacy")
                NorvelAboutSection(
                    appName = "Norvel",
                    versionName = BuildConfig.VERSION_NAME,
                    privacySummary = "Chats, Shared Memory, notes, and tasks are stored locally first in an encrypted SQLCipher database. Cloud models receive only the context required when sending messages or compressing history. Channels close when leaving the foreground unless Dedicated Device & Companion Mode is explicitly enabled above.",
                )

                if (passwordNotice.isNotEmpty()) {
                    NorvelStatusBanner(passwordNotice, isError = false)
                }

                Spacer(Modifier.height(4.dp))
                NorvelSegmentedGroup {
                    NorvelSegmentedItem(
                        index = 0,
                        count = 3,
                        headline = "Change Password",
                        supporting = "This host stays signed in while other signed-in devices must re-authenticate",
                        leadingIcon = DesignR.drawable.ic_rs_lock,
                        enabled = !state.busy,
                        onClick = { changePasswordOpen = true },
                    )
                    NorvelSegmentedItem(
                        index = 1,
                        count = 3,
                        headline = "Sign Out",
                        supporting = state.username.takeIf { it.isNotBlank() },
                        leadingIcon = DesignR.drawable.ic_rs_close,
                        destructive = true,
                        enabled = !state.busy,
                        onClick = actions.signOut,
                    )
                    NorvelSegmentedItem(
                        index = 2,
                        count = 3,
                        headline = "Delete Account",
                        supporting = "Permanently delete cloud account and registered devices",
                        leadingIcon = DesignR.drawable.ic_rs_delete,
                        destructive = true,
                        enabled = !state.busy,
                        onClick = { deleteAccountOpen = true },
                    )
                }
                if (changePasswordOpen) {
                    ChangePasswordDialog(
                        onDismiss = { changePasswordOpen = false },
                        onSubmit = { cur, next, done ->
                            actions.changePassword(cur, next) { err ->
                                if (err == null) {
                                    passwordNotice = "Password updated. Other device sessions have been signed out."
                                }
                                done(err)
                            }
                        },
                    )
                }
                if (deleteAccountOpen) {
                    DeleteAccountDialog(
                        username = state.username,
                        onDismiss = { deleteAccountOpen = false },
                        onSubmit = actions.deleteAccount,
                    )
                }
                Spacer(Modifier.height(16.dp))
            }
        }
    }
}

@Composable
private fun HostSetupChecklistCard(
    hasModel: Boolean,
    standbyActive: Boolean,
    batteryUnrestricted: Boolean,
    autoDockOnCharge: Boolean,
    standbyBusy: Boolean,
    onConfigureModel: () -> Unit,
    onEnableStandby: () -> Unit,
    onOpenBatterySettings: () -> Unit,
    onEnableAutoDock: () -> Unit,
) {
    val steps = listOf(
        Triple(hasModel, "Configure AI model", "Configure" to onConfigureModel),
        Triple(standbyActive, "Enable Keep Connected While Locked", "Enable" to onEnableStandby),
        Triple(batteryUnrestricted, "Set battery optimization to Unrestricted", "Settings" to onOpenBatterySettings),
        Triple(autoDockOnCharge, "Enable Auto-Dock When Charging", "Enable" to onEnableAutoDock),
    )
    val readyCount = steps.count { it.first }
    if (readyCount == steps.size) return

    NorvelSectionHeader("Dedicated Host Setup Guide")
    NorvelCard(shape = ContinuousRoundedRectangle(20.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                "Host readiness ($readyCount / ${steps.size})",
                style = MaterialTheme.typography.titleSmall,
            )
            RianSegmentMeter(
                lit = readyCount,
                cells = steps.size,
                label = "Host readiness $readyCount / ${steps.size}",
            )
            Text(
                "Complete these steps, then plug in the device to use it as a reliable long-term host:",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            for ((done, title, action) in steps) {
                if (!done) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            title,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(
                            enabled = !standbyBusy,
                            onClick = action.second,
                            colors = RianDefaults.textButtonColors(),
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(action.first)
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun UnregisteredHostScreen(
    state: AccountSessionState,
    actions: AccountSessionActions,
    openLocalDevice: (Boolean) -> Unit,
    reminderSettings: @Composable () -> Unit,
) {
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    Scaffold(
        modifier = Modifier.fillMaxSize().nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
        topBar = { NorvelTopBar(title = "Norvel Device", scrollBehavior = scrollBehavior) },
    ) { insets ->
        Box(Modifier.fillMaxSize().padding(insets).imePadding(), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = 640.dp).fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = RianMargin, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (state.username.isNotBlank()) {
                    Text(state.username, style = MaterialTheme.typography.titleMedium)
                }
                if (state.busy) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = RianDefaults.progress)
                }
                if (state.message.isNotEmpty()) {
                    NorvelStatusBanner(state.message, isError = true)
                }
                if (!state.busy) {
                    NorvelEmptyStateCard(
                        title = "Host registration incomplete",
                        description = "Signed in, but this device is not registered yet.",
                        icon = DesignR.drawable.ic_rs_link,
                        actions = {
                            Button(
                                onClick = actions.refreshDevices,
                                enabled = !state.busy,
                                shapes = ButtonDefaults.shapes(),
                                modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                            ) { Text("Register Device") }
                            OutlinedButton(
                                onClick = { openLocalDevice(false) },
                                enabled = !state.busy,
                                colors = RianDefaults.outlinedButtonColors(),
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            ) { Text("Open Local Workspace") }
                        },
                    )
                } else {
                    Button(
                        onClick = actions.refreshDevices,
                        enabled = false,
                        shapes = ButtonDefaults.shapes(),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                    ) { Text("Register Device") }
                    OutlinedButton(
                        onClick = { openLocalDevice(false) },
                        enabled = false,
                        colors = RianDefaults.outlinedButtonColors(),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    ) { Text("Open Local Workspace") }
                }
                reminderSettings()
                NorvelSegmentedGroup {
                    NorvelSegmentedItem(
                        index = 0,
                        count = 1,
                        headline = "Sign Out",
                        destructive = true,
                        enabled = !state.busy,
                        onClick = actions.signOut,
                    )
                }
            }
        }
    }
}
