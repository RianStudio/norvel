package app.rianstudio.norvel.client

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import com.kyant.capsule.ContinuousRoundedRectangle
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.rianstudio.designsystem.theme.RianDefaults
import com.rianstudio.designsystem.theme.RianMargin
import com.rianstudio.designsystem.theme.RianStatusDot
import com.rianstudio.designsystem.theme.RianTheme
import com.rianstudio.designsystem.theme.RianType
import com.rianstudio.designsystem.theme.rianSegmentShape
import java.text.DateFormat
import java.util.Date
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.rianstudio.norvel.core.account.AccountApi
import app.rianstudio.norvel.core.account.AccountFailure
import app.rianstudio.norvel.core.account.AccountMemoryKeys
import app.rianstudio.norvel.core.account.AccountSessionActions
import app.rianstudio.norvel.core.account.AccountSessionState
import app.rianstudio.norvel.core.account.AutoRefreshDeviceDetail
import app.rianstudio.norvel.core.account.ChangePasswordDialog
import app.rianstudio.norvel.core.account.DeviceConfirmation
import app.rianstudio.norvel.core.account.RemoteWakeOutcome
import app.rianstudio.norvel.companion.AndroidCompanionSpeaker
import app.rianstudio.norvel.companion.CompanionChatPane
import app.rianstudio.norvel.companion.CompanionDictationController
import app.rianstudio.norvel.companion.CompanionSpeaker
import app.rianstudio.norvel.companion.Dialogue
import app.rianstudio.norvel.companion.DialogueChannel
import app.rianstudio.norvel.companion.formatExchangeTime
import app.rianstudio.norvel.design.R as DesignR
import app.rianstudio.norvel.core.reminders.reviewDue
import app.rianstudio.norvel.core.reminders.reviewTime
import app.rianstudio.norvel.core.tasks.taskSummaryLabel
import app.rianstudio.norvel.core.ui.AppLanguage
import app.rianstudio.norvel.core.ui.NorvelAboutSection
import app.rianstudio.norvel.core.ui.NorvelBrandMark
import app.rianstudio.norvel.core.ui.NorvelEmptyStateCard
import app.rianstudio.norvel.core.ui.NorvelHeroCard
import app.rianstudio.norvel.core.ui.NorvelLocalized
import app.rianstudio.norvel.core.ui.NorvelMarkdown
import app.rianstudio.norvel.core.ui.NorvelSectionHeader
import app.rianstudio.norvel.core.ui.NorvelSegmentedGroup
import app.rianstudio.norvel.core.ui.NorvelSegmentedItem
import app.rianstudio.norvel.core.ui.NorvelStatusBanner
import app.rianstudio.norvel.core.ui.NorvelTopBar
import app.rianstudio.norvel.core.ui.NorvelWindowClass
import app.rianstudio.norvel.core.ui.ThemeMode
import app.rianstudio.norvel.core.ui.displayLabel
import app.rianstudio.norvel.core.ui.norvelResources
import app.rianstudio.norvel.core.ui.norvelString
import app.rianstudio.norvel.core.ui.rememberAppLanguage
import app.rianstudio.norvel.core.ui.rememberThemeMode
import app.rianstudio.norvel.core.ui.norvelWindowClass

internal enum class ClientScreen { CHAT, TASKS, SETTINGS, HOST_STATUS }

