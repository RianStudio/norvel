package app.rianstudio.norvel.ui

import android.Manifest
import android.app.Activity
import android.app.ActivityManager
import android.app.Application.ActivityLifecycleCallbacks
import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import app.rianstudio.norvel.core.account.AccountSessionActions
import app.rianstudio.norvel.core.account.AccountSessionState
import app.rianstudio.norvel.companion.*
import app.rianstudio.norvel.chat.ChatFailure
import app.rianstudio.norvel.chat.CloudKeyStore
import app.rianstudio.norvel.chat.CompanionDialogue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import app.rianstudio.norvel.chat.CompanionModel
import app.rianstudio.norvel.chat.FollowUpFailure
import app.rianstudio.norvel.chat.ManagedGatewayChat
import app.rianstudio.norvel.chat.ModelProvider
import app.rianstudio.norvel.chat.SavedCloudConfig
import app.rianstudio.norvel.chat.validKey
import app.rianstudio.norvel.chat.validModelId
import java.io.IOException
import java.nio.ByteBuffer
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import app.rianstudio.norvel.core.account.AccountFailure
import app.rianstudio.norvel.core.account.ManagedAiCatalog
import app.rianstudio.norvel.core.account.ManagedModelOption
import app.rianstudio.norvel.storage.MemoryFailure
import app.rianstudio.norvel.storage.MemoryIssue
import app.rianstudio.norvel.storage.MemoryReviewTicket
import app.rianstudio.norvel.storage.requireDeviceUnlocked
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import app.rianstudio.norvel.core.account.AccountApi
import app.rianstudio.norvel.core.account.AccountMemoryKeys
import app.rianstudio.norvel.core.account.AttachedHostSession
import app.rianstudio.norvel.core.account.MemoryDelivery
import app.rianstudio.norvel.account.HostPushWake
import app.rianstudio.norvel.account.HostStandbyPreference
import app.rianstudio.norvel.account.HostStandbyRuntime
import app.rianstudio.norvel.account.StandbyHostSession
import app.rianstudio.norvel.account.confirmAccountReviewChallenge
import app.rianstudio.norvel.account.handleAccountMemoryDelivery
import app.rianstudio.norvel.storage.StandbySession
import app.rianstudio.norvel.core.account.DeviceIdentityUnavailable
import app.rianstudio.norvel.core.account.AccountActivity
import app.rianstudio.norvel.reminders.ReminderNotifications
import app.rianstudio.norvel.R
import app.rianstudio.norvel.storage.AccountTaskOwner
import app.rianstudio.norvel.storage.SelectedVersion
import app.rianstudio.norvel.storage.StoreFailure
import app.rianstudio.norvel.storage.StoreIssue
import app.rianstudio.norvel.storage.DeviceStore
import app.rianstudio.norvel.sync.ContextSyncStatePersistence
import app.rianstudio.norvel.sync.SyncKeyStore

class DeviceAccountActivity : AccountActivity() {
    override val accountOrigin get() = getString(R.string.account_origin)
    override val isDevice = true
    override suspend fun installationId(): String = try {
        DeviceStore(applicationContext).installationId()
    } catch (failure: StoreFailure) {
        throw DeviceIdentityUnavailable(failure.issue.messageResource())
    }

