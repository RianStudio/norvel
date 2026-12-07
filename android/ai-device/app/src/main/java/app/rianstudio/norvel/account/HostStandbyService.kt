package app.rianstudio.norvel.account

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.os.UserManager
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import app.rianstudio.norvel.core.account.AccountApi
import app.rianstudio.norvel.core.account.AccountFailure
import app.rianstudio.norvel.core.account.AccountMemoryKeys
import app.rianstudio.norvel.core.account.AccountSessionStore
import app.rianstudio.norvel.core.account.ExchangeWakeups
import app.rianstudio.norvel.core.account.MemoryDelivery
import app.rianstudio.norvel.core.account.RegisteredDevice
import app.rianstudio.norvel.core.account.clearRetainedAccountLogin
import app.rianstudio.norvel.core.account.memoryContext
import app.rianstudio.norvel.core.account.progressContext
import app.rianstudio.norvel.core.account.updateRetainedAccountLogin
import app.rianstudio.norvel.R
import app.rianstudio.norvel.chat.CloudKeyStore
import app.rianstudio.norvel.chat.CompanionModel
import app.rianstudio.norvel.chat.ModelProvider
import app.rianstudio.norvel.chat.validKey
import app.rianstudio.norvel.pairing.AccessError
import app.rianstudio.norvel.pairing.AccessFailure
import app.rianstudio.norvel.pairing.MemoryApi
import app.rianstudio.norvel.pairing.MemorySession
import app.rianstudio.norvel.pairing.Scope
import app.rianstudio.norvel.reminders.ReminderNotifications
import app.rianstudio.norvel.storage.AccountTaskOwner
import app.rianstudio.norvel.storage.DeviceStore
import app.rianstudio.norvel.storage.StandbySession
import app.rianstudio.norvel.storage.StoreFailure
import app.rianstudio.norvel.storage.StoreIssue
import app.rianstudio.norvel.storage.requireDeviceUnlocked
import app.rianstudio.norvel.ui.DeviceAccountActivity
import app.rianstudio.norvel.design.R as DesignR

private val STANDBY_MEMORY_SCOPES = setOf(
    Scope.DEVICE_READ,
    Scope.MEMORY_READ,
    Scope.MEMORY_WRITE,
    Scope.MEMORY_DELETE,
)

internal suspend fun handleAccountMemoryDelivery(
    context: Context,
    standbySession: StandbySession?,
    api: AccountApi,
    keys: AccountMemoryKeys,
    delivery: MemoryDelivery,
    followUp: CompanionModel?,
) {
    val grant = api.verifyMemory(delivery.accessId)
    require(grant.deviceKey == keys.publicKey)
    val packet = api.receivePacket(delivery, true) ?: return
    val coroutineContext = currentCoroutineContext()
    val session = MemorySession(grant.id) { scope ->
        coroutineContext.ensureActive()
        if (scope !in STANDBY_MEMORY_SCOPES) throw AccessFailure(AccessError.FORBIDDEN)
        if (api.verifyMemory(grant.id) != grant) throw IOException("Device memory session changed")
    }
    val info = memoryContext(grant.deviceId, grant.id, delivery.exchangeId, false)
    val request = keys.open(grant.clientKey, info, packet.bytes)
    val reply = try {
        val owner = AccountTaskOwner(api.serviceOrigin, grant.deviceId.toString())
        var sequence = 0
        val publish: ((String) -> Unit)? = if (!packet.acceptsProgress) null else { text ->
            val bytes = text.encodeToByteArray()
            try {
                val frameInfo = progressContext(grant.deviceId, delivery, ++sequence)
                api.sendProgress(delivery, sequence, keys.seal(grant.clientKey, frameInfo, bytes))
            } finally {
                bytes.fill(0)
            }
        }
        val store = DeviceStore(context.applicationContext, standbySession = standbySession)
        val appContext = context.applicationContext
        MemoryApi(
            store = store,
            taskOwner = owner,
            followUp = followUp,
            publish = publish,
            deviceStatusProvider = { collectHostDeviceStatus(appContext, followUp?.providerLabel) },
        ).handle(request, session)
    } finally {
        request.fill(0)
    }
    val plain = ByteBuffer.allocate(2 + reply.body.size).putShort(reply.status.toShort()).put(reply.body).array()
    reply.body.fill(0)
    try {
        if (api.verifyMemory(grant.id) != grant) throw IOException("Device memory session changed")
        coroutineContext.ensureActive()
        val replyInfo = memoryContext(grant.deviceId, grant.id, delivery.exchangeId, true)
        api.sendPacket(delivery, true, keys.seal(grant.clientKey, replyInfo, plain))
    } finally {
        plain.fill(0)
    }
}

