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
    e2eeSyncSummary: String = "口令派生密钥 · 点击配置跨设备零知识同步",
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
                label = "对话",
                icon = DesignR.drawable.ic_rs_comment,
                selectedIcon = DesignR.drawable.ic_rs_comment_fill,
            ),
            NorvelNavItem(
                route = DeviceTab.WORKSPACE,
                label = "记忆",
                icon = DesignR.drawable.ic_rs_folder,
                selectedIcon = DesignR.drawable.ic_rs_folder_fill,
            ),
            NorvelNavItem(
                route = DeviceTab.HOST,
                label = "我的",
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
                                    NorvelStatusBanner("暂时无法更新本机在线状态，正在重试。", isError = false)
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
                        "云端模型已启用：${followUpProvider.label}（$activeModel）"
                    } else {
                        "本机已就绪 · 未启用云端模型"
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
                        Text(if (managedEnabled) "使用托管模型" else "启用云端对话")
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
                        Text("切换模型")
                    }
                    TextButton(
                        onClick = onDisableCloud,
                        colors = RianDefaults.textButtonColors(),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text("停用云端对话")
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
        topBar = { NorvelTopBar(title = "记忆与任务", scrollBehavior = scrollBehavior) },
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
                    NorvelStatusBanner("暂时无法更新在线状态，正在重试。", isError = false)
                }
                if (state.message.isNotEmpty()) {
                    NorvelStatusBanner(state.message, isError = true)
                }
                NorvelHeroCard(
                    title = "记忆与整理",
                    metricValue = "长期记忆与整理",
                    metricUnit = null,
                    supporting = "在同一处管理长期记忆、整理任务、复查清单，以及按需使用的语音与视觉提问。",
                    actionLabel = "打开整理任务",
                    onAction = { openDraftTasks(false) },
                )

                NorvelSectionHeader("整理与笔记")
                NorvelSegmentedGroup {
                    NorvelSegmentedItem(
                        index = 0,
                        count = 4,
                        headline = "整理任务与复查",
                        supporting = "创建、审阅草稿并保存为加密记忆",
                        leadingIcon = DesignR.drawable.ic_rs_list,
                        onClick = { openDraftTasks(false) },
                    )
                    NorvelSegmentedItem(
                        index = 1,
                        count = 4,
                        headline = "到期复查清单",
                        supporting = "处理待回看或延后的整理提醒",
                        leadingIcon = DesignR.drawable.ic_rs_bell,
                        onClick = { openDraftTasks(true) },
                    )
                    NorvelSegmentedItem(
                        index = 2,
                        count = 4,
                        headline = "记忆与笔记",
                        supporting = "搜索、查阅与纠正本机长期记忆",
                        leadingIcon = DesignR.drawable.ic_rs_file,
                        onClick = openMemories,
                    )
                    NorvelSegmentedItem(
                        index = 3,
                        count = 4,
                        headline = "人格与情景记忆",
                        supporting = "查看与微调 Norvel 的说话锚点与情景时间轴",
                        leadingIcon = DesignR.drawable.ic_rs_person,
                        onClick = openPersonaMemory,
                    )
                }

                NorvelSectionHeader("本地语音与视觉")
                NorvelSegmentedGroup {
                    NorvelSegmentedItem(
                        index = 0,
                        count = 2,
                        headline = "本地语音工具",
                        supporting = "离线中文识别与自然朗读测试（语音对话请直接在「对话」页使用）",
                        leadingIcon = DesignR.drawable.ic_rs_comment,
                        onClick = openLocalVoice,
                    )
                    NorvelSegmentedItem(
                        index = 1,
                        count = 2,
                        headline = "单次视觉提问",
                        supporting = "显式开启预览并可随时停止",
                        leadingIcon = DesignR.drawable.ic_rs_camera,
                        onClick = openLocalVision,
                    )
                }

                NorvelSectionHeader("本机工作区与任务管理")
                NorvelSegmentedGroup {
                    NorvelSegmentedItem(
                        index = 0,
                        count = 1,
                        headline = "打开本机工作区",
                        supporting = "快速写入本机笔记与查看本机状态",
                        leadingIcon = DesignR.drawable.ic_rs_home,
                        onClick = openLocalDevice,
                    )
                }
                NorvelCard(shape = ContinuousRoundedRectangle(20.dp)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            "为账号整理任务生成草稿，或将未归属的本机任务归入当前账号。",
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
        topBar = { NorvelTopBar(title = "我的", scrollBehavior = scrollBehavior) },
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
                    NorvelStatusBanner("暂时无法更新在线状态，正在重试。", isError = false)
                }
                if (state.message.isNotEmpty()) {
                    NorvelStatusBanner(state.message, isError = true)
                }

                val hasCloud = followUpProvider != null || activeManagedModel != null
                NorvelHeroCard(
                    title = if (state.presenceIssue) "在线状态同步重试中" else "Norvel · 在线",
                    metricValue = registeredName,
                    metricUnit = when {
                        activeManagedModel != null -> "托管模型已就绪"
                        followUpProvider != null -> "云端模型已就绪"
                        else -> "仅本机就绪"
                    },
                    supporting = "账号 ${state.username.ifBlank { "当前用户" }} · 本地加密存储，对话与长期记忆归你所有。",
                    actionLabel = when {
                        hasCloud -> "停用云端对话"
                        managedCatalog?.enabled == true -> "使用托管模型"
                        else -> "启用云端对话"
                    },
                    onAction = if (hasCloud) onDisableCloud else onRequestEnableCloud,
                )

                NorvelSectionHeader("账号与模型")
                NorvelCard(shape = ContinuousRoundedRectangle(20.dp)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("本机已登记到此账号", style = MaterialTheme.typography.titleSmall)
                        val draft = nameDraft
                        if (draft == null) {
                            Text(registeredName, style = MaterialTheme.typography.titleMedium)
                            if (showId) {
                                SelectionContainer {
                                    Text(
                                        "设备编号 $registeredId",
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
                                    Text(if (showId) "收起设备编号" else "查看设备编号")
                                }
                                TextButton(
                                    onClick = { nameDraft = registeredName },
                                    enabled = !state.busy,
                                    colors = RianDefaults.textButtonColors(),
                                ) {
                                    Text("修改本机名称")
                                }
                            }
                        } else {
                            OutlinedTextField(
                                value = draft,
                                onValueChange = { if (it.length <= 64) nameDraft = it },
                                label = { Text("本机名称") },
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
                                ) { Text("保存名称") }
                                TextButton(
                                    onClick = { nameDraft = null },
                                    enabled = !state.busy,
                                    colors = RianDefaults.textButtonColors(),
                                ) { Text("取消") }
                            }
                        }
                        if (managedCatalog?.enabled == true && managedCatalog.models.isNotEmpty()) {
                            Text(
                                if (activeManagedModel != null) {
                                    "当前托管模型：${activeManagedModel.label}"
                                } else {
                                    "托管云端模型（免填 API Key）"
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
                                    val tierLabel = if (q.tier == "free") "免费版" else q.tier
                                    Text(
                                        "$tierLabel · 今日 ${q.dailyRequestsUsed}/${q.dailyRequestLimit} 次 · 本月 ${q.monthlyTokensUsed}/${q.monthlyTokenLimit} tokens",
                                        style = RianType.mono,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.weight(1f),
                                    )
                                    TextButton(
                                        onClick = onRefreshQuota,
                                        colors = RianDefaults.textButtonColors(),
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    ) {
                                        Text("刷新额度")
                                    }
                                }
                            }
                            TextButton(
                                onClick = onRequestSwitchCloud,
                                colors = RianDefaults.textButtonColors(),
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text("自备 API Key（高级）")
                            }
                        }
                        if (followUpProvider != null) {
                            val activeModel = followUpModelId?.takeIf { it.isNotBlank() } ?: followUpProvider.modelId
                            Text(
                                "云端模型已启用：${followUpProvider.label}（$activeModel）",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                if (configuredProviderCount > 0) {
                                    "已在本机加密保存 $configuredProviderCount 个供应商配置；切换供应商或模型会保留同一段对话与全部共同经历记忆。"
                                } else {
                                    "切换云端模型会保留同一段对话以及完整的人物与共同经历记忆。"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            TextButton(
                                onClick = onRequestSwitchCloud,
                                colors = RianDefaults.textButtonColors(),
                            ) {
                                Text("切换模型")
                            }
                        } else if (configuredProviderCount > 0 && activeManagedModel == null) {
                            Text(
                                "已在本机加密保存 $configuredProviderCount 个 AI 供应商密钥；可在对话页或上方启用。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                NorvelSectionHeader("备份与提醒")
                NorvelSegmentedGroup {
                    NorvelSegmentedItem(
                        index = 0,
                        count = 2,
                        headline = "E2EE 加密云同步",
                        supporting = e2eeSyncSummary,
                        leadingIcon = DesignR.drawable.ic_rs_refresh,
                        onClick = openE2eeSync,
                    )
                    NorvelSegmentedItem(
                        index = 1,
                        count = 2,
                        headline = "加密备份与恢复演练",
                        supporting = "导出恢复代码备份或验证从密文恢复本机记忆",
                        leadingIcon = DesignR.drawable.ic_rs_lock,
                        onClick = openBackup,
                    )
                }
                NorvelCard(shape = ContinuousRoundedRectangle(20.dp)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            "本机在授权且解锁后处理到期复查提醒，受系统省电策略影响通知时间可能顺延。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        reminderSettings()
                    }
                }

                NorvelSectionHeader("外观")
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    ThemeMode.entries.forEachIndexed { index, mode ->
                        SegmentedButton(
                            selected = themeMode == mode,
                            onClick = { setThemeMode(mode) },
                            shape = SegmentedButtonDefaults.itemShape(index, ThemeMode.entries.size),
                        ) { Text(mode.label) }
                    }
                }

                NorvelSectionHeader("高级 · 专用设备与伴侣模式")
                NorvelSegmentedGroup {
                    NorvelSegmentedItem(
                        index = 0,
                        count = 1,
                        headline = if (companionExpanded) "收起专用设备与伴侣模式" else "展开专用设备与伴侣模式",
                        supporting = if (standbyActive) {
                            "锁屏待命运行中 · 可配置底座模式与电源策略"
                        } else {
                            "仅当将闲置手机作为桌面伴侣终端时展开配置"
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
                            "系统已限制本应用后台运行，锁屏后会直接阻断网络。请点下方「系统电池优化」并在电池设置中改为「不受限制」。",
                            isError = true,
                        )
                    }
                    val standbyLockSummary = buildList {
                        if (standbyWakeLock) add("CPU 唤醒锁")
                        if (standbyWifiLock) add("Wi-Fi 锁")
                        add("25s 闹钟兜底")
                    }.joinToString(" · ")
                    NorvelSegmentedGroup {
                        NorvelSegmentedItem(
                            index = 0,
                            count = 5,
                            headline = "锁屏保持连接",
                            supporting = when {
                                standbyActive && standbyCharging -> "已开启 · 插电强保活（$standbyLockSummary）"
                                standbyActive -> "已开启 · 电池强保活（$standbyLockSummary · 建议插电以降低耗电）"
                                else -> "已关闭 · 锁屏或离开本页即断开待命连接"
                            },
                            leadingIcon = DesignR.drawable.ic_rs_link,
                            enabled = !standbyBusy && !state.busy,
                            onClick = onToggleStandby,
                        )
                        NorvelSegmentedItem(
                            index = 1,
                            count = 5,
                            headline = "进入插电底座模式",
                            supporting = "微光防烧屏时钟 · 保持屏幕防休眠与待命连接，适合闲置手机长期插电放置",
                            leadingIcon = DesignR.drawable.ic_rs_home,
                            onClick = onOpenDockMode,
                        )
                        NorvelSegmentedItem(
                            index = 2,
                            count = 5,
                            headline = "插电自动进入底座模式",
                            supporting = if (autoDockOnCharge) {
                                "已开启 · 伴侣终端插上电源时自动启动底座模式"
                            } else {
                                "已关闭 · 需要时手动点击上方入口进入底座模式"
                            },
                            leadingIcon = DesignR.drawable.ic_rs_tools,
                            onClick = onToggleAutoDock,
                        )
                        NorvelSegmentedItem(
                            index = 3,
                            count = 5,
                            headline = "系统电池优化",
                            supporting = when {
                                backgroundRestricted -> "当前被系统设为「受限」（后台断网）· 点此前往系统设置放行"
                                ignoringBatteryOptimizations -> "已设为不受限制 · 熄屏期间更不易被系统挂起"
                                else -> "当前受系统省电限制 · 点此前往系统设置放行"
                            },
                            leadingIcon = DesignR.drawable.ic_rs_tools,
                            onClick = onOpenBatterySettings,
                        )
                        NorvelSegmentedItem(
                            index = 4,
                            count = 5,
                            headline = "待命通知权限",
                            supporting = if (notificationsGranted) {
                                "已允许 · 前台待命通知可正常保护进程存活"
                            } else {
                                "未开启 · 屏蔽通知易被系统清理，点此前往系统设置放行"
                            },
                            leadingIcon = DesignR.drawable.ic_rs_bell,
                            onClick = onOpenNotificationSettings,
                        )
                    }
                    Text(
                        buildString {
                            append(
                                when {
                                    standbyActive && pushWakeReady -> "GMS 远程唤醒已注册（离线时可由服务器推送唤醒）。"
                                    standbyActive -> "当前以本地前台待命运行（未检测到可用的 GMS/Firebase 唤醒配置）。"
                                    else -> "开启「锁屏保持连接」后，若设备具备 GMS 与 Firebase 配置将自动注册远程唤醒。"
                                },
                            )
                            append(" 建议开启「插电底座模式」或在系统最近任务中锁定应用卡片；不承诺 Android 无条件 24/7 常驻。")
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }

                NorvelSectionHeader("关于与隐私")
                NorvelAboutSection(
                    appName = "Norvel",
                    versionName = BuildConfig.VERSION_NAME,
                    privacySummary = "对话、四维共同经历、笔记与任务优先在本机 SQLCipher 加密库保存；云端模型仅在发送对话或按需压缩时接收必要上下文。默认离开前台即收起模型通道；如需将闲置手机作为桌面伴侣终端，可在上方「高级 · 专用设备与伴侣模式」中显式开启锁屏保持连接或底座模式。",
                )

                if (passwordNotice.isNotEmpty()) {
                    NorvelStatusBanner(passwordNotice, isError = false)
                }

                Spacer(Modifier.height(4.dp))
                NorvelSegmentedGroup {
                    NorvelSegmentedItem(
                        index = 0,
                        count = 3,
                        headline = "修改账号密码",
                        supporting = "更新密码后本台宿主保持在线，其他已登录设备将需重新验证",
                        leadingIcon = DesignR.drawable.ic_rs_lock,
                        enabled = !state.busy,
                        onClick = { changePasswordOpen = true },
                    )
                    NorvelSegmentedItem(
                        index = 1,
                        count = 3,
                        headline = "退出账号",
                        supporting = state.username.takeIf { it.isNotBlank() },
                        leadingIcon = DesignR.drawable.ic_rs_close,
                        destructive = true,
                        enabled = !state.busy,
                        onClick = actions.signOut,
                    )
                    NorvelSegmentedItem(
                        index = 2,
                        count = 3,
                        headline = "注销账号",
                        supporting = "永久删除云端账号与已登记设备",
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
                                    passwordNotice = "账号密码已更新，其他设备登录已自动失效。"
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
        Triple(hasModel, "配置 AI 模型", "去配置" to onConfigureModel),
        Triple(standbyActive, "开启锁屏保持连接", "去开启" to onEnableStandby),
        Triple(batteryUnrestricted, "系统电池优化设为不受限制", "去设置" to onOpenBatterySettings),
        Triple(autoDockOnCharge, "开启插电自动进入底座模式", "开启底座" to onEnableAutoDock),
    )
    val readyCount = steps.count { it.first }
    if (readyCount == steps.size) return

    NorvelSectionHeader("闲置手机宿主引导")
    NorvelCard(shape = ContinuousRoundedRectangle(20.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                "闲置手机就绪进度（$readyCount / ${steps.size}）",
                style = MaterialTheme.typography.titleSmall,
            )
            RianSegmentMeter(
                lit = readyCount,
                cells = steps.size,
                label = "宿主就绪进度 $readyCount / ${steps.size}",
            )
            Text(
                "完成以下设置后，将手机插上电源即可作为稳定的长期宿主使用：",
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
        topBar = { NorvelTopBar(title = "Norvel 设备", scrollBehavior = scrollBehavior) },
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
                        title = "本机尚未完成宿主登记",
                        description = "账号已登录，本机尚未登记。",
                        icon = DesignR.drawable.ic_rs_link,
                        actions = {
                            Button(
                                onClick = actions.refreshDevices,
                                enabled = !state.busy,
                                shapes = ButtonDefaults.shapes(),
                                modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                            ) { Text("重新登记本机") }
                            OutlinedButton(
                                onClick = { openLocalDevice(false) },
                                enabled = !state.busy,
                                colors = RianDefaults.outlinedButtonColors(),
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            ) { Text("打开本机工作区") }
                        },
                    )
                } else {
                    Button(
                        onClick = actions.refreshDevices,
                        enabled = false,
                        shapes = ButtonDefaults.shapes(),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                    ) { Text("重新登记本机") }
                    OutlinedButton(
                        onClick = { openLocalDevice(false) },
                        enabled = false,
                        colors = RianDefaults.outlinedButtonColors(),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    ) { Text("打开本机工作区") }
                }
                reminderSettings()
                NorvelSegmentedGroup {
                    NorvelSegmentedItem(
                        index = 0,
                        count = 1,
                        headline = "退出账号",
                        destructive = true,
                        enabled = !state.busy,
                        onClick = actions.signOut,
                    )
                }
            }
        }
    }
}
