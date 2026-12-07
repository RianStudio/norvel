package app.rianstudio.norvel.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Bundle
import android.os.SystemClock
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.kyant.capsule.ContinuousRoundedRectangle
import com.rianstudio.designsystem.theme.Product
import com.rianstudio.designsystem.theme.RianDefaults
import com.rianstudio.designsystem.theme.RianStatusDot
import com.rianstudio.designsystem.theme.RianTheme
import com.rianstudio.designsystem.theme.RianType
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import app.rianstudio.norvel.account.HostDockSummary
import app.rianstudio.norvel.account.HostStandbyRuntime
import app.rianstudio.norvel.account.collectHostDockSummary
import app.rianstudio.norvel.core.ui.NorvelBrandMark
import app.rianstudio.norvel.core.ui.withNorvelLocale
import app.rianstudio.norvel.core.ui.NorvelStatusBanner
import app.rianstudio.norvel.core.ui.NorvelStatusPill

internal const val DOCK_IDLE_DIM_TIMEOUT_MS = 30_000L
internal const val DOCK_NIGHT_LUX_ENTER = 6f
internal const val DOCK_NIGHT_LUX_EXIT = 15f
internal const val DOCK_OVERHEAT_TEMP_C = 43.0
internal const val DOCK_LOW_BATTERY_PERCENT = 20

internal enum class DockDisplayMode { AWAKE, DIM, NIGHT_CLOCK }

internal data class DockAlert(val message: String, val isError: Boolean)

/** Resolves dock display brightness state using idle timeout, light hysteresis, and urgent alerts. */
internal fun resolveDockDisplayMode(
    nowMs: Long,
    lastInteractionMs: Long,
    manualBright: Boolean,
    ambientLux: Float?,
    currentlyNight: Boolean,
    hasUrgentAlert: Boolean,
    idleTimeoutMs: Long = DOCK_IDLE_DIM_TIMEOUT_MS,
): DockDisplayMode {
    if (manualBright || (nowMs - lastInteractionMs) < idleTimeoutMs) {
        return DockDisplayMode.AWAKE
    }
    val isDark = when {
        ambientLux == null -> false
        currentlyNight -> ambientLux < DOCK_NIGHT_LUX_EXIT
        else -> ambientLux < DOCK_NIGHT_LUX_ENTER
    }
    return if (isDark && !hasUrgentAlert) DockDisplayMode.NIGHT_CLOCK else DockDisplayMode.DIM
}

internal fun isProximityNear(distanceCm: Float, maxRangeCm: Float): Boolean =
    distanceCm >= 0f && maxRangeCm > 0f && distanceCm < minOf(maxRangeCm, 5f)

internal fun evaluateDockAlert(
    standbyActive: Boolean,
    presenceIssue: Boolean,
    health: HostDockSummary,
): DockAlert? {
    val severeThermal = health.thermalStatus in setOf("severe", "critical", "emergency", "shutdown")
    val highBatteryTemp = health.batteryTempC != null && health.batteryTempC >= DOCK_OVERHEAT_TEMP_C
    if (severeThermal || highBatteryTemp) {
        val tempHint = health.batteryTempC?.let {
            String.format(Locale.US, " (%.1f °C)", it)
        }.orEmpty()
        return DockAlert("Host temperature is high$tempHint. Improve ventilation or pause charging.", isError = true)
    }
    if (health.networkLabel == "No network") {
        return DockAlert("Host has no network connection. Remote clients cannot reach it.", isError = true)
    }
    if (!standbyActive) {
        return DockAlert("\"Keep connected while locked\" is off. Leaving this screen may disconnect the host.", isError = true)
    }
    if (presenceIssue) {
        return DockAlert("Reconnecting online status. Check your network connection.", isError = false)
    }
    val level = health.batteryLevel
    if (!health.charging && level != null && level <= DOCK_LOW_BATTERY_PERCENT) {
        return DockAlert("Unplugged and battery is low ($level%). Please connect power.", isError = true)
    }
    return null
}