internal suspend fun confirmAccountReviewChallenge(
    context: Context,
    standbySession: StandbySession?,
    api: AccountApi,
    challenge: UUID,
) {
    val registration = api.activeRegistration()
    val store = DeviceStore(context.applicationContext, standbySession = standbySession)
    val owner = AccountTaskOwner(registration.origin, registration.id.toString())
    val now = System.currentTimeMillis()
    val policy = ReminderNotifications(context).policy()
    val signal = try {
        if (store.installationId() != registration.installation.toString()) return
        val token = if (policy.allowedAt(now, now, 0, ZoneId.systemDefault()) <= now) {
            store.latestDueReviewToken(owner, now)
        } else {
            null
        }
        if (standbySession != null) standbySession.requireActive(context) else requireDeviceUnlocked(context)
        token?.let { UUID.nameUUIDFromBytes(("review-notice/" + it).encodeToByteArray()).toString() }.orEmpty()
    } catch (_: StoreFailure) {
        ""
    }
    currentCoroutineContext().ensureActive()
    try {
        api.confirmReview(challenge, signal)
    } catch (failure: AccountFailure) {
        if (failure.status != 409) throw failure
    }
}

internal data class HostStandbySnapshot(
    val active: Boolean = false,
    val presenceIssue: Boolean = false,
    val deviceName: String = "",
    val sessionExpiredMessage: String = "",
    val chargingKeepAlive: Boolean = false,
    val wifiLockHeld: Boolean = false,
    val wakeLockHeld: Boolean = false,
    val pushWakeReady: Boolean = false,
)

internal data class StandbyHostSession(
    val api: AccountApi,
    val keys: AccountMemoryKeys,
    val registeredDevice: RegisteredDevice,
    val username: String,
)

internal object HostStandbyRuntime {
    private val mutableState = MutableStateFlow(HostStandbySnapshot())
    val state: StateFlow<HostStandbySnapshot> = mutableState.asStateFlow()

    private var hostSession: StandbyHostSession? = null
    private var dbSession: StandbySession? = null
    private var followUpProvider: ModelProvider? = null
    private var followUpModelId: String? = null
    private var followUpModel: CompanionModel? = null
    private var serviceStopper: (() -> Unit)? = null

    @Synchronized
    fun isActive(): Boolean = hostSession != null && dbSession?.isActive() == true

    @Synchronized
    fun attachedSession(): StandbyHostSession? = if (isActive()) hostSession else null

    @Synchronized
    fun currentDbSession(): StandbySession? = dbSession?.takeIf { it.isActive() }

    @Synchronized
    fun currentFollowUp(): Pair<ModelProvider?, CompanionModel?> = followUpProvider to followUpModel

    @Synchronized
    fun currentFollowUpModelId(): String? = followUpModelId

    @Synchronized
    internal fun activate(
        hostSession: StandbyHostSession,
        dbSession: StandbySession,
        followUpProvider: ModelProvider?,
        followUpModel: CompanionModel?,
        followUpModelId: String? = followUpProvider?.modelId,
        onStart: () -> Unit = {},
        onStop: () -> Unit = {},
    ) {
        if (this.dbSession !== dbSession) {
            this.dbSession?.close()
        }
        this.hostSession = hostSession
        this.dbSession = dbSession
        this.followUpProvider = followUpProvider
        this.followUpModelId = if (followUpProvider != null) followUpModelId?.takeIf { it.isNotBlank() } ?: followUpProvider.modelId else null
        this.followUpModel = followUpModel
        this.serviceStopper = onStop
        mutableState.value = HostStandbySnapshot(
            active = true,
            presenceIssue = false,
            deviceName = hostSession.registeredDevice.name,
            sessionExpiredMessage = "",
        )
        onStart()
    }