internal enum class ClientTaskSection(val label: String, @param:StringRes val labelRes: Int) {
    ALL("All Tasks", DesignR.string.norvel_client_tab_all_tasks),
    REVIEWS("Review Queue", DesignR.string.norvel_client_tab_review_queue),
    NOTES("Notes", DesignR.string.norvel_client_tab_notes),
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ClientShell(
    state: AccountSessionState,
    actions: AccountSessionActions,
    directReview: Boolean,
    focusGeneration: Int,
    companionConnect: (UUID) -> (suspend () -> DialogueChannel),
    openPairingActivity: () -> Unit,
    speakerFactory: (Context, () -> Boolean) -> CompanionSpeaker = { context, hasFocus ->
        AndroidCompanionSpeaker(context, hasFocus)
    },
    dictationFactory: ((Context, () -> Boolean) -> CompanionDictationController)? = null,
    fetchHostStatus: ((UUID) -> (suspend () -> HostDeviceStatus))? = null,
    tasksPane: (@Composable (
        api: AccountApi,
        keys: AccountMemoryKeys,
        device: UUID,
        windowClass: NorvelWindowClass,
        section: ClientTaskSection,
        sectionControls: @Composable () -> Unit,
        emptyDetail: @Composable () -> Unit,
        onStateChanged: (hasDetail: Boolean, onBack: (() -> Unit)?, onRefresh: () -> Unit) -> Unit,
    ) -> Unit)? = null,
) {
    NorvelLocalized {
    val norvelRes = norvelResources()
    if (state.detail == null && state.devices.size > 1) {
        MultiDevicePicker(state, actions, openPairingActivity)
        return@NorvelLocalized
    }

    var activeScreen by remember { mutableStateOf(if (directReview) ClientScreen.TASKS else ClientScreen.CHAT) }
    var taskSection by remember { mutableStateOf(if (directReview) ClientTaskSection.REVIEWS else ClientTaskSection.ALL) }
    var requestedTaskId by remember { mutableStateOf<String?>(null) }
    var requestedTaskGen by remember { mutableIntStateOf(0) }
    LaunchedEffect(directReview) {
        if (directReview) {
            activeScreen = ClientScreen.TASKS
            taskSection = ClientTaskSection.REVIEWS
        }
    }

    var cachedDialogue by remember(state.detail?.device?.id, state.api, state.keys) { mutableStateOf<Dialogue?>(null) }
    var cachedChannel by remember(state.detail?.device?.id, state.api, state.keys) { mutableStateOf<DialogueChannel?>(null) }
    val appContext = LocalContext.current.applicationContext
    val selectedDeviceId = state.detail?.device?.id
    var diskCache by remember(selectedDeviceId, state.api.serviceOrigin, state.username) {
        mutableStateOf<CachedHostSnapshot?>(null)
    }
    var diskCacheLoaded by remember(selectedDeviceId, state.api.serviceOrigin, state.username) {
        mutableStateOf(false)
    }
    var cacheNotice by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    var wakeBusy by remember(selectedDeviceId, state.api) { mutableStateOf(false) }
    var wakeNotice by remember(selectedDeviceId, state.api) { mutableStateOf("") }
    var wakeError by remember(selectedDeviceId, state.api) { mutableStateOf(false) }
    var wakePollGen by remember(selectedDeviceId, state.api) { mutableIntStateOf(0) }
    var hostStatus by remember(selectedDeviceId, state.api.serviceOrigin, state.username) {
        mutableStateOf<HostDeviceStatus?>(null)
    }
    var hostStatusBusy by remember(selectedDeviceId, state.api) { mutableStateOf(false) }
    var hostStatusError by remember(selectedDeviceId, state.api) { mutableStateOf("") }
    var hostStatusUnsupported by remember(selectedDeviceId, state.api) { mutableStateOf(false) }
    val selectedOnline = state.detail?.device?.online == true
    LaunchedEffect(diskCache?.deviceStatus) {
        val cached = diskCache?.deviceStatus ?: return@LaunchedEffect
        if (hostStatus == null) hostStatus = cached
    }
    val refreshHostStatus: () -> Unit = refresh@{
        val targetId = selectedDeviceId ?: return@refresh
        val fetcher = fetchHostStatus ?: return@refresh
        if (!selectedOnline || hostStatusBusy) return@refresh
        hostStatusBusy = true
        hostStatusError = ""
        scope.launch {
            try {
                val collected = fetcher(targetId).invoke()
                hostStatus = collected
                hostStatusUnsupported = false
                if (state.username.isNotBlank()) {
                    val updated = withContext(Dispatchers.IO) {
                        ClientCacheStore.saveDeviceStatus(
                            appContext,
                            state.api.serviceOrigin,
                            state.username,
                            targetId,
                            collected,
                        )
                    }
                    if (updated != null) diskCache = updated
                }
            } catch (failure: ProtocolFailure) {
                if (failure.code == "UNKNOWN_OPERATION") {
                    hostStatusUnsupported = true
                } else {
                    hostStatusError = "Failed to fetch host status (${failure.code})."
                }
            } catch (failure: AccountFailure) {
                hostStatusError = "Account session cannot read host status (${failure.status})."
            } catch (_: Exception) {
                hostStatusError = "Failed to read host status. Check your network connection."
            } finally {
                hostStatusBusy = false
            }
        }
    }
    LaunchedEffect(activeScreen, selectedDeviceId, selectedOnline, fetchHostStatus) {
        if (
            (activeScreen == ClientScreen.HOST_STATUS || activeScreen == ClientScreen.SETTINGS) &&
            selectedOnline &&
            fetchHostStatus != null
        ) {
            refreshHostStatus()
        }
    }
    LaunchedEffect(selectedOnline, selectedDeviceId) {
        if (selectedOnline) {
            wakeBusy = false
            wakeNotice = ""
            wakeError = false
        }
    }
    LaunchedEffect(wakePollGen, selectedDeviceId, selectedOnline) {
        val targetId = selectedDeviceId ?: return@LaunchedEffect
        if (wakePollGen <= 0 || selectedOnline) return@LaunchedEffect
        repeat(6) {
            kotlinx.coroutines.delay(2_000L)
            actions.selectDevice(targetId, false)
        }
    }
    val wakeSelectedDevice: () -> Unit = {
        val target = state.detail
        if (target != null && !target.device.online && !wakeBusy) {
            wakeBusy = true
            wakeError = false
            wakeNotice = "Sending remote wake signal via server…"
            scope.launch {
                try {
                    val outcome = withContext(Dispatchers.IO) {
                        state.api.wakeDevice(target.device.id)
                    }
                    when (outcome) {
                        RemoteWakeOutcome.AlreadyOnline -> {
                            wakeError = false
                            wakeNotice = norvelRes.getString(DesignR.string.norvel_client_wake_already_online)
                            actions.selectDevice(target.device.id, false)
                        }
                        RemoteWakeOutcome.WakeSent -> {
                            wakeError = false
                            wakeNotice = norvelRes.getString(DesignR.string.norvel_client_wake_sent)
                            wakePollGen++
                        }
                        RemoteWakeOutcome.Unavailable -> {
                            wakeError = true
                            wakeNotice = norvelRes.getString(DesignR.string.norvel_client_wake_unavailable)
                        }
                        RemoteWakeOutcome.Unconfigured -> {
                            wakeError = true
                            wakeNotice = norvelRes.getString(DesignR.string.norvel_client_wake_unconfigured)
                        }
                        is RemoteWakeOutcome.RateLimited -> {
                            wakeError = true
                            wakeNotice = outcome.retryAfterSeconds?.let {
                                norvelRes.getString(DesignR.string.norvel_client_wake_rate_limited_sec_fmt, it)
                            } ?: norvelRes.getString(DesignR.string.norvel_client_wake_rate_limited)
                        }
                    }
                } catch (_: AccountFailure) {
                    wakeError = true
                    wakeNotice = norvelRes.getString(DesignR.string.norvel_client_wake_server_err)
                } catch (_: Exception) {
                    wakeError = true
                    wakeNotice = norvelRes.getString(DesignR.string.norvel_client_wake_network_err)
                } finally {
                    wakeBusy = false
                }
            }
        }
    }
    LaunchedEffect(selectedDeviceId, state.api.serviceOrigin, state.username) {
        if (selectedDeviceId != null && state.username.isNotBlank()) {
            diskCache = withContext(Dispatchers.IO) {
                ClientCacheStore.load(appContext, state.api.serviceOrigin, state.username, selectedDeviceId)
            }
        } else {
            diskCache = null
        }
        diskCacheLoaded = true
    }
    var taskHasDetail by remember { mutableStateOf(false) }
    var taskBackAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    var taskRefreshAction by remember { mutableStateOf<() -> Unit>({}) }
    val deviceScroll = rememberScrollState()

    LaunchedEffect(focusGeneration) {
        if (focusGeneration > 0) {
            requestedTaskId = null
            taskBackAction?.invoke()
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val windowClass = norvelWindowClass(maxWidth.value.toInt())
        val selected = state.detail
        when (activeScreen) {
            ClientScreen.CHAT -> {
                if (selected != null && selected.device.online && state.keys != null) {
                    val connect = remember(selected.device.id, state.api, state.keys) {
                        companionConnect(selected.device.id)
                    }
                    key(selected.device.id, state.api) {
                        CompanionChatPane(
                            connect = connect,
                            speakerFactory = speakerFactory,
                            dictationFactory = dictationFactory,
                            onBack = null,
                            onOpenDueReviews = {
                                activeScreen = ClientScreen.TASKS
                                taskSection = ClientTaskSection.REVIEWS
                            },
                            onOpenTask = { id ->
                                activeScreen = ClientScreen.TASKS
                                taskSection = ClientTaskSection.ALL
                                requestedTaskId = id
                                requestedTaskGen++
                            },
                            initialState = cachedDialogue ?: diskCache?.dialogue,
                            onStateLoaded = { loaded ->
                                cachedDialogue = loaded
                                if (loaded != null && loaded != diskCache?.dialogue && state.username.isNotBlank()) {
                                    scope.launch(Dispatchers.IO) {
                                        val updated = ClientCacheStore.saveDialogue(
                                            appContext,
                                            state.api.serviceOrigin,
                                            state.username,
                                            selected.device.id,
                                            loaded,
                                        )
                                        withContext(Dispatchers.Main) {
                                            if (updated != null) diskCache = updated
                                        }
                                    }
                                }
                            },
                            initialChannel = cachedChannel,
                            onChannelReady = { cachedChannel = it },
                            headerBanner = {
                                HostStatusHeaderPill(
                                    deviceName = selected.device.name,
                                    online = true,
                                    statusLine = hostStatus?.let(::compactHostStatusSummary)?.takeIf { it.isNotEmpty() },
                                    onOpenHostStatus = { activeScreen = ClientScreen.HOST_STATUS },
                                )
                            },
                            topBarActions = {
                                ClientHomeTopBarActions(
                                    onOpenTasks = { activeScreen = ClientScreen.TASKS },
                                    onOpenSettings = { activeScreen = ClientScreen.SETTINGS },
                                )
                            },
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                } else {
                    LaunchedEffect(Unit) {
                        cachedDialogue = null
                        cachedChannel = null
                    }
                    val cachedSnapshot = diskCache
                    if (selected != null && !selected.device.online && cachedSnapshot?.dialogue != null) {
                        OfflineCachedChatScreen(
                            deviceName = selected.device.name,
                            dialogue = cachedSnapshot.dialogue,
                            updatedAt = cachedSnapshot.updatedAt,
                            busy = state.busy,
                            canWake = selected.canWake,
                            wakeBusy = wakeBusy,
                            wakeNotice = wakeNotice,
                            wakeError = wakeError,
                            onWakeDevice = wakeSelectedDevice,
                            errorMessage = state.message,
                            onRefreshDevice = { actions.selectDevice(selected.device.id, false) },
                            hostStatusSummary = hostStatus?.let(::compactHostStatusSummary)?.takeIf { it.isNotEmpty() },
                            onOpenHostStatus = { activeScreen = ClientScreen.HOST_STATUS },
                            topBarActions = {
                                ClientHomeTopBarActions(
                                    onOpenTasks = { activeScreen = ClientScreen.TASKS },
                                    onOpenSettings = { activeScreen = ClientScreen.SETTINGS },
                                )
                            },
                            autoPoll = {
                                AutoRefreshDeviceDetail(selected.device.id, true, state.busy, state.message) { id ->
                                    actions.selectDevice(id, false)
                                }
                            },
                        )
                    } else {
                        HostUnavailableScreen(
                            title = norvelString(DesignR.string.norvel_app_name),
                            state = state,
                            canWake = selected != null && !selected.device.online && selected.canWake,
                            wakeBusy = wakeBusy,
                            wakeNotice = wakeNotice,
                            wakeError = wakeError,
                            onWakeDevice = wakeSelectedDevice,
                            onRefreshDevice = {
                                if (selected != null) actions.selectDevice(selected.device.id, false) else actions.refreshDevices()
                            },
                            onOpenDevices = { activeScreen = ClientScreen.SETTINGS },
                            topBarActions = {
                                ClientHomeTopBarActions(
                                    onOpenTasks = { activeScreen = ClientScreen.TASKS },
                                    onOpenSettings = { activeScreen = ClientScreen.SETTINGS },
                                )
                            },
                            autoPoll = {
                                if (selected != null && !selected.device.online) {
                                    AutoRefreshDeviceDetail(selected.device.id, true, state.busy, state.message) { id ->
                                        actions.selectDevice(id, false)
                                    }
                                }
                            },
                        )
                    }
                }
            }

            ClientScreen.TASKS -> {
                if (selected != null && selected.device.online && state.keys != null) {
                    BackHandler {
                        if (taskHasDetail && taskBackAction != null) {
                            taskBackAction?.invoke()
                        } else {
                            activeScreen = ClientScreen.CHAT
                        }
                    }
                    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
                    val showDetailBar = windowClass == NorvelWindowClass.COMPACT && taskHasDetail
                    Scaffold(
                        modifier = Modifier.fillMaxSize().nestedScroll(scrollBehavior.nestedScrollConnection),
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                        topBar = {
                            NorvelTopBar(
                                title = if (showDetailBar) {
                                    if (taskSection == ClientTaskSection.NOTES) norvelString(DesignR.string.norvel_client_note_details) else norvelString(DesignR.string.norvel_client_task_details)
                                } else {
                                    norvelString(DesignR.string.norvel_client_tasks_title)
                                },
                                onBack = if (showDetailBar) taskBackAction else ({ activeScreen = ClientScreen.CHAT }),
                                actions = {
                                    IconButton(onClick = { taskRefreshAction() }) {
                                        Icon(painterResource(DesignR.drawable.ic_rs_refresh), contentDescription = norvelString(DesignR.string.norvel_action_refresh))
                                    }
                                },
                                scrollBehavior = scrollBehavior,
                            )
                        },
                    ) { insets ->
                        Box(Modifier.fillMaxSize().padding(insets)) {
                            key(selected.device.id, state.api) {
                                if (tasksPane != null) {
                                    tasksPane(
                                        state.api,
                                        state.keys,
                                        selected.device.id,
                                        windowClass,
                                        taskSection,
                                        {
                                            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                                                ClientTaskSection.entries.forEachIndexed { index, item ->
                                                    SegmentedButton(
                                                        selected = taskSection == item,
                                                        onClick = { taskSection = item },
                                                        shape = SegmentedButtonDefaults.itemShape(index, ClientTaskSection.entries.size),
                                                    ) { Text(norvelString(item.labelRes)) }
                                                }
                                            }
                                        },
                                        {
                                            EmptyTaskDetailPane(windowClass != NorvelWindowClass.COMPACT)
                                        },
                                        { hasDetail, back, refresh ->
                                            taskHasDetail = hasDetail
                                            taskBackAction = back
                                            taskRefreshAction = refresh
                                        },
                                    )
                                } else {
                                    DefaultClientTasksPane(
                                        api = state.api,
                                        keys = state.keys,
                                        device = selected.device.id,
                                        windowClass = windowClass,
                                        section = taskSection,
                                        sectionControls = {
                                            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                                                ClientTaskSection.entries.forEachIndexed { index, item ->
                                                    SegmentedButton(
                                                        selected = taskSection == item,
                                                        onClick = { taskSection = item },
                                                        shape = SegmentedButtonDefaults.itemShape(index, ClientTaskSection.entries.size),
                                                    ) { Text(norvelString(item.labelRes)) }
                                                }
                                            }
                                        },
                                        emptyDetail = { EmptyTaskDetailPane(windowClass != NorvelWindowClass.COMPACT) },
                                        initialTaskId = requestedTaskId,
                                        initialTaskGeneration = requestedTaskGen,
                                        initialTasks = diskCache?.tasks,
                                        initialReviews = diskCache?.reviews,
                                        initialMemories = diskCache?.memories,
                                        onTasksLoaded = { items ->
                                            if (state.username.isNotBlank() && items != diskCache?.tasks) {
                                                scope.launch(Dispatchers.IO) {
                                                    val updated = ClientCacheStore.saveTasks(
                                                        appContext,
                                                        state.api.serviceOrigin,
                                                        state.username,
                                                        selected.device.id,
                                                        items,
                                                    )
                                                    withContext(Dispatchers.Main) {
                                                        if (updated != null) diskCache = updated
                                                    }
                                                }
                                            }
                                        },
                                        onReviewsLoaded = { items ->
                                            if (state.username.isNotBlank() && items != diskCache?.reviews) {
                                                scope.launch(Dispatchers.IO) {
                                                    val updated = ClientCacheStore.saveReviews(
                                                        appContext,
                                                        state.api.serviceOrigin,
                                                        state.username,
                                                        selected.device.id,
                                                        items,
                                                    )
                                                    withContext(Dispatchers.Main) {
                                                        if (updated != null) diskCache = updated
                                                    }
                                                }
                                            }
                                        },
                                        onMemoriesLoaded = { items ->
                                            if (state.username.isNotBlank() && items != diskCache?.memories) {
                                                scope.launch(Dispatchers.IO) {
                                                    val updated = ClientCacheStore.saveMemories(
                                                        appContext,
                                                        state.api.serviceOrigin,
                                                        state.username,
                                                        selected.device.id,
                                                        items,
                                                    )
                                                    withContext(Dispatchers.Main) {
                                                        if (updated != null) diskCache = updated
                                                    }
                                                }
                                            }
                                        },
                                        onStateChanged = { hasDetail, back, refresh ->
                                            taskHasDetail = hasDetail
                                            taskBackAction = back
                                            taskRefreshAction = refresh
                                        },
                                    )
                                }
                            }
                        }
                    }
                } else {
                    LaunchedEffect(Unit) {
                        taskHasDetail = false
                        taskBackAction = null
                    }
                    val cachedSnapshot = diskCache
                    if (selected != null && !selected.device.online && cachedSnapshot?.hasTaskSection == true) {
                        OfflineCachedTasksScreen(
                            deviceName = selected.device.name,
                            section = taskSection,
                            onSelectSection = { taskSection = it },
                            snapshot = cachedSnapshot,
                            busy = state.busy,
                            canWake = selected.canWake,
                            wakeBusy = wakeBusy,
                            wakeNotice = wakeNotice,
                            wakeError = wakeError,
                            onWakeDevice = wakeSelectedDevice,
                            errorMessage = state.message,
                            onRefreshDevice = { actions.selectDevice(selected.device.id, false) },
                            onBack = { activeScreen = ClientScreen.CHAT },
                            autoPoll = {
                                AutoRefreshDeviceDetail(selected.device.id, true, state.busy, state.message) { id ->
                                    actions.selectDevice(id, false)
                                }
                            },
                        )
                    } else {
                        HostUnavailableScreen(
                            title = norvelString(DesignR.string.norvel_client_tasks_title),
                            state = state,
                            canWake = selected != null && !selected.device.online && selected.canWake,
                            wakeBusy = wakeBusy,
                            wakeNotice = wakeNotice,
                            wakeError = wakeError,
                            onWakeDevice = wakeSelectedDevice,
                            onRefreshDevice = {
                                if (selected != null) actions.selectDevice(selected.device.id, false) else actions.refreshDevices()
                            },
                            onOpenDevices = { activeScreen = ClientScreen.SETTINGS },
                            onBack = { activeScreen = ClientScreen.CHAT },
                            autoPoll = {
                                if (selected != null && !selected.device.online) {
                                    AutoRefreshDeviceDetail(selected.device.id, true, state.busy, state.message) { id ->
                                        actions.selectDevice(id, false)
                                    }
                                }
                            },
                        )
                    }
                }
            }

            ClientScreen.SETTINGS -> {
                DeviceSettingsTab(
                    state = state,
                    actions = actions,
                    scrollState = deviceScroll,
                    openPairingActivity = openPairingActivity,
                    hasLocalCache = diskCache?.hasAnyContent == true,
                    cacheNotice = cacheNotice,
                    wakeBusy = wakeBusy,
                    wakeNotice = wakeNotice,
                    wakeError = wakeError,
                    onWakeDevice = wakeSelectedDevice,
                    hostStatus = hostStatus,
                    hostStatusBusy = hostStatusBusy,
                    hostStatusError = hostStatusError,
                    hostStatusUnsupported = hostStatusUnsupported,
                    onRefreshHostStatus = refreshHostStatus,
                    onBack = { activeScreen = ClientScreen.CHAT },
                    onClearCache = {
                        scope.launch {
                            withContext(Dispatchers.IO) { ClientCacheStore.clearAll(appContext) }
                            diskCache = null
                            cachedDialogue = null
                            hostStatus = null
                            cacheNotice = norvelRes.getString(DesignR.string.norvel_client_cache_cleared)
                        }
                    },
                )
            }

            ClientScreen.HOST_STATUS -> {
                HostDeviceStatusScreen(
                    deviceName = selected?.device?.name ?: norvelString(DesignR.string.norvel_client_host_device),
                    online = selectedOnline,
                    status = hostStatus,
                    busy = hostStatusBusy,
                    unsupported = hostStatusUnsupported,
                    error = hostStatusError,
                    onRefresh = refreshHostStatus,
                    onBack = { activeScreen = ClientScreen.CHAT },
                )
            }
        }
    }
    }
}

@Composable
private fun RowScope.ClientHomeTopBarActions(
    onOpenTasks: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    IconButton(onClick = onOpenTasks) {
        Icon(painterResource(DesignR.drawable.ic_rs_folder), contentDescription = norvelString(DesignR.string.norvel_client_tasks_title))
    }
    IconButton(onClick = onOpenSettings) {
        Icon(painterResource(DesignR.drawable.ic_rs_settings), contentDescription = norvelString(DesignR.string.norvel_client_settings_title))
    }
}

@Composable
private fun DefaultClientTasksPane(
    api: AccountApi,
    keys: AccountMemoryKeys,
    device: UUID,
    windowClass: NorvelWindowClass,
    section: ClientTaskSection,
    sectionControls: @Composable () -> Unit,
    emptyDetail: @Composable () -> Unit,
    initialTaskId: String? = null,
    initialTaskGeneration: Int = 0,
    initialTasks: List<CachedTaskItem>? = null,
    initialReviews: List<CachedReviewItem>? = null,
    initialMemories: List<CachedMemoryItem>? = null,
    onTasksLoaded: (List<CachedTaskItem>) -> Unit = {},
    onReviewsLoaded: (List<CachedReviewItem>) -> Unit = {},
    onMemoriesLoaded: (List<CachedMemoryItem>) -> Unit = {},
    onStateChanged: (hasDetail: Boolean, onBack: (() -> Unit)?, onRefresh: () -> Unit) -> Unit,
) {
    when (section) {
        ClientTaskSection.ALL, ClientTaskSection.REVIEWS -> {
            AccountTaskBrowser(
                api = api,
                keys = keys,
                device = device,
                windowClass = windowClass,
                reviewsOnly = section == ClientTaskSection.REVIEWS,
                sectionControls = sectionControls,
                emptyDetail = emptyDetail,
                initialTaskId = initialTaskId,
                initialTaskGeneration = initialTaskGeneration,
                initialTasks = initialTasks,
                initialReviews = initialReviews,
                onTasksLoaded = onTasksLoaded,
                onReviewsLoaded = onReviewsLoaded,
                onStateChanged = onStateChanged,
            )
        }
        ClientTaskSection.NOTES -> {
            var notesRefresh by remember { mutableStateOf<() -> Unit>({}) }
            DeviceMemoryBrowser(
                api = api,
                keys = keys,
                device = device,
                windowClass = windowClass,
                sectionControls = sectionControls,
                heroCard = { count ->
                    val metric = count?.toString() ?: "—"
                    NorvelHeroCard(
                        title = norvelString(DesignR.string.norvel_client_encrypted_notes_title),
                        metricValue = metric,
                        metricUnit = if (count == null) null else norvelString(DesignR.string.norvel_client_notes_unit),
                        supporting = norvelString(DesignR.string.norvel_client_encrypted_notes_supporting),
                        actionLabel = norvelString(DesignR.string.norvel_client_refresh_notes),
                        onAction = notesRefresh,
                    )
                },
                emptyDetail = emptyDetail,
                initialMemories = initialMemories,
                onMemoriesLoaded = onMemoriesLoaded,
                onStateChanged = { hasDetail, back, refresh ->
                    notesRefresh = refresh
                    onStateChanged(hasDetail, back, refresh)
                },
            )
        }
    }
}

@Composable
private fun HostStatusHeaderPill(
    deviceName: String,
    online: Boolean,
    statusLine: String? = null,
    onOpenHostStatus: () -> Unit,
) {
    Surface(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
        shape = ContinuousRoundedRectangle(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = RianDefaults.hairlineBorder(alpha = 0.7f),
    ) {
        Row(
            Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (online) {
                RianStatusDot()
            } else {
                Surface(
                    Modifier.size(28.dp),
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            painterResource(DesignR.drawable.ic_rs_link),
                            contentDescription = null,
                            modifier = Modifier.size(14.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            Column(Modifier.weight(1f)) {
                Text(
                    if (online) norvelString(DesignR.string.norvel_client_pill_online_fmt, deviceName) else norvelString(DesignR.string.norvel_client_pill_offline_fmt, deviceName),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                if (statusLine != null && statusLine.isNotEmpty()) {
                    Text(
                        statusLine,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            TextButton(
                onClick = onOpenHostStatus,
                colors = RianDefaults.textButtonColors(),
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(norvelString(DesignR.string.norvel_client_device_status_btn))
            }
        }
    }
}

@Composable
private fun EmptyTaskDetailPane(showHint: Boolean) {
    if (!showHint) return
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        NorvelEmptyStateCard(
            title = norvelString(DesignR.string.norvel_client_empty_task_detail_title),
            description = norvelString(DesignR.string.norvel_client_empty_task_detail_desc),
            icon = DesignR.drawable.ic_rs_folder,
            modifier = Modifier.widthIn(max = 360.dp),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun HostUnavailableScreen(
    title: String,
    state: AccountSessionState,
    canWake: Boolean = false,
    wakeBusy: Boolean = false,
    wakeNotice: String = "",
    wakeError: Boolean = false,
    onWakeDevice: () -> Unit = {},
    onRefreshDevice: () -> Unit,
    onOpenDevices: () -> Unit,
    onBack: (() -> Unit)? = null,
    topBarActions: (@Composable RowScope.() -> Unit)? = null,
    autoPoll: @Composable () -> Unit,
) {
    autoPoll()
    if (onBack != null) BackHandler(onBack = onBack)
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    Scaffold(
        modifier = Modifier.fillMaxSize().nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
        topBar = {
            NorvelTopBar(
                title = title,
                onBack = onBack,
                actions = { topBarActions?.invoke(this) },
                scrollBehavior = scrollBehavior,
            )
        },
    ) { insets ->
        Box(Modifier.fillMaxSize().padding(insets), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = 640.dp).fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = RianMargin, vertical = 20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                val selected = state.detail
                val explanationTitle = when {
                    selected == null && state.devices.isEmpty() -> norvelString(DesignR.string.norvel_client_no_host_title)
                    selected == null -> norvelString(DesignR.string.norvel_client_none_selected_title)
                    else -> norvelString(DesignR.string.norvel_client_host_offline_title_fmt, selected.device.name)
                }
                val explanation = when {
                    selected == null && state.devices.isEmpty() ->
                        norvelString(DesignR.string.norvel_client_no_host_desc)
                    selected == null -> norvelString(DesignR.string.norvel_client_none_selected_desc)
                    canWake -> norvelString(DesignR.string.norvel_client_host_offline_wake_desc_fmt, selected.device.name)
                    else -> norvelString(DesignR.string.norvel_client_host_offline_desc_fmt, selected.device.name)
                }
                if (state.busy || wakeBusy) {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth(),
                        color = RianDefaults.progress,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    )
                }
                if (state.message.isNotEmpty()) {
                    NorvelStatusBanner(state.message, isError = true)
                }
                if (wakeNotice.isNotEmpty()) {
                    NorvelStatusBanner(wakeNotice, isError = wakeError)
                }
                NorvelEmptyStateCard(
                    title = explanationTitle,
                    description = explanation,
                    icon = DesignR.drawable.ic_rs_link,
                    actions = {
                        if (canWake) {
                            Button(
                                onClick = onWakeDevice,
                                enabled = !state.busy && !wakeBusy,
                                shapes = ButtonDefaults.shapes(),
                                modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                            ) { Text(if (wakeBusy) norvelString(DesignR.string.norvel_client_waking_host) else norvelString(DesignR.string.norvel_client_wake_host_device)) }
                            OutlinedButton(
                                onClick = onRefreshDevice,
                                enabled = !state.busy,
                                colors = RianDefaults.outlinedButtonColors(),
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            ) { Text(norvelString(DesignR.string.norvel_client_refresh_device_status)) }
                        } else {
                            Button(
                                onClick = onRefreshDevice,
                                enabled = !state.busy,
                                shapes = ButtonDefaults.shapes(),
                                modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                            ) { Text(norvelString(DesignR.string.norvel_client_refresh_device_status)) }
                        }
                        OutlinedButton(
                            onClick = onOpenDevices,
                            colors = RianDefaults.outlinedButtonColors(),
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        ) { Text(norvelString(DesignR.string.norvel_client_manage_hosts)) }
                    },
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DeviceSettingsTab(
    state: AccountSessionState,
    actions: AccountSessionActions,
    scrollState: androidx.compose.foundation.ScrollState,
    openPairingActivity: () -> Unit,
    hasLocalCache: Boolean,
    cacheNotice: String,
    wakeBusy: Boolean = false,
    wakeNotice: String = "",
    wakeError: Boolean = false,
    onWakeDevice: () -> Unit = {},
    hostStatus: HostDeviceStatus? = null,
    hostStatusBusy: Boolean = false,
    hostStatusError: String = "",
    hostStatusUnsupported: Boolean = false,
    onRefreshHostStatus: () -> Unit = {},
    onBack: () -> Unit = {},
    onClearCache: () -> Unit,
) {
    BackHandler(onBack = onBack)
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    val (themeMode, setThemeMode) = rememberThemeMode()
    val (appLanguage, setAppLanguage) = rememberAppLanguage()
    val norvelRes = norvelResources()
    val selected = state.detail
    var changePasswordOpen by remember { mutableStateOf(false) }
    var passwordNotice by remember { mutableStateOf("") }

    Scaffold(
        modifier = Modifier.fillMaxSize().nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
        topBar = {
            NorvelTopBar(
                title = norvelString(DesignR.string.norvel_client_settings_title),
                onBack = onBack,
                actions = {
                    IconButton(onClick = actions.refreshDevices, enabled = !state.busy) {
                        Icon(painterResource(DesignR.drawable.ic_rs_refresh), contentDescription = norvelString(DesignR.string.norvel_client_refresh_device_list))
                    }
                },
                scrollBehavior = scrollBehavior,
            )
        },
    ) { insets ->
        Box(Modifier.fillMaxSize().padding(insets), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = 840.dp).fillMaxWidth()
                    .verticalScroll(scrollState)
                    .padding(horizontal = RianMargin, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (state.busy) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = RianDefaults.progress)
                }
                if (state.message.isNotEmpty()) {
                    NorvelStatusBanner(state.message, isError = true)
                }
                if (selected != null) {
                    if (!selected.device.online || selected.confirmation == DeviceConfirmation.Pending) {
                        AutoRefreshDeviceDetail(selected.device.id, !selected.device.online, state.busy, state.message) { id ->
                            actions.selectDevice(id, false)
                        }
                    }
                    Surface(
                        Modifier.fillMaxWidth(),
                        shape = ContinuousRoundedRectangle(22.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = RianDefaults.hairlineBorder(alpha = 0.7f),
                    ) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                if (selected.device.online) RianStatusDot()
                                Text(selected.device.name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                                Text(
                                    if (selected.device.online) norvelString(DesignR.string.norvel_client_status_online) else norvelString(DesignR.string.norvel_client_status_offline),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            selected.lastSeen?.let {
                                Text(
                                    norvelString(DesignR.string.norvel_client_last_seen_fmt, DateFormat.getDateTimeInstance().format(Date.from(it))),
                                    style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Text(norvelString(DesignR.string.norvel_client_device_id_label), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(selected.device.id.toString(), style = RianType.mono)
                            selected.confirmation?.let { confirmation ->
                                Text(confirmation.description(), style = MaterialTheme.typography.bodyMedium)
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(
                                    onClick = { actions.selectDevice(selected.device.id, false) },
                                    enabled = !state.busy,
                                    colors = RianDefaults.outlinedButtonColors(),
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) { Text(norvelString(DesignR.string.norvel_client_refresh_device_status)) }
                                if (selected.canRequestConfirmation) {
                                    TextButton(
                                        onClick = { actions.selectDevice(selected.device.id, true) },
                                        enabled = !state.busy,
                                        colors = RianDefaults.textButtonColors(),
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    ) { Text(norvelString(DesignR.string.norvel_client_check_device_response)) }
                                } else if (!selected.device.online && selected.canWake) {
                                    Button(
                                        onClick = onWakeDevice,
                                        enabled = !state.busy && !wakeBusy,
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    ) { Text(if (wakeBusy) norvelString(DesignR.string.norvel_client_wake_btn_waking) else norvelString(DesignR.string.norvel_client_wake_host_device)) }
                                }
                            }
                            if (wakeNotice.isNotEmpty()) {
                                NorvelStatusBanner(wakeNotice, isError = wakeError)
                            }
                        }
                    }
                    NorvelSectionHeader(
                        norvelString(DesignR.string.norvel_client_section_host_hardware),
                        actionLabel = if (selected.device.online && !hostStatusBusy) norvelString(DesignR.string.norvel_action_refresh) else null,
                        onAction = if (selected.device.online && !hostStatusBusy) onRefreshHostStatus else null,
                    )
                    HostDeviceStatusCards(
                        status = hostStatus,
                        online = selected.device.online,
                        busy = hostStatusBusy,
                        unsupported = hostStatusUnsupported,
                        error = hostStatusError,
                        onRefresh = onRefreshHostStatus,
                    )
                }

                NorvelSectionHeader(norvelString(DesignR.string.norvel_client_section_my_devices), actionLabel = norvelString(DesignR.string.norvel_action_refresh), onAction = actions.refreshDevices)
                if (state.devices.isEmpty()) {
                    NorvelStatusBanner(norvelString(DesignR.string.norvel_client_no_devices_banner), isError = false)
                } else {
                    val nameCounts = remember(state.devices) { state.devices.groupingBy { it.name }.eachCount() }
                    NorvelSegmentedGroup {
                        state.devices.forEachIndexed { index, device ->
                            val isSelected = selected?.device?.id == device.id
                            val shortId = if (nameCounts.getValue(device.name) > 1) norvelString(DesignR.string.norvel_client_device_id_short_fmt, device.id.toString()) else null
                            val status = if (device.online) norvelString(DesignR.string.norvel_client_status_online) else norvelString(DesignR.string.norvel_client_status_offline)
                            NorvelSegmentedItem(
                                index = index,
                                count = state.devices.size,
                                headline = device.name,
                                supporting = listOfNotNull(status, shortId).joinToString(" · "),
                                leadingIcon = DesignR.drawable.ic_rs_home,
                                trailing = if (isSelected) {
                                    {
                                        Icon(
                                            painterResource(DesignR.drawable.ic_rs_check),
                                            contentDescription = norvelString(DesignR.string.norvel_client_selected_desc),
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(20.dp),
                                        )
                                    }
                                } else null,
                                enabled = !state.busy,
                                onClick = { actions.selectDevice(device.id, false) },
                            )
                        }
                    }
                }

                NorvelSectionHeader(norvelString(DesignR.string.norvel_client_section_notifications))
                Surface(
                    Modifier.fillMaxWidth(),
                    shape = ContinuousRoundedRectangle(22.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = RianDefaults.hairlineBorder(alpha = 0.7f),
                ) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            norvelString(DesignR.string.norvel_client_notifications_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (selected != null) {
                            key(state.api, selected.device.id) { ReviewListenerControls(state.api, selected.device) }
                        }
                        LocalReviewNoticeControl()
                    }
                }
                NorvelSegmentedGroup {
                    NorvelSegmentedItem(
                        index = 0,
                        count = 1,
                        headline = norvelString(DesignR.string.norvel_client_lan_relay_pairing),
                        supporting = norvelString(DesignR.string.norvel_client_lan_relay_sub),
                        leadingIcon = DesignR.drawable.ic_rs_link,
                        onClick = openPairingActivity,
                    )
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

                NorvelSectionHeader(norvelString(DesignR.string.norvel_section_about_privacy))
                NorvelAboutSection(
                    appName = norvelString(DesignR.string.norvel_client_app_name),
                    versionName = "0.0.1",
                    privacySummary = norvelString(DesignR.string.norvel_client_about_privacy_summary),
                )

                if (cacheNotice.isNotEmpty()) {
                    NorvelStatusBanner(cacheNotice, isError = false)
                }
                if (passwordNotice.isNotEmpty()) {
                    NorvelStatusBanner(passwordNotice, isError = false)
                }

                Spacer(Modifier.height(4.dp))
                NorvelSegmentedGroup {
                    NorvelSegmentedItem(
                        index = 0,
                        count = 3,
                        headline = norvelString(DesignR.string.norvel_change_password),
                        supporting = norvelString(DesignR.string.norvel_client_change_password_sub),
                        leadingIcon = DesignR.drawable.ic_rs_lock,
                        enabled = !state.busy,
                        onClick = { changePasswordOpen = true },
                    )
                    NorvelSegmentedItem(
                        index = 1,
                        count = 3,
                        headline = norvelString(DesignR.string.norvel_client_clear_cache),
                        supporting = if (hasLocalCache) norvelString(DesignR.string.norvel_client_clear_cache_sub) else norvelString(DesignR.string.norvel_client_clear_cache_empty),
                        leadingIcon = DesignR.drawable.ic_rs_close,
                        enabled = hasLocalCache && !state.busy,
                        onClick = onClearCache,
                    )
                    NorvelSegmentedItem(
                        index = 2,
                        count = 3,
                        headline = norvelString(DesignR.string.norvel_sign_out),
                        supporting = state.username.takeIf { it.isNotBlank() },
                        leadingIcon = DesignR.drawable.ic_rs_close,
                        destructive = true,
                        enabled = !state.busy,
                        onClick = actions.signOut,
                    )
                }
                val passwordUpdatedNotice = norvelString(DesignR.string.norvel_password_updated_client)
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
                Spacer(Modifier.height(16.dp))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun OfflineCachedChatScreen(
    deviceName: String,
    dialogue: Dialogue,
    updatedAt: Long,
    busy: Boolean,
    canWake: Boolean = false,
    wakeBusy: Boolean = false,
    wakeNotice: String = "",
    wakeError: Boolean = false,
    onWakeDevice: () -> Unit = {},
    errorMessage: String,
    onRefreshDevice: () -> Unit,
    hostStatusSummary: String? = null,
    onOpenHostStatus: () -> Unit,
    topBarActions: (@Composable RowScope.() -> Unit)? = null,
    autoPoll: @Composable () -> Unit,
) {
    autoPoll()
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    val syncTime = remember(updatedAt) {
        if (updatedAt > 0L) DateFormat.getDateTimeInstance().format(Date(updatedAt)) else ""
    }
    Scaffold(
        modifier = Modifier.fillMaxSize().nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
        topBar = {
            NorvelTopBar(
                title = norvelString(DesignR.string.norvel_app_name),
                actions = {
                    IconButton(onClick = onRefreshDevice, enabled = !busy) {
                        Icon(painterResource(DesignR.drawable.ic_rs_refresh), contentDescription = norvelString(DesignR.string.norvel_client_refresh_device_status_desc))
                    }
                    topBarActions?.invoke(this)
                },
                scrollBehavior = scrollBehavior,
            )
        },
    ) { insets ->
        Box(Modifier.fillMaxSize().padding(insets), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = 840.dp).fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = RianMargin, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                HostStatusHeaderPill(
                    deviceName = deviceName,
                    online = false,
                    statusLine = hostStatusSummary,
                    onOpenHostStatus = onOpenHostStatus,
                )
                if (busy || wakeBusy) {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth(),
                        color = RianDefaults.progress,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    )
                }
                if (errorMessage.isNotEmpty()) {
                    NorvelStatusBanner(errorMessage, isError = true)
                }
                if (wakeNotice.isNotEmpty()) {
                    NorvelStatusBanner(wakeNotice, isError = wakeError)
                }
                NorvelStatusBanner(
                    buildString {
                        append(norvelString(DesignR.string.norvel_client_offline_chat_banner))
                        if (syncTime.isNotEmpty()) append(norvelString(DesignR.string.norvel_client_offline_last_synced_fmt, syncTime))
                    },
                    isError = false,
                    actionLabel = if (canWake) (if (wakeBusy) norvelString(DesignR.string.norvel_client_wake_btn_waking) else norvelString(DesignR.string.norvel_client_wake_btn)) else norvelString(DesignR.string.norvel_client_refresh_device_status),
                    onAction = if (canWake) onWakeDevice else onRefreshDevice,
                )
                if (dialogue.summary.isNotBlank()) {
                    Surface(
                        Modifier.fillMaxWidth(),
                        shape = ContinuousRoundedRectangle(22.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = RianDefaults.hairlineBorder(alpha = 0.7f),
                    ) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                norvelString(DesignR.string.norvel_summary_title),
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            SelectionContainer {
                                Text(
                                    dialogue.summary,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
                if (dialogue.recent.isEmpty()) {
                    NorvelStatusBanner(norvelString(DesignR.string.norvel_client_offline_chat_empty), isError = false)
                } else {
                    val todayLabel = norvelString(DesignR.string.norvel_chat_today)
                    val yesterdayLabel = norvelString(DesignR.string.norvel_chat_yesterday)
                    dialogue.recent.forEach { turn ->
                        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
                                Surface(
                                    Modifier.widthIn(max = 560.dp),
                                    shape = ContinuousRoundedRectangle(20.dp),
                                    color = MaterialTheme.colorScheme.secondaryContainer,
                                    border = RianDefaults.hairlineBorder(alpha = 0.5f),
                                ) {
                                    SelectionContainer {
                                        Text(
                                            turn.question,
                                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurface,
                                        )
                                    }
                                }
                            }
                            Surface(
                                Modifier.widthIn(max = 620.dp),
                                shape = ContinuousRoundedRectangle(20.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                border = RianDefaults.hairlineBorder(alpha = 0.7f),
                            ) {
                                Column(
                                    Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        NorvelBrandMark(size = 20.dp, shape = CircleShape)
                                        Text(norvelString(DesignR.string.norvel_app_name), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurface)
                                        formatExchangeTime(turn.at, todayLabel = todayLabel, yesterdayLabel = yesterdayLabel)?.let { timestamp ->
                                            Text(
                                                timestamp,
                                                style = RianType.mono,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                    SelectionContainer {
                                        NorvelMarkdown(turn.answer, modifier = Modifier.fillMaxWidth())
                                    }
                                }
                            }
                        }
                    }
                }
                Text(
                    norvelString(DesignR.string.norvel_client_offline_chat_resume_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun OfflineCachedTasksScreen(
    deviceName: String,
    section: ClientTaskSection,
    onSelectSection: (ClientTaskSection) -> Unit,
    snapshot: CachedHostSnapshot,
    busy: Boolean,
    canWake: Boolean = false,
    wakeBusy: Boolean = false,
    wakeNotice: String = "",
    wakeError: Boolean = false,
    onWakeDevice: () -> Unit = {},
    errorMessage: String,
    onRefreshDevice: () -> Unit,
    onBack: () -> Unit = {},
    autoPoll: @Composable () -> Unit,
) {
    autoPoll()
    BackHandler(onBack = onBack)
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    val syncTime = remember(snapshot.updatedAt) {
        if (snapshot.updatedAt > 0L) DateFormat.getDateTimeInstance().format(Date(snapshot.updatedAt)) else ""
    }
    Scaffold(
        modifier = Modifier.fillMaxSize().nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
        topBar = {
            NorvelTopBar(
                title = norvelString(DesignR.string.norvel_client_tasks_title),
                onBack = onBack,
                actions = {
                    IconButton(onClick = onRefreshDevice, enabled = !busy) {
                        Icon(painterResource(DesignR.drawable.ic_rs_refresh), contentDescription = norvelString(DesignR.string.norvel_action_refresh))
                    }
                },
                scrollBehavior = scrollBehavior,
            )
        },
    ) { insets ->
        Box(Modifier.fillMaxSize().padding(insets), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = 840.dp).fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = RianMargin, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    ClientTaskSection.entries.forEachIndexed { index, item ->
                        SegmentedButton(
                            selected = section == item,
                            onClick = { onSelectSection(item) },
                            shape = SegmentedButtonDefaults.itemShape(index, ClientTaskSection.entries.size),
                        ) { Text(norvelString(item.labelRes)) }
                    }
                }
                if (busy || wakeBusy) {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth(),
                        color = RianDefaults.progress,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    )
                }
                if (errorMessage.isNotEmpty()) {
                    NorvelStatusBanner(errorMessage, isError = true)
                }
                if (wakeNotice.isNotEmpty()) {
                    NorvelStatusBanner(wakeNotice, isError = wakeError)
                }
                NorvelStatusBanner(
                    buildString {
                        append(norvelString(DesignR.string.norvel_client_offline_banner_fmt, deviceName))
                        if (syncTime.isNotEmpty()) append(norvelString(DesignR.string.norvel_client_offline_last_synced_fmt, syncTime))
                    },
                    isError = false,
                    actionLabel = if (canWake) (if (wakeBusy) norvelString(DesignR.string.norvel_client_wake_btn_waking) else norvelString(DesignR.string.norvel_client_wake_btn)) else norvelString(DesignR.string.norvel_client_refresh_device_status),
                    onAction = if (canWake) onWakeDevice else onRefreshDevice,
                )
                when (section) {
                    ClientTaskSection.ALL -> {
                        val items = snapshot.tasks.orEmpty()
                        if (items.isEmpty()) {
                            NorvelStatusBanner(
                                if (snapshot.tasks == null) norvelString(DesignR.string.norvel_client_offline_tasks_not_cached) else norvelString(DesignR.string.norvel_client_offline_tasks_empty),
                                isError = false,
                            )
                        } else {
                            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                items.forEachIndexed { index, task ->
                                    Surface(
                                        modifier = Modifier.fillMaxWidth(),
                                        shape = rianSegmentShape(index, items.size),
                                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                                        border = RianDefaults.hairlineBorder(alpha = 0.55f),
                                    ) {
                                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                            SelectionContainer { Text(task.instruction) }
                                            taskSummaryLabel(if (task.state == "cancelled") "cancelled" else task.summaryStatus)?.let {
                                                Text(
                                                    it,
                                                    style = MaterialTheme.typography.labelMedium,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    ClientTaskSection.REVIEWS -> {
                        val items = snapshot.reviews.orEmpty()
                        if (items.isEmpty()) {
                            NorvelStatusBanner(
                                if (snapshot.reviews == null) norvelString(DesignR.string.norvel_client_offline_reviews_not_cached) else norvelString(DesignR.string.norvel_client_offline_reviews_empty),
                                isError = false,
                            )
                        } else {
                            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                items.forEachIndexed { index, row ->
                                    Surface(
                                        modifier = Modifier.fillMaxWidth(),
                                        shape = rianSegmentShape(index, items.size),
                                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                                        border = RianDefaults.hairlineBorder(alpha = 0.55f),
                                    ) {
                                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                            SelectionContainer { Text(row.instruction) }
                                            Text(
                                                if (reviewDue(row.due)) norvelString(DesignR.string.norvel_client_offline_due_prefix_fmt, reviewTime(row.due)) else norvelString(DesignR.string.norvel_client_offline_review_prefix_fmt, reviewTime(row.due)),
                                                style = MaterialTheme.typography.labelMedium,
                                                color = if (reviewDue(row.due)) MaterialTheme.colorScheme.error
                                                    else MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                    ClientTaskSection.NOTES -> {
                        val items = snapshot.memories.orEmpty()
                        if (items.isEmpty()) {
                            NorvelStatusBanner(
                                if (snapshot.memories == null) norvelString(DesignR.string.norvel_client_offline_notes_not_cached) else norvelString(DesignR.string.norvel_client_offline_notes_empty),
                                isError = false,
                            )
                        } else {
                            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                items.forEachIndexed { index, mem ->
                                    Surface(
                                        modifier = Modifier.fillMaxWidth(),
                                        shape = rianSegmentShape(index, items.size),
                                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                                        border = RianDefaults.hairlineBorder(alpha = 0.55f),
                                    ) {
                                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                            SelectionContainer { Text(mem.content) }
                                            Text(
                                                "v${mem.revision} · ${DateFormat.getDateTimeInstance().format(Date(mem.updatedAt))}",
                                                style = RianType.mono,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MultiDevicePicker(
    state: AccountSessionState,
    actions: AccountSessionActions,
    openPairingActivity: () -> Unit,
) {
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    Scaffold(
        modifier = Modifier.fillMaxSize().nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
        topBar = { NorvelTopBar(title = norvelString(DesignR.string.norvel_client_select_host_title), scrollBehavior = scrollBehavior) },
    ) { insets ->
        Box(Modifier.fillMaxSize().padding(insets), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = 640.dp).fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = RianMargin, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(norvelString(DesignR.string.norvel_client_select_host_prompt), style = MaterialTheme.typography.bodyMedium)
                if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth(), color = RianDefaults.progress)
                if (state.message.isNotEmpty()) NorvelStatusBanner(state.message, isError = true)
                val nameCounts = remember(state.devices) { state.devices.groupingBy { it.name }.eachCount() }
                NorvelSegmentedGroup {
                    state.devices.forEachIndexed { index, device ->
                        val shortId = if (nameCounts.getValue(device.name) > 1) norvelString(DesignR.string.norvel_client_device_id_short_fmt, device.id.toString()) else null
                        val status = if (device.online) norvelString(DesignR.string.norvel_client_status_online) else norvelString(DesignR.string.norvel_client_status_offline)
                        NorvelSegmentedItem(
                            index = index,
                            count = state.devices.size,
                            headline = device.name,
                            supporting = listOfNotNull(status, shortId).joinToString(" · "),
                            leadingIcon = DesignR.drawable.ic_rs_home,
                            enabled = !state.busy,
                            onClick = { actions.selectDevice(device.id, false) },
                        )
                    }
                }
                OutlinedButton(
                    onClick = actions.refreshDevices,
                    enabled = !state.busy,
                    colors = RianDefaults.outlinedButtonColors(),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) { Text(norvelString(DesignR.string.norvel_client_refresh_devices)) }
                LocalReviewNoticeControl()
                NorvelSegmentedGroup {
                    NorvelSegmentedItem(
                        index = 0,
                        count = 1,
                        headline = norvelString(DesignR.string.norvel_client_lan_relay_pairing),
                        leadingIcon = DesignR.drawable.ic_rs_link,
                        onClick = openPairingActivity,
                    )
                }
                NorvelSegmentedGroup {
                    NorvelSegmentedItem(
                        index = 0,
                        count = 1,
                        headline = norvelString(DesignR.string.norvel_sign_out),
                        leadingIcon = DesignR.drawable.ic_rs_close,
                        destructive = true,
                        enabled = !state.busy,
                        onClick = actions.signOut,
                    )
                }
            }
        }
    }
}