internal fun formatDockHealthLine(health: HostDockSummary): String {
    val parts = buildList {
        health.batteryTempC?.let { add(String.format(Locale.US, "%.1f °C", it)) }
        if (health.networkLabel != "Unknown" && health.networkLabel.isNotBlank()) {
            add(health.networkLabel)
        }
        health.storageAvailableBytes?.let { free ->
            val gb = free / (1024.0 * 1024.0 * 1024.0)
            add(String.format(Locale.US, "%.1f GB free", gb))
        }
        health.memoryUsedPercent?.let { add("RAM $it%") }
    }
    return parts.joinToString(" · ")
}

internal object HostDockPreference {
    private const val FILE_NAME = "norvel_host_dock.optin"

    @Volatile
    internal var isActive: Boolean = false

    private fun file(context: Context): File = File(context.noBackupFilesDir, FILE_NAME)

    internal fun isAutoDockOnCharge(file: File): Boolean =
        runCatching { file.isFile && file.readText(Charsets.UTF_8).trim() == "1" }.getOrDefault(false)

    internal fun setAutoDockOnCharge(file: File, enabled: Boolean) {
        runCatching {
            if (enabled) {
                file.parentFile?.let { if (!it.exists()) it.mkdirs() }
                file.writeText("1", Charsets.UTF_8)
            } else if (file.exists()) {
                file.delete()
            }
        }
    }

    fun isAutoDockOnCharge(context: Context): Boolean = isAutoDockOnCharge(file(context))

    fun setAutoDockOnCharge(context: Context, enabled: Boolean) = setAutoDockOnCharge(file(context), enabled)
}

class HostDockActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(newBase.withNorvelLocale())
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        enableEdgeToEdge()
        applyImmersiveDockBars()
        setContent {
            RianTheme(product = Product.Norvel, darkTheme = true) {
                var displayMode by remember { mutableStateOf(DockDisplayMode.AWAKE) }
                LaunchedEffect(displayMode) {
                    val attrs = window.attributes
                    attrs.screenBrightness = when (displayMode) {
                        DockDisplayMode.AWAKE -> WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                        DockDisplayMode.DIM -> DIM_SCREEN_BRIGHTNESS
                        DockDisplayMode.NIGHT_CLOCK -> NIGHT_SCREEN_BRIGHTNESS
                    }
                    window.attributes = attrs
                }
                HostDockScreen(
                    onDisplayModeChanged = { displayMode = it },
                    onExitDock = { finish() },
                )
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyImmersiveDockBars()
    }

    override fun onResume() {
        super.onResume()
        HostDockPreference.isActive = true
        applyImmersiveDockBars()
    }

    override fun onPause() {
        HostDockPreference.isActive = false
        super.onPause()
    }

    private fun applyImmersiveDockBars() {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }

    private companion object {
        const val DIM_SCREEN_BRIGHTNESS = 0.04f
        const val NIGHT_SCREEN_BRIGHTNESS = 0.01f
    }
}

private val CLOCK_FORMATTER = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)
private val DATE_FORMATTER = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.US)
private val HOST_WEEKDAYS = arrayOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
private val SHIFT_OFFSETS = listOf(
    0 to 0,
    8 to -6,
    -8 to 6,
    6 to 10,
    -6 to -10,
    10 to 0,
    -10 to 0,
)