    fun start(
        context: Context,
        hostSession: StandbyHostSession,
        dbSession: StandbySession,
        followUpProvider: ModelProvider?,
        followUpModel: CompanionModel?,
        followUpModelId: String? = followUpProvider?.modelId,
    ) {
        val app = context.applicationContext
        val serviceIntent = Intent(app, HostStandbyService::class.java)
        activate(
            hostSession = hostSession,
            dbSession = dbSession,
            followUpProvider = followUpProvider,
            followUpModel = followUpModel,
            followUpModelId = followUpModelId,
            onStart = { ContextCompat.startForegroundService(app, serviceIntent) },
            onStop = { app.stopService(serviceIntent) },
        )
    }

    @Synchronized
    fun updateFollowUp(
        provider: ModelProvider?,
        model: CompanionModel?,
        modelId: String? = provider?.modelId,
    ) {
        if (!isActive()) return
        followUpProvider = provider
        followUpModelId = modelId?.takeIf { it.isNotBlank() } ?: provider?.modelId
        followUpModel = model
    }

    @Synchronized
    fun updateRegisteredDevice(device: RegisteredDevice) {
        val current = hostSession ?: return
        hostSession = current.copy(registeredDevice = device)
        mutableState.value = mutableState.value.copy(deviceName = device.name)
    }

    @Synchronized
    internal fun updatePresenceIssue(issue: Boolean) {
        if (!isActive()) return
        mutableState.value = mutableState.value.copy(presenceIssue = issue)
    }

    @Synchronized
    internal fun updatePowerProfile(chargingKeepAlive: Boolean, wifiLockHeld: Boolean, wakeLockHeld: Boolean) {
        if (!isActive()) return
        mutableState.value = mutableState.value.copy(
            chargingKeepAlive = chargingKeepAlive,
            wifiLockHeld = wifiLockHeld,
            wakeLockHeld = wakeLockHeld,
        )
    }

    @Synchronized
    internal fun updatePushWakeReady(ready: Boolean) {
        if (!isActive()) return
        mutableState.value = mutableState.value.copy(pushWakeReady = ready)
    }

    @Synchronized
    fun clearNotice() {
        if (mutableState.value.sessionExpiredMessage.isNotEmpty()) {
            mutableState.value = mutableState.value.copy(sessionExpiredMessage = "")
        }
    }

    fun stop(
        context: Context?,
        closeTransport: Boolean,
        expiredMessage: String = "",
    ) {
        val previousHost: StandbyHostSession?
        val previousDb: StandbySession?
        val previousModel: CompanionModel?
        val stopper: (() -> Unit)?
        synchronized(this) {
            previousHost = hostSession
            previousDb = dbSession
            previousModel = followUpModel
            stopper = serviceStopper
            hostSession = null
            dbSession = null
            followUpProvider = null
            followUpModelId = null
            followUpModel = null
            serviceStopper = null
            mutableState.value = HostStandbySnapshot(
                active = false,
                presenceIssue = false,
                deviceName = "",
                sessionExpiredMessage = expiredMessage,
                chargingKeepAlive = false,
                wifiLockHeld = false,
                wakeLockHeld = false,
            )
        }
        previousDb?.close()
        if (closeTransport) {
            previousModel?.close()
            previousHost?.api?.close()
        }
        stopper?.invoke()
        if (stopper == null && context != null) {
            context.applicationContext.stopService(Intent(context.applicationContext, HostStandbyService::class.java))
        }
    }
}

internal object HostStandbyPreference {
    private const val FILE_NAME = "norvel_host_standby.optin"

    private fun file(context: Context): File = File(context.noBackupFilesDir, FILE_NAME)

    internal fun isEnabled(file: File): Boolean =
        runCatching { file.isFile && file.readText(Charsets.UTF_8).trim() == "1" }.getOrDefault(false)

    internal fun setEnabled(file: File, enabled: Boolean) {
        runCatching {
            if (enabled) {
                file.parentFile?.let { if (!it.exists()) it.mkdirs() }
                file.writeText("1", Charsets.UTF_8)
            } else if (file.exists()) {
                file.delete()
            }
        }
    }

    fun isEnabled(context: Context): Boolean = isEnabled(file(context))

    fun setEnabled(context: Context, enabled: Boolean) = setEnabled(file(context), enabled)
}

