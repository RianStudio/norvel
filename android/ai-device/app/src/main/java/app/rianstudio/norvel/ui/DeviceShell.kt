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
import app.rianstudio.norvel.core.ui.AppLanguage
import app.rianstudio.norvel.core.ui.NorvelAboutSection
import app.rianstudio.norvel.core.ui.NorvelEmptyStateCard
import app.rianstudio.norvel.core.ui.NorvelHeroCard
import app.rianstudio.norvel.core.ui.NorvelLocalized
import app.rianstudio.norvel.core.ui.NorvelNavItem
import app.rianstudio.norvel.core.ui.NorvelNavigationScaffold
import app.rianstudio.norvel.core.ui.NorvelSectionHeader
import app.rianstudio.norvel.core.ui.NorvelSegmentedGroup
import app.rianstudio.norvel.core.ui.NorvelSegmentedItem
import app.rianstudio.norvel.core.ui.NorvelStatusBanner
import app.rianstudio.norvel.core.ui.NorvelTopBar
import app.rianstudio.norvel.core.ui.ThemeMode
import app.rianstudio.norvel.core.ui.displayLabel
import app.rianstudio.norvel.core.ui.norvelResources
import app.rianstudio.norvel.core.ui.norvelString
import app.rianstudio.norvel.core.ui.rememberAppLanguage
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
    NorvelLocalized {
    val registered = state.registeredDevice
    if (registered == null) {
        UnregisteredHostScreen(state, actions, openLocalDevice, reminderSettings)
        return@NorvelLocalized
    }

    var activeTab by remember { mutableStateOf(DeviceTab.CHAT) }
    var viewingSummary by remember { mutableStateOf(false) }
    var cachedDialogue by remember(state.api, registered.id) { mutableStateOf<Dialogue?>(null) }
    var cachedChannel by remember(state.api, registered.id) { mutableStateOf<DialogueChannel?>(null) }

    val chatLabel = norvelString(DesignR.string.norvel_nav_chat)
    val memoryLabel = norvelString(DesignR.string.norvel_nav_memory)
    val meLabel = norvelString(DesignR.string.norvel_nav_me)
    val navItems = remember(chatLabel, memoryLabel, meLabel) {
        listOf(
            NorvelNavItem(
                route = DeviceTab.CHAT,
                label = chatLabel,
                icon = DesignR.drawable.ic_rs_comment,
                selectedIcon = DesignR.drawable.ic_rs_comment_fill,
            ),
            NorvelNavItem(
                route = DeviceTab.WORKSPACE,
                label = memoryLabel,
                icon = DesignR.drawable.ic_rs_folder,
                selectedIcon = DesignR.drawable.ic_rs_folder_fill,
            ),
            NorvelNavItem(
                route = DeviceTab.HOST,
                label = meLabel,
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
                                    NorvelStatusBanner(norvelString(DesignR.string.norvel_presence_retrying), isError = false)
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
                        norvelString(DesignR.string.norvel_cloud_enabled_fmt, followUpProvider.label, activeModel.orEmpty())
                    } else {
                        norvelString(DesignR.string.norvel_cloud_not_enabled)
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
                        Text(if (managedEnabled) norvelString(DesignR.string.norvel_cloud_use_managed) else norvelString(DesignR.string.norvel_cloud_enable))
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
                        Text(norvelString(DesignR.string.norvel_cloud_switch))
                    }
                    TextButton(
                        onClick = onDisableCloud,
                        colors = RianDefaults.textButtonColors(),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(norvelString(DesignR.string.norvel_cloud_disable))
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
        topBar = { NorvelTopBar(title = norvelString(DesignR.string.norvel_workspace_title), scrollBehavior = scrollBehavior) },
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
                    NorvelStatusBanner(norvelString(DesignR.string.norvel_status_retrying), isError = false)
                }
                if (state.message.isNotEmpty()) {
                    NorvelStatusBanner(state.message, isError = true)
                }
                NorvelHeroCard(
                    title = norvelString(DesignR.string.norvel_workspace_title),
                    metricValue = norvelString(DesignR.string.norvel_workspace_hero_metric),
                    metricUnit = null,
                    supporting = norvelString(DesignR.string.norvel_workspace_hero_supporting),
                    actionLabel = norvelString(DesignR.string.norvel_workspace_open_tasks),
                    onAction = { openDraftTasks(false) },
                )

                NorvelSectionHeader(norvelString(DesignR.string.norvel_section_tasks_notes))
                NorvelSegmentedGroup {
                    NorvelSegmentedItem(
                        index = 0,
                        count = 4,
                        headline = norvelString(DesignR.string.norvel_item_tasks_reviews),
                        supporting = norvelString(DesignR.string.norvel_item_tasks_reviews_sub),
                        leadingIcon = DesignR.drawable.ic_rs_list,
                        onClick = { openDraftTasks(false) },
                    )
                    NorvelSegmentedItem(
                        index = 1,
                        count = 4,
                        headline = norvelString(DesignR.string.norvel_item_due_reviews),
                        supporting = norvelString(DesignR.string.norvel_item_due_reviews_sub),
                        leadingIcon = DesignR.drawable.ic_rs_bell,
                        onClick = { openDraftTasks(true) },
                    )
                    NorvelSegmentedItem(
                        index = 2,
                        count = 4,
                        headline = norvelString(DesignR.string.norvel_item_memories_notes),
                        supporting = norvelString(DesignR.string.norvel_item_memories_notes_sub),
                        leadingIcon = DesignR.drawable.ic_rs_file,
                        onClick = openMemories,
                    )
                    NorvelSegmentedItem(
                        index = 3,
                        count = 4,
                        headline = norvelString(DesignR.string.norvel_item_persona_memory),
                        supporting = norvelString(DesignR.string.norvel_item_persona_memory_sub),
                        leadingIcon = DesignR.drawable.ic_rs_person,
                        onClick = openPersonaMemory,
                    )
                }

                NorvelSectionHeader(norvelString(DesignR.string.norvel_section_voice_vision))
                NorvelSegmentedGroup {
                    NorvelSegmentedItem(
                        index = 0,
                        count = 2,
                        headline = norvelString(DesignR.string.norvel_item_local_voice),
                        supporting = norvelString(DesignR.string.norvel_item_local_voice_sub),
                        leadingIcon = DesignR.drawable.ic_rs_comment,
                        onClick = openLocalVoice,
                    )
                    NorvelSegmentedItem(
                        index = 1,
                        count = 2,
                        headline = norvelString(DesignR.string.norvel_item_local_vision),
                        supporting = norvelString(DesignR.string.norvel_item_local_vision_sub),
                        leadingIcon = DesignR.drawable.ic_rs_camera,
                        onClick = openLocalVision,
                    )
                }

                NorvelSectionHeader(norvelString(DesignR.string.norvel_section_local_workspace))
                NorvelSegmentedGroup {
                    NorvelSegmentedItem(
                        index = 0,
                        count = 1,
                        headline = norvelString(DesignR.string.norvel_item_open_local_workspace),
                        supporting = norvelString(DesignR.string.norvel_item_open_local_workspace_sub),
                        leadingIcon = DesignR.drawable.ic_rs_home,
                        onClick = openLocalDevice,
                    )
                }
                NorvelCard(shape = ContinuousRoundedRectangle(20.dp)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            norvelString(DesignR.string.norvel_workspace_account_controls_hint),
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
    val (appLanguage, setAppLanguage) = rememberAppLanguage()
    val norvelRes = norvelResources()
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
        topBar = { NorvelTopBar(title = norvelString(DesignR.string.norvel_nav_me), scrollBehavior = scrollBehavior) },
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
                    NorvelStatusBanner(norvelString(DesignR.string.norvel_status_retrying), isError = false)
                }
                if (state.message.isNotEmpty()) {
                    NorvelStatusBanner(state.message, isError = true)
                }

                val hasCloud = followUpProvider != null || activeManagedModel != null
                NorvelHeroCard(
                    title = if (state.presenceIssue) norvelString(DesignR.string.norvel_host_hero_syncing) else norvelString(DesignR.string.norvel_host_hero_online),
                    metricValue = registeredName,
                    metricUnit = when {
                        activeManagedModel != null -> norvelString(DesignR.string.norvel_host_metric_managed_ready)
                        followUpProvider != null -> norvelString(DesignR.string.norvel_host_metric_cloud_ready)
                        else -> norvelString(DesignR.string.norvel_host_metric_local_ready)
                    },
                    supporting = norvelString(
                        DesignR.string.norvel_host_hero_supporting_fmt,
                        state.username.ifBlank { norvelString(DesignR.string.norvel_host_current_user) },
                    ),
                    actionLabel = when {
                        hasCloud -> norvelString(DesignR.string.norvel_cloud_disable)
                        managedCatalog?.enabled == true -> norvelString(DesignR.string.norvel_cloud_use_managed)
                        else -> norvelString(DesignR.string.norvel_cloud_enable)
                    },
                    onAction = if (hasCloud) onDisableCloud else onRequestEnableCloud,
                )

                NorvelSectionHeader(norvelString(DesignR.string.norvel_section_account_models))
                NorvelCard(shape = ContinuousRoundedRectangle(20.dp)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(norvelString(DesignR.string.norvel_device_registered_here), style = MaterialTheme.typography.titleSmall)
                        val draft = nameDraft
                        if (draft == null) {
                            Text(registeredName, style = MaterialTheme.typography.titleMedium)
                            if (showId) {
                                SelectionContainer {
                                    Text(
                                        norvelString(DesignR.string.norvel_device_id_label_fmt, registeredId),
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
                                    Text(if (showId) norvelString(DesignR.string.norvel_hide_device_id) else norvelString(DesignR.string.norvel_show_device_id))
                                }
                                TextButton(
                                    onClick = { nameDraft = registeredName },
                                    enabled = !state.busy,
                                    colors = RianDefaults.textButtonColors(),
                                ) {
                                    Text(norvelString(DesignR.string.norvel_rename_device))
                                }
                            }
                        } else {
                            OutlinedTextField(
                                value = draft,
                                onValueChange = { if (it.length <= 64) nameDraft = it },
                                label = { Text(norvelString(DesignR.string.norvel_device_name_label)) },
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
                                ) { Text(norvelString(DesignR.string.norvel_save_name)) }
                                TextButton(
                                    onClick = { nameDraft = null },
                                    enabled = !state.busy,
                                    colors = RianDefaults.textButtonColors(),
                                ) { Text(norvelString(DesignR.string.norvel_action_cancel)) }
                            }
                        }
                        if (managedCatalog?.enabled == true && managedCatalog.models.isNotEmpty()) {
                            Text(
                                if (activeManagedModel != null) {
                                    norvelString(DesignR.string.norvel_managed_active_model_fmt, activeManagedModel.label)
                                } else {
                                    norvelString(DesignR.string.norvel_managed_models_available)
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
                                    val tierLabel = if (q.tier == "free") norvelString(DesignR.string.norvel_quota_tier_free) else q.tier
                                    Text(
                                        norvelString(
                                            DesignR.string.norvel_quota_summary_fmt,
                                            tierLabel,
                                            q.dailyRequestsUsed,
                                            q.dailyRequestLimit,
                                            q.monthlyTokensUsed,
                                            q.monthlyTokenLimit,
                                        ),
                                        style = RianType.mono,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.weight(1f),
                                    )
                                    TextButton(
                                        onClick = onRefreshQuota,
                                        colors = RianDefaults.textButtonColors(),
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    ) {
                                        Text(norvelString(DesignR.string.norvel_refresh_quota))
                                    }
                                }
                            }
                            TextButton(
                                onClick = onRequestSwitchCloud,
                                colors = RianDefaults.textButtonColors(),
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text(norvelString(DesignR.string.norvel_byok_advanced))
                            }
                        }
                        if (followUpProvider != null) {
                            val activeModel = followUpModelId?.takeIf { it.isNotBlank() } ?: followUpProvider.modelId
                            Text(
                                norvelString(DesignR.string.norvel_cloud_enabled_fmt, followUpProvider.label, activeModel),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                when {
                                    configuredProviderCount == 1 -> norvelString(DesignR.string.norvel_cloud_configs_saved_one_fmt, configuredProviderCount)
                                    configuredProviderCount > 1 -> norvelString(DesignR.string.norvel_cloud_configs_saved_other_fmt, configuredProviderCount)
                                    else -> norvelString(DesignR.string.norvel_cloud_switching_keeps_memory)
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            TextButton(
                                onClick = onRequestSwitchCloud,
                                colors = RianDefaults.textButtonColors(),
                            ) {
                                Text(norvelString(DesignR.string.norvel_cloud_switch))
                            }
                        } else if (configuredProviderCount > 0 && activeManagedModel == null) {
                            Text(
                                if (configuredProviderCount == 1) {
                                    norvelString(DesignR.string.norvel_cloud_keys_saved_one_fmt, configuredProviderCount)
                                } else {
                                    norvelString(DesignR.string.norvel_cloud_keys_saved_other_fmt, configuredProviderCount)
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                NorvelSectionHeader(norvelString(DesignR.string.norvel_section_backup_reminders))
                NorvelSegmentedGroup {
                    NorvelSegmentedItem(
                        index = 0,
                        count = 2,
                        headline = norvelString(DesignR.string.norvel_item_e2ee_sync),
                        supporting = e2eeSyncSummary,
                        leadingIcon = DesignR.drawable.ic_rs_refresh,
                        onClick = openE2eeSync,
                    )
                    NorvelSegmentedItem(
                        index = 1,
                        count = 2,
                        headline = norvelString(DesignR.string.norvel_item_backup_recovery),
                        supporting = norvelString(DesignR.string.norvel_item_backup_recovery_sub),
                        leadingIcon = DesignR.drawable.ic_rs_lock,
                        onClick = openBackup,
                    )
                }
                NorvelCard(shape = ContinuousRoundedRectangle(20.dp)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            norvelString(DesignR.string.norvel_due_reminders_disclaimer),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        reminderSettings()
                    }
                }

                NorvelSectionHeader(norvelString(DesignR.string.norvel_section_appearance))
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    ThemeMode.entries.forEachIndexed { index, mode ->
                        SegmentedButton(
                            selected = themeMode == mode,
                            onClick = { setThemeMode(mode) },
                            shape = SegmentedButtonDefaults.itemShape(index, ThemeMode.entries.size),
                        ) { Text(norvelString(mode.labelRes)) }
                    }
                }
                Text(
                    norvelString(DesignR.string.norvel_language_label),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AppLanguage.entries.forEach { lang ->
                        FilterChip(
                            selected = appLanguage == lang,
                            onClick = { setAppLanguage(lang) },
                            label = { Text(lang.displayLabel(norvelRes)) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        )
                    }
                }

                NorvelSectionHeader(norvelString(DesignR.string.norvel_section_companion_advanced))
                NorvelSegmentedGroup {
                    NorvelSegmentedItem(
                        index = 0,
                        count = 1,
                        headline = if (companionExpanded) norvelString(DesignR.string.norvel_companion_hide) else norvelString(DesignR.string.norvel_companion_show),
                        supporting = if (standbyActive) {
                            norvelString(DesignR.string.norvel_companion_active_sub)
                        } else {
                            norvelString(DesignR.string.norvel_companion_inactive_sub)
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
                            norvelString(DesignR.string.norvel_background_restricted_banner),
                            isError = true,
                        )
                    }
                    val standbyLockSummary = listOfNotNull(
                        if (standbyWakeLock) norvelString(DesignR.string.norvel_standby_cpu_lock) else null,
                        if (standbyWifiLock) norvelString(DesignR.string.norvel_standby_wifi_lock) else null,
                        norvelString(DesignR.string.norvel_standby_alarm_fallback),
                    ).joinToString(" · ")
                    NorvelSegmentedGroup {
                        NorvelSegmentedItem(
                            index = 0,
                            count = 5,
                            headline = norvelString(DesignR.string.norvel_standby_keep_connected),
                            supporting = when {
                                standbyActive && standbyCharging -> norvelString(DesignR.string.norvel_standby_enabled_charging_fmt, standbyLockSummary)
                                standbyActive -> norvelString(DesignR.string.norvel_standby_enabled_battery_fmt, standbyLockSummary)
                                else -> norvelString(DesignR.string.norvel_standby_disabled_sub)
                            },
                            leadingIcon = DesignR.drawable.ic_rs_link,
                            enabled = !standbyBusy && !state.busy,
                            onClick = onToggleStandby,
                        )
                        NorvelSegmentedItem(
                            index = 1,
                            count = 5,
                            headline = norvelString(DesignR.string.norvel_standby_dock_mode),
                            supporting = norvelString(DesignR.string.norvel_standby_dock_mode_sub),
                            leadingIcon = DesignR.drawable.ic_rs_home,
                            onClick = onOpenDockMode,
                        )
                        NorvelSegmentedItem(
                            index = 2,
                            count = 5,
                            headline = norvelString(DesignR.string.norvel_standby_auto_dock),
                            supporting = if (autoDockOnCharge) {
                                norvelString(DesignR.string.norvel_standby_auto_dock_on)
                            } else {
                                norvelString(DesignR.string.norvel_standby_auto_dock_off)
                            },
                            leadingIcon = DesignR.drawable.ic_rs_tools,
                            onClick = onToggleAutoDock,
                        )
                        NorvelSegmentedItem(
                            index = 3,
                            count = 5,
                            headline = norvelString(DesignR.string.norvel_standby_battery_opt),
                            supporting = when {
                                backgroundRestricted -> norvelString(DesignR.string.norvel_standby_battery_restricted)
                                ignoringBatteryOptimizations -> norvelString(DesignR.string.norvel_standby_battery_unrestricted)
                                else -> norvelString(DesignR.string.norvel_standby_battery_default)
                            },
                            leadingIcon = DesignR.drawable.ic_rs_tools,
                            onClick = onOpenBatterySettings,
                        )
                        NorvelSegmentedItem(
                            index = 4,
                            count = 5,
                            headline = norvelString(DesignR.string.norvel_standby_notifications),
                            supporting = if (notificationsGranted) {
                                norvelString(DesignR.string.norvel_standby_notifications_on)
                            } else {
                                norvelString(DesignR.string.norvel_standby_notifications_off)
                            },
                            leadingIcon = DesignR.drawable.ic_rs_bell,
                            onClick = onOpenNotificationSettings,
                        )
                    }
                    Text(
                        listOf(
                            when {
                                standbyActive && pushWakeReady -> norvelString(DesignR.string.norvel_standby_fcm_ready)
                                standbyActive -> norvelString(DesignR.string.norvel_standby_local_only)
                                else -> norvelString(DesignR.string.norvel_standby_fcm_hint)
                            },
                            norvelString(DesignR.string.norvel_standby_dock_disclaimer),
                        ).joinToString(" "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }

                NorvelSectionHeader(norvelString(DesignR.string.norvel_section_about_privacy))
                NorvelAboutSection(
                    appName = norvelString(DesignR.string.norvel_app_name),
                    versionName = BuildConfig.VERSION_NAME,
                    privacySummary = norvelString(DesignR.string.norvel_device_about_privacy_summary),
                )

                if (passwordNotice.isNotEmpty()) {
                    NorvelStatusBanner(passwordNotice, isError = false)
                }

                Spacer(Modifier.height(4.dp))
                NorvelSegmentedGroup {
                    NorvelSegmentedItem(
                        index = 0,
                        count = 3,
                        headline = norvelString(DesignR.string.norvel_change_password),
                        supporting = norvelString(DesignR.string.norvel_change_password_host_sub),
                        leadingIcon = DesignR.drawable.ic_rs_lock,
                        enabled = !state.busy,
                        onClick = { changePasswordOpen = true },
                    )
                    NorvelSegmentedItem(
                        index = 1,
                        count = 3,
                        headline = norvelString(DesignR.string.norvel_sign_out),
                        supporting = state.username.takeIf { it.isNotBlank() },
                        leadingIcon = DesignR.drawable.ic_rs_close,
                        destructive = true,
                        enabled = !state.busy,
                        onClick = actions.signOut,
                    )
                    NorvelSegmentedItem(
                        index = 2,
                        count = 3,
                        headline = norvelString(DesignR.string.norvel_delete_account),
                        supporting = norvelString(DesignR.string.norvel_delete_account_sub),
                        leadingIcon = DesignR.drawable.ic_rs_delete,
                        destructive = true,
                        enabled = !state.busy,
                        onClick = { deleteAccountOpen = true },
                    )
                }
                val passwordUpdatedNotice = norvelString(DesignR.string.norvel_password_updated_host)
                if (changePasswordOpen) {
                    ChangePasswordDialog(
                        onDismiss = { changePasswordOpen = false },
                        onSubmit = { cur, next, done ->
                            actions.changePassword(cur, next) { err ->
                                if (err == null) {
                                    passwordNotice = passwordUpdatedNotice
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
        Triple(hasModel, norvelString(DesignR.string.norvel_checklist_step_model), norvelString(DesignR.string.norvel_checklist_action_configure) to onConfigureModel),
        Triple(standbyActive, norvelString(DesignR.string.norvel_checklist_step_standby), norvelString(DesignR.string.norvel_checklist_action_enable) to onEnableStandby),
        Triple(batteryUnrestricted, norvelString(DesignR.string.norvel_checklist_step_battery), norvelString(DesignR.string.norvel_checklist_action_settings) to onOpenBatterySettings),
        Triple(autoDockOnCharge, norvelString(DesignR.string.norvel_checklist_step_autodock), norvelString(DesignR.string.norvel_checklist_action_enable) to onEnableAutoDock),
    )
    val readyCount = steps.count { it.first }
    if (readyCount == steps.size) return

    NorvelSectionHeader(norvelString(DesignR.string.norvel_checklist_header))
    NorvelCard(shape = ContinuousRoundedRectangle(20.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                norvelString(DesignR.string.norvel_checklist_progress_fmt, readyCount, steps.size),
                style = MaterialTheme.typography.titleSmall,
            )
            RianSegmentMeter(
                lit = readyCount,
                cells = steps.size,
                label = norvelString(DesignR.string.norvel_checklist_meter_fmt, readyCount, steps.size),
            )
            Text(
                norvelString(DesignR.string.norvel_checklist_intro),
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
        topBar = { NorvelTopBar(title = norvelString(DesignR.string.norvel_device_app_name), scrollBehavior = scrollBehavior) },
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
                        title = norvelString(DesignR.string.norvel_unregistered_title),
                        description = norvelString(DesignR.string.norvel_unregistered_desc),
                        icon = DesignR.drawable.ic_rs_link,
                        actions = {
                            Button(
                                onClick = actions.refreshDevices,
                                enabled = !state.busy,
                                shapes = ButtonDefaults.shapes(),
                                modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                            ) { Text(norvelString(DesignR.string.norvel_register_device)) }
                            OutlinedButton(
                                onClick = { openLocalDevice(false) },
                                enabled = !state.busy,
                                colors = RianDefaults.outlinedButtonColors(),
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            ) { Text(norvelString(DesignR.string.norvel_item_open_local_workspace)) }
                        },
                    )
                } else {
                    Button(
                        onClick = actions.refreshDevices,
                        enabled = false,
                        shapes = ButtonDefaults.shapes(),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                    ) { Text(norvelString(DesignR.string.norvel_register_device)) }
                    OutlinedButton(
                        onClick = { openLocalDevice(false) },
                        enabled = false,
                        colors = RianDefaults.outlinedButtonColors(),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    ) { Text(norvelString(DesignR.string.norvel_item_open_local_workspace)) }
                }
                reminderSettings()
                NorvelSegmentedGroup {
                    NorvelSegmentedItem(
                        index = 0,
                        count = 1,
                        headline = norvelString(DesignR.string.norvel_sign_out),
                        destructive = true,
                        enabled = !state.busy,
                        onClick = actions.signOut,
                    )
                }
            }
        }
    }
}