    @Volatile private var followUpApi: AccountApi? = null
    private var followUp by mutableStateOf<CompanionModel?>(null)
    private var followUpProvider by mutableStateOf<ModelProvider?>(null)
    private var followUpModelId by mutableStateOf<String?>(null)
    private var followUpGeneration by mutableIntStateOf(0)
    private var attachedToStandby by mutableStateOf(false)
    private var standbyBusy by mutableStateOf(false)
    private var standbyNotice by mutableStateOf("")
    private var healthRefresh by mutableIntStateOf(0)
    private var pendingStandbyStart: (() -> Unit)? = null
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        pendingStandbyStart?.invoke()
        pendingStandbyStart = null
    }
    private var cloudDialogOpen by mutableStateOf(false)
    private var personaDialogOpen by mutableStateOf(false)
    private var e2eeSyncDialogOpen by mutableStateOf(false)
    private var syncStateRefresh by mutableIntStateOf(0)
    private var savedCloudConfig by mutableStateOf(SavedCloudConfig())
    private var cloudConfigLoaded by mutableStateOf(false)
    private var managedCatalog by mutableStateOf<ManagedAiCatalog?>(null)
    private var managedCatalogLoaded by mutableStateOf(false)
    private var activeManagedModel by mutableStateOf<ManagedModelOption?>(null)
    private var userDisabledCloud by mutableStateOf(false)
    private val speechModels = lazy { ForegroundSpeechModel(applicationContext) }
    private var pendingMicrophonePermission: ((Boolean) -> Unit)? = null
    private val microphonePermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        pendingMicrophonePermission?.invoke(granted)
        pendingMicrophonePermission = null
    }

    internal override fun attachedHostSession(): AttachedHostSession? =
        HostStandbyRuntime.attachedSession()?.let {
            AttachedHostSession(it.api, it.keys, it.registeredDevice, it.username)
        }

    override fun keepHostForegroundAcrossStop(): Boolean = HostStandbyRuntime.isActive()

    override fun isHostManagedExternally(): Boolean = HostStandbyRuntime.isActive()

    internal override fun onHostDeviceRenamed(device: app.rianstudio.norvel.core.account.RegisteredDevice) {
        HostStandbyRuntime.updateRegisteredDevice(device)
    }

    override fun onSessionCleared() {
        attachedToStandby = false
        managedCatalog = null
        managedCatalogLoaded = false
        activeManagedModel = null
        userDisabledCloud = false
        HostStandbyPreference.setEnabled(applicationContext, false)
        HostStandbyRuntime.stop(applicationContext, closeTransport = false)
        SyncKeyStore.clear(applicationContext)
    }

    private fun isIgnoringBatteryOptimizations(): Boolean =
        getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(packageName) == true

    private fun isBackgroundRestricted(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
            getSystemService(ActivityManager::class.java)?.isBackgroundRestricted == true

    private fun areNotificationsGranted(): Boolean {
        val managerGranted = getSystemService(NotificationManager::class.java)?.areNotificationsEnabled() == true
        val runtimeGranted = Build.VERSION.SDK_INT < 33 ||
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        return managerGranted && runtimeGranted
    }

    private fun openBatteryOptimizationSettings() {
        val packageUri = Uri.fromParts("package", packageName, null)
        val detailsIntent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri)
        if (!isIgnoringBatteryOptimizations()) {
            val batteryIntent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
            runCatching { startActivity(batteryIntent) }
                .recoverCatching { startActivity(detailsIntent) }
        } else {
            runCatching { startActivity(detailsIntent) }
        }
    }

    private fun openNotificationSettings() {
        val notifyIntent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
        val fallbackIntent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", packageName, null),
        )
        runCatching { startActivity(notifyIntent) }
            .recoverCatching { startActivity(fallbackIntent) }
    }

    private fun clearSpeechModel() {
        if (!isDestroyed && speechModels.isInitialized()) speechModels.value.clear()
    }

    private fun disableFollowUp(userInitiated: Boolean = false) {
        val hadCloud = followUp != null ||
            followUpProvider != null ||
            followUpModelId != null ||
            activeManagedModel != null ||
            followUpApi != null
        followUp?.close()
        followUp = null
        followUpApi = null
        followUpProvider = null
        followUpModelId = null
        activeManagedModel = null
        HostStandbyRuntime.updateFollowUp(null, null, null)
        if (userInitiated) {
            userDisabledCloud = true
            savedCloudConfig = savedCloudConfig.copy(autoEnable = false)
            lifecycleScope.launch(Dispatchers.IO) {
                CloudKeyStore.setAutoEnable(applicationContext, false)
            }
        }
        if (hadCloud) followUpGeneration++
    }

    private fun activateManagedModel(api: AccountApi, option: ManagedModelOption) {
        val previous = followUp
        val nextModel = CompanionModel(
            key = "managed-gateway",
            model = ManagedGatewayChat(
                endpointUrl = api.managedAiChatUrl(),
                modelId = option.id,
                calls = api.managedAiCallFactory(),
            ),
            providerLabel = "Norvel Managed · ${option.label}",
            supportsImages = option.supportsImages,
        ) { if (!HostStandbyRuntime.isActive()) requireDeviceUnlocked(this@DeviceAccountActivity) }
        userDisabledCloud = false
        followUpApi = api
        followUpProvider = null
        followUpModelId = option.id
        activeManagedModel = option
        followUp = nextModel
        HostStandbyRuntime.updateFollowUp(null, nextModel, option.id)
        previous?.close()
        followUpGeneration++
    }

    private fun clearCloudPrompt() {
        cloudDialogOpen = false
    }

    override fun onPause() {
        clearCloudPrompt()
        if (!HostStandbyRuntime.isActive()) disableFollowUp()
        clearSpeechModel()
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) clearSpeechModel()
    }

    private suspend fun <T> mapCompanionFailure(block: suspend () -> T): T = try {
        block()
    } catch (failure: FollowUpFailure) {
        throw DialogueFailure(failure.code)
    } catch (failure: ChatFailure) {
        throw DialogueFailure("MODEL_" + failure.issue.name, failure.retryAfterSeconds)
    } catch (failure: MemoryFailure) {
        throw DialogueFailure(failure.issue.name)
    } catch (failure: StoreFailure) {
        throw DialogueFailure(when (failure.issue) {
            StoreIssue.INVALID_TEXT -> "INVALID_REQUEST"
            StoreIssue.LOCKED -> "DEVICE_LOCKED"
            StoreIssue.KEY_UNAVAILABLE -> "KEY_UNAVAILABLE"
            StoreIssue.STORAGE_UNAVAILABLE -> "STORAGE_UNAVAILABLE"
        })
    } catch (failure: AccountFailure) {
        throw when (failure.status) {
            401 -> DialogueFailure("UNAUTHENTICATED")
            403 -> DialogueFailure("FORBIDDEN")
            409 -> DialogueFailure("SESSION_EXPIRED")
            else -> failure
        }
    }

    private fun createDialogueChannel(store: DeviceStore, api: AccountApi): suspend () -> DialogueChannel = {
        mapCompanionFailure {
            withContext(Dispatchers.IO) {
                val registration = api.activeRegistration()
                val owner = AccountTaskOwner(registration.origin, registration.id.toString())
                val standbyDb = HostStandbyRuntime.currentDbSession()
                val activeStore = if (standbyDb != null) DeviceStore(applicationContext, standbySession = standbyDb) else store
                val verify = {
                    if (standbyDb == null || !standbyDb.isActive()) requireDeviceUnlocked(this@DeviceAccountActivity)
                    check(api.activeRegistration() == registration)
                }
                val noteTickets = ConcurrentHashMap<String, MemoryReviewTicket>()
                object : DialogueChannel {
                    override val supportsSaveNote = true
                    override val supportsReferenceNotes = true
                    override val supportsCreateTask = true
                    override val supportsImageInput = true
                    override suspend fun verify() = mapCompanionFailure { withContext(Dispatchers.IO) { verify.invoke() } }
                    override suspend fun prepareSaveNote(): String = mapCompanionFailure {
                        withContext(Dispatchers.IO) {
                            verify.invoke()
                            val ticket = MemoryReviewTicket()
                            noteTickets[ticket.id.toString()] = ticket
                            ticket.id.toString()
                        }
                    }
                    override suspend fun commitSaveNote(requestId: String, content: String): SavedCompanionNote =
                        mapCompanionFailure {
                            withContext(Dispatchers.IO) {
                                verify.invoke()
                                val ticket = noteTickets[requestId] ?: throw MemoryFailure(MemoryIssue.REQUEST_EXPIRED)
                                val saved = activeStore.confirmMemory(ticket, content)
                                noteTickets.remove(requestId)
                                SavedCompanionNote(saved.memoryId, saved.revision)
                            }
                        }
                    override suspend fun searchReferences(query: String): List<CompanionReferenceCandidate> =
                        mapCompanionFailure {
                            withContext(Dispatchers.IO) {
                                activeStore.accountTaskSources(query, 0, 10, verify).map {
                                    CompanionReferenceCandidate(it.memoryId, it.revision, it.excerpt, it.related)
                                }
                            }
                        }
                    override suspend fun readReference(memoryId: String): CompanionReferenceDetail =
                        mapCompanionFailure {
                            withContext(Dispatchers.IO) {
                                val id = try {
                                    UUID.fromString(memoryId).also { if (it.toString() != memoryId) throw FollowUpFailure("INVALID_REQUEST") }
                                } catch (_: IllegalArgumentException) {
                                    throw FollowUpFailure("INVALID_REQUEST")
                                }
                                val note = activeStore.getMemory(id, verify)
                                CompanionReferenceDetail(note.memoryId, note.revision, note.content, note.sourceKind)
                            }
                        }
                    override suspend fun read() = mapCompanionFailure {
                        withContext(Dispatchers.IO) { CompanionDialogue(activeStore, owner, followUp, verify).read() }
                    }
                    override suspend fun send(id: UUID, revision: Long, question: String, progress: (String) -> Unit) =
                        sendWithReferences(id, revision, question, emptyList(), progress)
                    override suspend fun sendWithReferences(
                        id: UUID,
                        revision: Long,
                        question: String,
                        references: List<CompanionNoteRef>,
                        progress: (String) -> Unit,
                    ) = sendTurn(id, revision, question, references, null, progress)
                    override suspend fun sendTurn(
                        id: UUID,
                        revision: Long,
                        question: String,
                        references: List<CompanionNoteRef>,
                        image: CompanionImageAttachment?,
                        progress: (String) -> Unit,
                    ) = mapCompanionFailure {
                        withContext(Dispatchers.IO) {
                            CompanionDialogue(activeStore, owner, followUp, verify).send(
                                id,
                                revision,
                                question,
                                progress,
                                references.map { SelectedVersion(it.memoryId, it.revision) },
                                image?.let { app.rianstudio.norvel.chat.ModelImage(it.mimeType, it.base64Data) },
                            )
                        }
                    }
                    override suspend fun updateSummary(revision: Long, summary: String) =
                        mapCompanionFailure {
                            withContext(Dispatchers.IO) {
                                CompanionDialogue(activeStore, owner, followUp, verify).updateSummary(revision, summary)
                            }
                        }
                    override suspend fun compress(revision: Long) =
                        mapCompanionFailure {
                            withContext(Dispatchers.IO) {
                                CompanionDialogue(activeStore, owner, followUp, verify).compress(revision)
                            }
                        }
                    override suspend fun createTaskFromNote(
                        taskId: UUID,
                        instruction: String,
                        note: CompanionNoteRef,
                    ): CreatedCompanionTask = mapCompanionFailure {
                        withContext(Dispatchers.IO) {
                            val created = activeStore.createAccountTask(
                                owner,
                                taskId,
                                instruction,
                                listOf(SelectedVersion(note.memoryId, note.revision)),
                                verify,
                            )
                            CreatedCompanionTask(created.taskId, created.instructionRevision)
                        }
                    }
                    override suspend fun setTaskReminder(
                        taskId: String,
                        expectedRevision: Int,
                        reminderToken: UUID,
                        dueAtEpochMillis: Long,
                    ): Long = mapCompanionFailure {
                        withContext(Dispatchers.IO) {
                            val id = UUID.fromString(taskId)
                            activeStore.changeAccountReminder(
                                owner,
                                id,
                                expectedRevision,
                                reminderToken,
                                dueAtEpochMillis,
                                null,
                                verify,
                            ).dueAt
                        }
                    }
                }
            }
        }
    }

    private fun toggleStandby(state: AccountSessionState, store: DeviceStore) {
        if (standbyBusy) return
        if (HostStandbyRuntime.isActive()) {
            attachedToStandby = false
            HostStandbyPreference.setEnabled(applicationContext, false)
            HostStandbyRuntime.stop(applicationContext, closeTransport = false)
            resumeActivityHostLoops()
            lifecycleScope.launch(Dispatchers.IO) {
                HostPushWake.clearTokenBestEffort(state.api)
            }
            standbyNotice = "Keep connected while locked turned off. Host will disconnect when locked or leaving this page."
            return
        }
        val registeredDevice = state.registeredDevice ?: return
        val keys = state.keys ?: return
        fun startStandby() {
            standbyBusy = true
            standbyNotice = ""
            lifecycleScope.launch {
                try {
                    val dbSession = withContext(Dispatchers.IO) { store.openStandbySession() }
                    HostStandbyPreference.setEnabled(applicationContext, true)
                    suspendActivityHostLoops()
                    HostStandbyRuntime.start(
                        context = applicationContext,
                        hostSession = StandbyHostSession(state.api, keys, registeredDevice, state.username),
                        dbSession = dbSession,
                        followUpProvider = followUpProvider,
                        followUpModel = followUp,
                        followUpModelId = followUpModelId,
                    )
                    attachedToStandby = true
                    standbyNotice = "Keep connected while locked enabled. Use \"Stop Standby\" in the notification to turn it off anytime."
                } catch (_: StoreFailure) {
                    standbyNotice = "Unlock the device and initialize the encrypted store before enabling standby."
                } catch (_: Exception) {
                    standbyNotice = "Failed to enable lock-screen standby. Please try again."
                } finally {
                    standbyBusy = false
                }
            }
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            pendingStandbyStart = ::startStandby
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            startStandby()
        }
    }

    @Composable
    internal override fun SignedInShell(state: AccountSessionState, actions: AccountSessionActions): Boolean {
        val store = remember { DeviceStore(applicationContext) }
        val registered = state.registeredDevice != null
        val standbyState by HostStandbyRuntime.state.collectAsState()
        var batteryExempt by remember { mutableStateOf(isIgnoringBatteryOptimizations()) }
        var backgroundRestricted by remember { mutableStateOf(isBackgroundRestricted()) }
        var notificationsGranted by remember { mutableStateOf(areNotificationsGranted()) }
        var autoDockOnCharge by remember { mutableStateOf(HostDockPreference.isAutoDockOnCharge(applicationContext)) }
        DisposableEffect(registered, autoDockOnCharge) {
            if (!registered || !autoDockOnCharge) return@DisposableEffect onDispose {}
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    if (intent.action != Intent.ACTION_POWER_CONNECTED) return
                    val currentDevice = state.registeredDevice ?: return
                    val currentKeys = state.keys ?: return
                    if (!HostStandbyRuntime.isActive() && !standbyBusy &&
                        !getSystemService(KeyguardManager::class.java).isDeviceLocked
                    ) {
                        lifecycleScope.launch {
                            runCatching {
                                val dbSession = withContext(Dispatchers.IO) { store.openStandbySession() }
                                HostStandbyPreference.setEnabled(applicationContext, true)
                                suspendActivityHostLoops()
                                HostStandbyRuntime.start(
                                    context = applicationContext,
                                    hostSession = StandbyHostSession(state.api, currentKeys, currentDevice, state.username),
                                    dbSession = dbSession,
                                    followUpProvider = followUpProvider,
                                    followUpModel = followUp,
                                    followUpModelId = followUpModelId,
                                )
                                attachedToStandby = true
                            }
                        }
                    }
                    startWorkspaceTracking(true)
                    startActivity(Intent(this@DeviceAccountActivity, HostDockActivity::class.java))
                }
            }
            ContextCompat.registerReceiver(
                this@DeviceAccountActivity,
                receiver,
                IntentFilter(Intent.ACTION_POWER_CONNECTED),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            onDispose { runCatching { unregisterReceiver(receiver) } }
        }
        LaunchedEffect(standbyState.active, healthRefresh) {
            batteryExempt = isIgnoringBatteryOptimizations()
            backgroundRestricted = isBackgroundRestricted()
            notificationsGranted = areNotificationsGranted()
            if (standbyState.active) {
                attachedToStandby = true
                if (followUp == null) {
                    val (provider, model) = HostStandbyRuntime.currentFollowUp()
                    if (model != null) {
                        val runtimeModelId = HostStandbyRuntime.currentFollowUpModelId() ?: provider?.modelId
                        followUpApi = state.api
                        followUpProvider = provider
                        followUpModelId = runtimeModelId
                        activeManagedModel = if (provider == null) {
                            managedCatalog?.models?.find { it.id == runtimeModelId }
                        } else {
                            null
                        }
                        followUp = model
                        followUpGeneration++
                    }
                }
            } else if (attachedToStandby) {
                attachedToStandby = false
                val expiredMessage = standbyState.sessionExpiredMessage
                HostStandbyRuntime.clearNotice()
                followUpApi = null
                disableFollowUp()
                clearDetachedHostSession(expiredMessage)
            }
        }
        LaunchedEffect(state.api, state.registeredDevice?.id) {
            val loaded = withContext(Dispatchers.IO) { CloudKeyStore.load(applicationContext) }
            savedCloudConfig = loaded
            cloudConfigLoaded = true
        }
        LaunchedEffect(state.api, state.registeredDevice?.id) {
            managedCatalogLoaded = false
            val catalog = if (state.registeredDevice != null) {
                runCatching { withContext(Dispatchers.IO) { state.api.managedAiCatalog() } }.getOrNull()
            } else {
                null
            }
            managedCatalog = catalog
            managedCatalogLoaded = true
        }
        LaunchedEffect(
            cloudConfigLoaded,
            managedCatalogLoaded,
            state.api,
            state.registeredDevice?.id,
            savedCloudConfig,
            managedCatalog,
            followUp,
            userDisabledCloud,
        ) {
            if (!cloudConfigLoaded || state.registeredDevice == null || followUp != null || userDisabledCloud) {
                return@LaunchedEffect
            }
            if (getSystemService(KeyguardManager::class.java).isDeviceLocked) return@LaunchedEffect
            val provider = savedCloudConfig.activeProvider
            val savedKey = provider?.let { savedCloudConfig.keys[it]?.takeIf(::validKey) }
            if (savedCloudConfig.autoEnable && provider != null && savedKey != null) {
                val chosenModel = savedCloudConfig.selectedModelFor(provider)
                followUpApi = state.api
                followUpProvider = provider
                followUpModelId = chosenModel
                activeManagedModel = null
                followUp = CompanionModel(
                    savedKey,
                    provider.createModel(chosenModel),
                    providerLabel = provider.displayNameFor(chosenModel),
                    supportsImages = provider.supportsImagesFor(chosenModel),
                ) { if (!HostStandbyRuntime.isActive()) requireDeviceUnlocked(this@DeviceAccountActivity) }
                HostStandbyRuntime.updateFollowUp(followUpProvider, followUp, chosenModel)
                followUpGeneration++
            } else if (managedCatalogLoaded) {
                val catalog = managedCatalog?.takeIf { it.enabled } ?: return@LaunchedEffect
                val defaultOpt = catalog.models.find { it.id == catalog.defaultModelId }
                    ?: catalog.models.firstOrNull()
                    ?: return@LaunchedEffect
                activateManagedModel(state.api, defaultOpt)
            }
        }
        val effectivePresenceIssue = state.presenceIssue || (standbyState.active && standbyState.presenceIssue)
        val effectiveState = if (effectivePresenceIssue != state.presenceIssue) {
            state.copy(presenceIssue = effectivePresenceIssue)
        } else {
            state
        }
        val launchInWorkspace: (Intent) -> Unit = { intent ->
            startWorkspaceTracking(registered)
            startActivity(intent)
        }
        var e2eeSyncSummary by remember { mutableStateOf("Passphrase-derived key · Tap to configure zero-knowledge sync") }
        LaunchedEffect(state.api, state.username, syncStateRefresh) {
            val loaded = withContext(Dispatchers.IO) {
                SyncKeyStore.load(applicationContext, state.api.serviceOrigin, state.username)
            }
            e2eeSyncSummary = if (loaded != null) {
                val ver = loaded.lastSyncedVersion
                loaded.wipeKey()
                "Unlocked · Local sync v$ver"
            } else {
                "Locked or unconfigured · Passphrase-derived zero-knowledge encryption"
            }
        }
        DeviceShell(
            state = effectiveState,
            actions = actions,
            followUpProvider = followUpProvider,
            followUpModelId = followUpModelId,
            configuredProviderCount = savedCloudConfig.keys.size,
            managedCatalog = managedCatalog,
            activeManagedModel = activeManagedModel,
            onSelectManagedModel = { option -> activateManagedModel(state.api, option) },
            onRefreshQuota = {
                lifecycleScope.launch {
                    val fresh = runCatching { withContext(Dispatchers.IO) { state.api.aiQuota() } }.getOrNull()
                    if (fresh != null) {
                        managedCatalog = managedCatalog?.copy(quota = fresh)
                    }
                }
            },
            followUpGeneration = followUpGeneration,
            standbyActive = standbyState.active,
            standbyBusy = standbyBusy,
            standbyNotice = standbyNotice,
            standbyCharging = standbyState.chargingKeepAlive,
            standbyWifiLock = standbyState.wifiLockHeld,
            standbyWakeLock = standbyState.wakeLockHeld,
            pushWakeReady = standbyState.pushWakeReady,
            autoDockOnCharge = autoDockOnCharge,
            ignoringBatteryOptimizations = batteryExempt,
            backgroundRestricted = backgroundRestricted,
            notificationsGranted = notificationsGranted,
            onToggleStandby = { toggleStandby(state, store) },
            onOpenDockMode = { launchInWorkspace(Intent(this, HostDockActivity::class.java)) },
            onToggleAutoDock = {
                val next = !autoDockOnCharge
                autoDockOnCharge = next
                HostDockPreference.setAutoDockOnCharge(applicationContext, next)
            },
            onOpenBatterySettings = ::openBatteryOptimizationSettings,
            onOpenNotificationSettings = ::openNotificationSettings,
            onRequestEnableCloud = {
                val catalog = managedCatalog?.takeIf { it.enabled }
                val defaultOpt = catalog?.models?.find { it.id == catalog.defaultModelId }
                    ?: catalog?.models?.firstOrNull()
                if (defaultOpt != null) {
                    activateManagedModel(state.api, defaultOpt)
                } else {
                    cloudDialogOpen = true
                }
            },
            onRequestSwitchCloud = { cloudDialogOpen = true },
            onDisableCloud = { disableFollowUp(userInitiated = true) },
            companionConnect = { createDialogueChannel(store, state.api) },
            openLocalDevice = ::openLocalDevice,
            openMemories = { launchInWorkspace(Intent(this, MemoryActivity::class.java)) },
            openDraftTasks = { reviewsFirst ->
                val intent = Intent(this, DraftTaskActivity::class.java)
                if (reviewsFirst) intent.action = DraftTaskActivity.OPEN_REVIEWS
                launchInWorkspace(intent)
            },
            openDraftTask = ::openDraftTask,
            openLocalVoice = {
                launchInWorkspace(Intent(this, LocalVoiceActivity::class.java).setAction(LocalVoiceActivity.LOCAL_TOOLS))
            },
            openLocalVision = { launchInWorkspace(Intent(this, LocalVisionActivity::class.java)) },
            openBackup = {
                lifecycleScope.launch {
                    val canExport = runCatching {
                        withContext(Dispatchers.IO) { store.read() != null }
                    }.getOrDefault(false)
                    launchInWorkspace(
                        Intent(this@DeviceAccountActivity, BackupActivity::class.java)
                            .putExtra(BackupActivity.EXTRA_CAN_EXPORT, canExport),
                    )
                }
            },
            openPersonaMemory = { personaDialogOpen = true },
            openE2eeSync = { e2eeSyncDialogOpen = true },
            e2eeSyncSummary = e2eeSyncSummary,
            workspaceAccountControls = {
                AccountTaskAssignment(store, state.api)
                AccountDraftGeneration(store, state.api, ::openDraftTask)
            },
            dictationFactory = { context, hasFocus ->
                AndroidCompanionDictation(
                    context = context,
                    hasFocus = hasFocus,
                    speechModels = speechModels,
                    scope = lifecycleScope,
                    requestMicrophonePermission = { onResult ->
                        pendingMicrophonePermission = onResult
                        microphonePermission.launch(Manifest.permission.RECORD_AUDIO)
                    },
                )
            },
        )
        if (cloudDialogOpen) {
            CloudProviderConfigDialog(
                savedConfig = savedCloudConfig,
                activeProvider = followUpProvider,
                activeModelId = followUpModelId,
                onDismiss = ::clearCloudPrompt,
                onProviderVerified = { provider, apiKey, models, chosenModel ->
                    savedCloudConfig = savedCloudConfig.copy(
                        keys = savedCloudConfig.keys + (provider to apiKey),
                        selectedModels = savedCloudConfig.selectedModels + (provider to chosenModel),
                        verifiedModels = savedCloudConfig.verifiedModels + (provider to models),
                    )
                    lifecycleScope.launch(Dispatchers.IO) {
                        savedCloudConfig = CloudKeyStore.saveVerifiedProvider(
                            applicationContext,
                            provider = provider,
                            apiKey = apiKey,
                            models = models,
                            selectedModel = chosenModel,
                            activate = false,
                            autoEnable = savedCloudConfig.autoEnable,
                        )
                    }
                },
                onClearSavedKey = { target ->
                    if (followUpProvider == target) {
                        disableFollowUp(userInitiated = false)
                    }
                    savedCloudConfig = savedCloudConfig.copy(
                        activeProvider = if (savedCloudConfig.activeProvider == target) null else savedCloudConfig.activeProvider,
                        autoEnable = if (savedCloudConfig.activeProvider == target) false else savedCloudConfig.autoEnable,
                        keys = savedCloudConfig.keys - target,
                        selectedModels = savedCloudConfig.selectedModels - target,
                        verifiedModels = savedCloudConfig.verifiedModels - target,
                    )
                    lifecycleScope.launch {
                        savedCloudConfig = withContext(Dispatchers.IO) {
                            CloudKeyStore.clearKey(applicationContext, target)
                        }
                    }
                },
                onConfirmActivate = { provider, keyToSave, chosenModel ->
                    val modelId = chosenModel.trim().takeIf(::validModelId) ?: provider.defaultModelId
                    val previous = followUp
                    val nextModel = CompanionModel(
                        keyToSave,
                        provider.createModel(modelId),
                        providerLabel = provider.displayNameFor(modelId),
                        supportsImages = provider.supportsImagesFor(modelId),
                    ) { if (!HostStandbyRuntime.isActive()) requireDeviceUnlocked(this@DeviceAccountActivity) }
                    userDisabledCloud = false
                    activeManagedModel = null
                    followUpApi = state.api
                    followUpProvider = provider
                    followUpModelId = modelId
                    followUp = nextModel
                    HostStandbyRuntime.updateFollowUp(provider, nextModel, modelId)
                    previous?.close()
                    followUpGeneration++
                    val modelsForProvider = savedCloudConfig.verifiedModelsFor(provider)
                    savedCloudConfig = savedCloudConfig.copy(
                        activeProvider = provider,
                        autoEnable = true,
                        keys = savedCloudConfig.keys + (provider to keyToSave),
                        selectedModels = savedCloudConfig.selectedModels + (provider to modelId),
                    )
                    lifecycleScope.launch(Dispatchers.IO) {
                        savedCloudConfig = CloudKeyStore.saveVerifiedProvider(
                            applicationContext,
                            provider = provider,
                            apiKey = keyToSave,
                            models = modelsForProvider,
                            selectedModel = modelId,
                            activate = true,
                            autoEnable = true,
                        )
                    }
                    clearCloudPrompt()
                },
            )
        }
        if (personaDialogOpen) {
            PersonaMemoryDialog(
                store = store,
                onDismiss = { personaDialogOpen = false },
            )
        }
        val activeRegistered = state.registeredDevice
        if (e2eeSyncDialogOpen && activeRegistered != null) {
            E2eeSyncDialog(
                origin = state.api.serviceOrigin,
                username = state.username,
                deviceId = activeRegistered.id.toString(),
                api = state.api,
                store = store,
                persistence = remember { ContextSyncStatePersistence(applicationContext) },
                onSyncStateChanged = { syncStateRefresh++ },
                onDismiss = { e2eeSyncDialogOpen = false },
            )
        }
        return true
    }

    internal override suspend fun handleMemory(api: AccountApi, keys: AccountMemoryKeys, delivery: MemoryDelivery) {
        val chat = followUp?.takeIf { followUpApi === api }
        handleAccountMemoryDelivery(
            context = applicationContext,
            standbySession = HostStandbyRuntime.currentDbSession(),
            api = api,
            keys = keys,
            delivery = delivery,
            followUp = chat,
        )
    }

    internal override suspend fun confirmReview(api: AccountApi, challenge: UUID) {
        confirmAccountReviewChallenge(
            context = applicationContext,
            standbySession = HostStandbyRuntime.currentDbSession(),
            api = api,
            challenge = challenge,
        )
    }

    private val workspace = HostWorkspaceTracker<Activity>()
    override val workspaceVisible get() = workspace.hasOtherVisible(this)

    private val pages = object : ActivityLifecycleCallbacks {
        override fun onActivityStarted(activity: Activity) {
            workspace.onStarted(activity, activity.taskId == taskId, isHostWorkspaceClass(activity.javaClass))
        }

        override fun onActivityStopped(activity: Activity) {
            if (workspace.onStopped(activity)) {
                stopTracking()
                if (!keepHostForegroundAcrossStop()) leaveAccountForeground()
            }
        }

        override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
        override fun onActivityResumed(activity: Activity) = Unit
        override fun onActivityPaused(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
        override fun onActivityDestroyed(activity: Activity) = Unit
    }

    private fun startWorkspaceTracking(registered: Boolean) {
        if (registered && workspace.begin(this)) {
            application.registerActivityLifecycleCallbacks(pages)
        }
    }

    override fun openLocalDevice(registered: Boolean) {
        startWorkspaceTracking(registered)
        startActivity(Intent(this, DeviceActivity::class.java).setAction(DeviceActivity.ACCOUNT_WORKSPACE))
    }

    private fun openDraftTask(taskId: String) {
        startWorkspaceTracking(true)
        startActivity(Intent(this, DraftTaskActivity::class.java).putExtra(DraftTaskActivity.EXTRA_TASK_ID, taskId))
    }

    private fun stopTracking() {
        if (workspace.active) application.unregisterActivityLifecycleCallbacks(pages)
        workspace.reset()
    }

    override fun onStart() {
        super.onStart()
        ReminderNotifications(this).requestRefresh()
    }

    override fun onResume() {
        super.onResume()
        healthRefresh++
        if (attachedToStandby && !HostStandbyRuntime.isActive()) {
            attachedToStandby = false
            val expiredMessage = HostStandbyRuntime.state.value.sessionExpiredMessage
            HostStandbyRuntime.clearNotice()
            followUpApi = null
            disableFollowUp()
            clearDetachedHostSession(expiredMessage)
        } else if (HostStandbyRuntime.isActive()) {
            attachedToStandby = true
        }
    }

    override fun onDestroy() {
        stopTracking()
        if (!HostStandbyRuntime.isActive()) leaveAccountForeground()
        pendingMicrophonePermission = null
        pendingStandbyStart = null
        if (speechModels.isInitialized()) speechModels.value.close()
        super.onDestroy()
    }
}