class HostStandbyService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var workerJob: Job? = null
    private var recoveryJob: Job? = null
    private var networkJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var standbyWakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var powerReceiverRegistered = false
    private val networkRestored = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    private val heartbeatTrigger = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    private val firstNetworkSignal = AtomicBoolean(true)

    private val powerReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (HostStandbyRuntime.isActive()) {
                syncPowerProfile(updateNotification = true)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val power = getSystemService(PowerManager::class.java)
        wakeLock = power
            ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "norvel:host_standby")
            ?.apply { setReferenceCounted(false) }
        standbyWakeLock = power
            ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "norvel:host_standby_keepalive")
            ?.apply { setReferenceCounted(false) }
        wifiLock = applicationContext.getSystemService(WifiManager::class.java)
            ?.createWifiLock(wifiLockMode(), "norvel:host_standby_wifi")
            ?.apply { setReferenceCounted(false) }
        registerPowerReceiver()
        registerNetworkObserver()
        networkJob = serviceScope.launch {
            networkRestored.collect {
                delay(400)
                if (HostStandbyRuntime.isActive()) {
                    startLoops()
                } else if (HostStandbyPreference.isEnabled(applicationContext)) {
                    startHeadlessRecovery()
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            HostStandbyPreference.setEnabled(applicationContext, false)
            cancelHeartbeatAlarm()
            recoveryJob?.cancel()
            HostStandbyRuntime.stop(applicationContext, closeTransport = true)
            stopSelf()
            return START_NOT_STICKY
        }
        val session = HostStandbyRuntime.attachedSession()
        val dbSession = HostStandbyRuntime.currentDbSession()
        if (session == null || dbSession == null) {
            if (!HostStandbyPreference.isEnabled(applicationContext)) {
                cancelHeartbeatAlarm()
                stopSelf()
                return START_NOT_STICKY
            }
            val charging = syncPowerProfile(updateNotification = false)
            startForegroundNotification(
                if (intent?.action == ACTION_REMOTE_WAKE) "Remote wake received. Restoring host…" else "Restoring host connection…",
                charging,
            )
            scheduleHeartbeatAlarm()
            startHeadlessRecovery()
            return START_STICKY
        }
        if (intent?.action == ACTION_HEARTBEAT || intent?.action == ACTION_REMOTE_WAKE) {
            syncPowerProfile(updateNotification = false)
            scheduleHeartbeatAlarm()
            if (workerJob == null || workerJob?.isActive != true) {
                startLoops()
            } else {
                heartbeatTrigger.tryEmit(Unit)
            }
            return START_STICKY
        }
        val charging = syncPowerProfile(updateNotification = false)
        startForegroundNotification(session.registeredDevice.name, charging)
        scheduleHeartbeatAlarm()
        if (workerJob == null || workerJob?.isActive != true) {
            startLoops()
        }
        return START_STICKY
    }

    private fun startHeadlessRecovery() {
        if (recoveryJob?.isActive == true || HostStandbyRuntime.isActive()) return
        recoveryJob = serviceScope.launch {
            if (!HostStandbyPreference.isEnabled(applicationContext)) {
                cancelHeartbeatAlarm()
                stopSelf()
                return@launch
            }
            val userManager = getSystemService(UserManager::class.java)
            if (userManager?.isUserUnlocked != true) return@launch
            val origin = runCatching { getString(R.string.account_origin) }.getOrNull().orEmpty()
            val saved = if (origin.isNotBlank()) AccountSessionStore.load(applicationContext, origin) else null
            if (saved == null) {
                HostStandbyPreference.setEnabled(applicationContext, false)
                cancelHeartbeatAlarm()
                stopSelf()
                return@launch
            }

            var dbSession: StandbySession? = null
            var api: AccountApi? = null
            var companionModel: CompanionModel? = null
            try {
                val standbyDb = withWakeLock {
                    DeviceStore(applicationContext).openStandbySession(allowLocked = true)
                }
                dbSession = standbyDb
                val newApi = AccountApi(origin)
                api = newApi
                withWakeLock { newApi.verifyLogin(saved) }
                val keys = AccountMemoryKeys()
                val installationId = DeviceStore(applicationContext, standbySession = standbyDb).installationId()
                val registered = withWakeLock { newApi.register(installationId, Build.MODEL.take(64)) }
                withWakeLock { newApi.renewDeviceKey(keys.publicKey) }
                val refreshed = newApi.retain(saved.username, keys.publicKey)
                updateRetainedAccountLogin(applicationContext, refreshed)

                val cloud = CloudKeyStore.load(applicationContext)
                var provider: ModelProvider? = null
                var modelId: String? = null
                if (cloud.autoEnable) {
                    val activeProvider = cloud.activeProvider
                    val savedKey = activeProvider?.let { cloud.keys[it]?.takeIf(::validKey) }
                    if (activeProvider != null && savedKey != null) {
                        val chosenModel = cloud.selectedModelFor(activeProvider)
                        provider = activeProvider
                        modelId = chosenModel
                        companionModel = CompanionModel(
                            savedKey,
                            activeProvider.createModel(chosenModel),
                            providerLabel = activeProvider.displayNameFor(chosenModel),
                            supportsImages = activeProvider.supportsImagesFor(chosenModel),
                        ) {
                            val active = HostStandbyRuntime.currentDbSession()
                            if (active != null) active.requireActive(applicationContext)
                            else requireDeviceUnlocked(applicationContext)
                        }
                    }
                }

                if (!HostStandbyPreference.isEnabled(applicationContext)) {
                    companionModel?.close()
                    newApi.close()
                    standbyDb.close()
                    cancelHeartbeatAlarm()
                    stopSelf()
                    return@launch
                }

                val app = applicationContext
                HostStandbyRuntime.activate(
                    hostSession = StandbyHostSession(newApi, keys, registered, saved.username),
                    dbSession = standbyDb,
                    followUpProvider = provider,
                    followUpModel = companionModel,
                    followUpModelId = modelId,
                    onStop = { app.stopService(Intent(app, HostStandbyService::class.java)) },
                )
                dbSession = null
                api = null
                companionModel = null

                val charging = syncPowerProfile(updateNotification = false)
                getSystemService(NotificationManager::class.java)?.notify(
                    NOTIFICATION_ID,
                    buildStandbyNotification(registered.name, charging),
                )
                scheduleHeartbeatAlarm()
                startLoops()
            } catch (cancelled: CancellationException) {
                companionModel?.close()
                api?.close()
                dbSession?.close()
                throw cancelled
            } catch (failure: StoreFailure) {
                companionModel?.close()
                api?.close()
                dbSession?.close()
                if (failure.issue == StoreIssue.LOCKED) {
                    val charging = syncPowerProfile(updateNotification = false)
                    getSystemService(NotificationManager::class.java)?.notify(
                        NOTIFICATION_ID,
                        buildStandbyNotification("Unlock this device once to migrate keys and resume standby", charging),
                    )
                    cancelHeartbeatAlarm()
                } else {
                    HostStandbyPreference.setEnabled(applicationContext, false)
                    cancelHeartbeatAlarm()
                    stopSelf()
                }
            } catch (failure: AccountFailure) {
                companionModel?.close()
                api?.close()
                dbSession?.close()
                if (failure.status == 401 || failure.status == 409) {
                    clearRetainedAccountLogin(applicationContext)
                    HostStandbyPreference.setEnabled(applicationContext, false)
                    cancelHeartbeatAlarm()
                    stopSelf()
                } else {
                    val charging = syncPowerProfile(updateNotification = false)
                    getSystemService(NotificationManager::class.java)?.notify(
                        NOTIFICATION_ID,
                        buildStandbyNotification("Network unavailable. Waiting to reconnect…", charging),
                    )
                    scheduleHeartbeatAlarm()
                }
            } catch (_: IOException) {
                companionModel?.close()
                api?.close()
                dbSession?.close()
                val charging = syncPowerProfile(updateNotification = false)
                getSystemService(NotificationManager::class.java)?.notify(
                    NOTIFICATION_ID,
                    buildStandbyNotification("Network unavailable, waiting to reconnect…", charging),
                )
                scheduleHeartbeatAlarm()
            } catch (_: Exception) {
                companionModel?.close()
                api?.close()
                dbSession?.close()
                scheduleHeartbeatAlarm()
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun wifiLockMode(): Int = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        WifiManager.WIFI_MODE_FULL_LOW_LATENCY
    } else {
        WifiManager.WIFI_MODE_FULL_HIGH_PERF
    }

    private fun isDeviceCharging(): Boolean {
        val battery = getSystemService(BatteryManager::class.java)
        if (battery?.isCharging == true) return true
        val sticky = ContextCompat.registerReceiver(
            this,
            null,
            IntentFilter(Intent.ACTION_BATTERY_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        val status = sticky?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        return status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
    }

    @Synchronized
    private fun syncPowerProfile(updateNotification: Boolean): Boolean {
        runCatching {
            val lock = wifiLock
            if (lock != null && !lock.isHeld) lock.acquire()
        }
        val charging = isDeviceCharging()
        runCatching {
            if (HostStandbyRuntime.isActive()) {
                standbyWakeLock?.acquire(STANDBY_WAKELOCK_TIMEOUT_MS)
            } else if (standbyWakeLock?.isHeld == true) {
                standbyWakeLock?.release()
            }
        }
        val wifiHeld = wifiLock?.isHeld == true
        val wakeHeld = standbyWakeLock?.isHeld == true
        HostStandbyRuntime.updatePowerProfile(
            chargingKeepAlive = charging,
            wifiLockHeld = wifiHeld,
            wakeLockHeld = wakeHeld,
        )
        if (updateNotification) {
            HostStandbyRuntime.attachedSession()?.let { session ->
                getSystemService(NotificationManager::class.java)?.notify(
                    NOTIFICATION_ID,
                    buildStandbyNotification(session.registeredDevice.name, charging),
                )
            }
        }
        return charging
    }

    private fun heartbeatPendingIntent(): PendingIntent = PendingIntent.getService(
        this,
        HEARTBEAT_ALARM_REQUEST_CODE,
        Intent(this, HostStandbyService::class.java).setAction(ACTION_HEARTBEAT),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun scheduleHeartbeatAlarm() {
        if (!HostStandbyRuntime.isActive() && !HostStandbyPreference.isEnabled(applicationContext)) return
        val alarms = getSystemService(AlarmManager::class.java) ?: return
        runCatching {
            alarms.setAndAllowWhileIdle(
                AlarmManager.ELAPSED_REALTIME_WAKEUP,
                SystemClock.elapsedRealtime() + HEARTBEAT_ALARM_INTERVAL_MS,
                heartbeatPendingIntent(),
            )
        }
    }

    private fun cancelHeartbeatAlarm() {
        val alarms = getSystemService(AlarmManager::class.java) ?: return
        runCatching { alarms.cancel(heartbeatPendingIntent()) }
    }

    private fun startForegroundNotification(deviceName: String, charging: Boolean) {
        val manager = getSystemService(NotificationManager::class.java)
        manager?.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                "Host Lock-Screen Standby",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Shown when \"Keep connected while locked\" is enabled. Tap Stop Standby anytime."
                setShowBadge(false)
            },
        )
        val type = if (Build.VERSION.SDK_INT >= 34) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING
        } else {
            0
        }
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            buildStandbyNotification(deviceName, charging),
            type,
        )
    }

    private fun buildStandbyNotification(deviceName: String, charging: Boolean): Notification {
        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, DeviceAccountActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, HostStandbyService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val modeLabel = if (charging) "Charging keep-alive standby" else "Lock-screen standby (battery)"
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(DesignR.drawable.ic_rs_home)
            .setContentTitle("Norvel Host Standby Active")
            .setContentText("$deviceName · $modeLabel")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openApp)
            .addAction(
                Notification.Action.Builder(
                    null,
                    "Stop Standby",
                    stopIntent,
                ).build(),
            )
            .build()
    }

    private fun startLoops() {
        workerJob?.cancel()
        val session = HostStandbyRuntime.attachedSession() ?: return
        val dbSession = HostStandbyRuntime.currentDbSession() ?: return
        workerJob = serviceScope.launch {
            session.api.evictIdleConnections()
            launch { HostPushWake.syncToken(applicationContext, session.api) }
            launch { runPresenceLoop(session.api, dbSession) }
            launch { runMemoryLoop(session.api, session.keys, dbSession) }
        }
    }

    private suspend fun runPresenceLoop(api: AccountApi, dbSession: StandbySession) {
        var first = true
        var hadFailure = false
        while (HostStandbyRuntime.isActive()) {
            if (!first) {
                val waitMs = if (hadFailure) PRESENCE_RETRY_MS else PRESENCE_INTERVAL_MS
                withTimeoutOrNull(waitMs) { heartbeatTrigger.first() }
            }
            first = false
            syncPowerProfile(updateNotification = false)
            scheduleHeartbeatAlarm()
            try {
                val challenge = withWakeLock { api.renewPresence() }
                if (challenge != null) {
                    withWakeLock {
                        confirmAccountReviewChallenge(applicationContext, dbSession, api, challenge)
                    }
                }
                hadFailure = false
                HostStandbyRuntime.updatePresenceIssue(false)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: AccountFailure) {
                when (failure.status) {
                    401, 409 -> {
                        clearRetainedAccountLogin(applicationContext)
                        HostStandbyPreference.setEnabled(applicationContext, false)
                        val msg = if (failure.status == 409) "This device session has ended. Please sign in again."
                        else "Session expired. Please sign in again."
                        cancelHeartbeatAlarm()
                        HostStandbyRuntime.stop(applicationContext, closeTransport = true, expiredMessage = msg)
                        stopSelf()
                        return
                    }
                    else -> {
                        api.evictIdleConnections()
                        hadFailure = true
                        HostStandbyRuntime.updatePresenceIssue(true)
                    }
                }
            } catch (_: IOException) {
                api.evictIdleConnections()
                hadFailure = true
                HostStandbyRuntime.updatePresenceIssue(true)
            }
        }
    }

    private suspend fun runMemoryLoop(api: AccountApi, keys: AccountMemoryKeys, dbSession: StandbySession) {
        var wakeups: ExchangeWakeups? = null
        try {
            var bound = false
            while (HostStandbyRuntime.isActive()) {
                try {
                    if (!bound) {
                        if (api.bindMemoryDevice(keys.publicKey)) {
                            wakeups = ExchangeWakeups(serviceScope, "inbox", 15_000L, 3_000L, api::openInboxSocket)
                        }
                        bound = true
                    }
                    api.nextMemory()?.let { delivery ->
                        val (_, model) = HostStandbyRuntime.currentFollowUp()
                        withWakeLock {
                            handleAccountMemoryDelivery(applicationContext, dbSession, api, keys, delivery, model)
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: AccountFailure) {
                    if (failure.status == 401 || (!bound && failure.status in listOf(404, 409))) return
                } catch (_: IOException) {
                    // Wait for next poll or network restore.
                } catch (_: IllegalArgumentException) {
                    // Ignore invalid envelope; no operation authorized.
                }
                wakeups?.awaitNext() ?: delay(3_000)
            }
        } finally {
            wakeups?.close()
        }
    }

    private inline fun <T> withWakeLock(block: () -> T): T {
        val lock = wakeLock
        lock?.acquire(WAKE_LOCK_TIMEOUT_MS)
        return try {
            block()
        } finally {
            if (lock?.isHeld == true) lock.release()
        }
    }

    private fun registerPowerReceiver() {
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
        }
        ContextCompat.registerReceiver(this, powerReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        powerReceiverRegistered = true
    }

    private fun registerNetworkObserver() {
        val cm = getSystemService(ConnectivityManager::class.java) ?: return
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                if (!firstNetworkSignal.getAndSet(false)) {
                    networkRestored.tryEmit(Unit)
                }
            }
        }
        networkCallback = callback
        runCatching { cm.registerDefaultNetworkCallback(callback) }
    }

    override fun onDestroy() {
        cancelHeartbeatAlarm()
        if (powerReceiverRegistered) {
            runCatching { unregisterReceiver(powerReceiver) }
            powerReceiverRegistered = false
        }
        networkCallback?.let { callback ->
            runCatching { getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(callback) }
        }
        networkCallback = null
        networkJob?.cancel()
        workerJob?.cancel()
        serviceScope.cancel()
        if (standbyWakeLock?.isHeld == true) standbyWakeLock?.release()
        if (wakeLock?.isHeld == true) wakeLock?.release()
        if (wifiLock?.isHeld == true) wifiLock?.release()
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP = "app.rianstudio.norvel.action.STOP_HOST_STANDBY"
        const val ACTION_HEARTBEAT = "app.rianstudio.norvel.action.HEARTBEAT_HOST_STANDBY"
        const val ACTION_REMOTE_WAKE = "app.rianstudio.norvel.action.REMOTE_WAKE_HOST_STANDBY"
        private const val CHANNEL_ID = "norvel_host_standby"
        private const val NOTIFICATION_ID = 4102
        private const val HEARTBEAT_ALARM_REQUEST_CODE = 4103
        private const val PRESENCE_INTERVAL_MS = 20_000L
        private const val PRESENCE_RETRY_MS = 5_000L
        private const val HEARTBEAT_ALARM_INTERVAL_MS = 25_000L
        private const val WAKE_LOCK_TIMEOUT_MS = 120_000L
        private const val STANDBY_WAKELOCK_TIMEOUT_MS = 10 * 60_000L
    }
}