@Composable
private fun HostDockScreen(
    onDisplayModeChanged: (DockDisplayMode) -> Unit,
    onExitDock: () -> Unit,
) {
    val context = LocalContext.current
    val standbyState by HostStandbyRuntime.state.collectAsState()
    var health by remember { mutableStateOf(HostDockSummary()) }
    var healthRefreshToken by remember { mutableIntStateOf(0) }
    var nowMillis by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var nowElapsedMs by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    var lastInteractionMs by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    var manualBright by remember { mutableStateOf(false) }
    var ambientLux by remember { mutableStateOf<Float?>(null) }
    var currentMode by remember { mutableStateOf(DockDisplayMode.AWAKE) }
    var shiftStep by remember { mutableIntStateOf(0) }

    val bumpInteraction = {
        val t = SystemClock.elapsedRealtime()
        lastInteractionMs = t
        nowElapsedMs = t
    }

    DisposableEffect(context) {
        val filter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        val batteryReceiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, intent: Intent) {
                healthRefreshToken++
            }
        }
        runCatching {
            ContextCompat.registerReceiver(context, batteryReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        }

        val sensorManager = runCatching { context.getSystemService(SensorManager::class.java) }.getOrNull()
        val lightSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_LIGHT)
        val proxSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_PROXIMITY)
        var wasNear = false
        val sensorListener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                when (event.sensor.type) {
                    Sensor.TYPE_LIGHT -> {
                        val lux = event.values.firstOrNull()
                        if (lux != null && !lux.isNaN() && lux >= 0f) {
                            ambientLux = lux
                        }
                    }
                    Sensor.TYPE_PROXIMITY -> {
                        val dist = event.values.firstOrNull() ?: return
                        val maxRange = event.sensor.maximumRange
                        val near = isProximityNear(dist, maxRange)
                        if (near && !wasNear) {
                            bumpInteraction()
                        }
                        wasNear = near
                    }
                }
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        runCatching {
            if (lightSensor != null) {
                sensorManager.registerListener(sensorListener, lightSensor, SensorManager.SENSOR_DELAY_NORMAL)
            }
            if (proxSensor != null) {
                sensorManager.registerListener(sensorListener, proxSensor, SensorManager.SENSOR_DELAY_NORMAL)
            }
        }

        onDispose {
            runCatching { context.unregisterReceiver(batteryReceiver) }
            runCatching { sensorManager?.unregisterListener(sensorListener) }
        }
    }

    LaunchedEffect(healthRefreshToken) {
        health = withContext(Dispatchers.IO) { collectHostDockSummary(context) }
    }

    LaunchedEffect(Unit) {
        var tick = 0
        while (true) {
            nowMillis = System.currentTimeMillis()
            nowElapsedMs = SystemClock.elapsedRealtime()
            if (tick % 3 == 0) {
                health = withContext(Dispatchers.IO) { collectHostDockSummary(context) }
            }
            if (tick % 12 == 0) {
                shiftStep = (shiftStep + 1) % SHIFT_OFFSETS.size
            }
            tick++
            delay(5_000L)
        }
    }

    val dockAlert = remember(standbyState.active, standbyState.presenceIssue, health) {
        evaluateDockAlert(standbyState.active, standbyState.presenceIssue, health)
    }
    val resolvedMode = resolveDockDisplayMode(
        nowMs = nowElapsedMs,
        lastInteractionMs = lastInteractionMs,
        manualBright = manualBright,
        ambientLux = ambientLux,
        currentlyNight = currentMode == DockDisplayMode.NIGHT_CLOCK,
        hasUrgentAlert = dockAlert != null,
    )
    LaunchedEffect(resolvedMode) {
        currentMode = resolvedMode
        onDisplayModeChanged(resolvedMode)
    }

    val zdt = remember(nowMillis) {
        Instant.ofEpochMilli(nowMillis).atZone(ZoneId.systemDefault())
    }
    val clockText = remember(zdt) { zdt.format(CLOCK_FORMATTER) }
    val dateText = remember(zdt) {
        "${zdt.format(DATE_FORMATTER)} · ${HOST_WEEKDAYS[zdt.dayOfWeek.value - 1]}"
    }
    val (offsetX, offsetY) = SHIFT_OFFSETS[shiftStep]
    val activeModelLabel = remember(standbyState.active) {
        HostStandbyRuntime.currentFollowUp().second?.providerLabel
    }
    val healthLine = remember(health) { formatDockHealthLine(health) }

    Surface(
        Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        bumpInteraction()
                    }
                }
                .padding(24.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (resolvedMode == DockDisplayMode.NIGHT_CLOCK) {
                Column(
                    Modifier
                        .widthIn(max = 520.dp)
                        .fillMaxWidth()
                        .offset(x = offsetX.dp, y = offsetY.dp)
                        .alpha(0.62f),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        clockText,
                        style = MaterialTheme.typography.displayLarge.copy(fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        dateText,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    val nightStatus = buildList {
                        add(if (standbyState.active) "Online standby" else "Standby off")
                        health.batteryLevel?.let {
                            add(if (health.charging) "Charging $it%" else "Battery $it%")
                        }
                        if (healthLine.isNotEmpty()) add(healthLine)
                    }.joinToString(" · ")
                    Text(
                        nightStatus,
                        style = RianType.mono,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    Text(
                        "Tap screen or wave hand to wake",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                val dimAlpha = if (resolvedMode == DockDisplayMode.DIM) 0.78f else 1f
                Column(
                    Modifier
                        .widthIn(max = 520.dp)
                        .fillMaxWidth()
                        .offset(x = offsetX.dp, y = offsetY.dp)
                        .alpha(dimAlpha),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        NorvelBrandMark(size = 28.dp, shape = CircleShape)
                        Text(
                            standbyState.deviceName.ifBlank { "Norvel Host Dock" },
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    Text(
                        clockText,
                        style = MaterialTheme.typography.displayLarge.copy(fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        dateText,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    if (dockAlert != null) {
                        NorvelStatusBanner(
                            message = dockAlert.message,
                            isError = dockAlert.isError,
                        )
                    }

                    Surface(
                        Modifier.fillMaxWidth(),
                        shape = ContinuousRoundedRectangle(24.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = RianDefaults.hairlineBorder(alpha = 0.7f),
                    ) {
                        Column(
                            Modifier.fillMaxWidth().padding(18.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    if (standbyState.active && !standbyState.presenceIssue) {
                                        RianStatusDot()
                                    }
                                    Text(
                                        when {
                                            !standbyState.active -> "\"Keep connected while locked\" off"
                                            standbyState.presenceIssue -> "Reconnecting online status"
                                            else -> "Online & on standby"
                                        },
                                        style = MaterialTheme.typography.titleSmall,
                                        color = if (standbyState.active) {
                                            MaterialTheme.colorScheme.onSurface
                                        } else {
                                            MaterialTheme.colorScheme.error
                                        },
                                    )
                                }
                                NorvelStatusPill(
                                    text = when {
                                        health.charging && health.batteryLevel != null -> "Charging ${health.batteryLevel}%"
                                        health.charging -> "Charging"
                                        health.batteryLevel != null -> "Unplugged ${health.batteryLevel}%"
                                        else -> "Unplugged"
                                    },
                                    showDot = health.charging,
                                )
                            }

                            if (healthLine.isNotEmpty()) {
                                Text(
                                    healthLine,
                                    style = RianType.mono,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }

                            Text(
                                if (activeModelLabel == null || activeModelLabel.isBlank()) {
                                    "Cloud chat: No model enabled on host"
                                } else {
                                    "Active model: $activeModelLabel"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    if (standbyState.pushWakeReady) {
                                        "GMS remote wake: Registered"
                                    } else {
                                        "Keep-alive: Screen awake + background standby"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(
                                    when {
                                        manualBright -> "Full brightness"
                                        resolvedMode == DockDisplayMode.DIM -> "Dimmed (burn-in guard)"
                                        else -> "Auto-dim after 30s"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }

                    Spacer(Modifier.height(4.dp))
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
                    ) {
                        OutlinedButton(
                            onClick = {
                                manualBright = !manualBright
                                bumpInteraction()
                            },
                            colors = RianDefaults.outlinedButtonColors(),
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(if (manualBright) "Resume Auto-Dim" else "Keep Screen Bright")
                        }
                        TextButton(
                            onClick = onExitDock,
                            colors = RianDefaults.textButtonColors(),
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text("Exit Dock Mode")
                        }
                    }
                }
            }
        }
    }
}
