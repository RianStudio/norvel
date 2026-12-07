package app.rianstudio.norvel.ui

import android.content.Context

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.rianstudio.designsystem.theme.Product
import com.rianstudio.designsystem.theme.RianDefaults
import com.rianstudio.designsystem.theme.RianMargin
import com.rianstudio.designsystem.theme.RianTheme
import app.rianstudio.norvel.R
import app.rianstudio.norvel.core.speech.canStartLocalMedia
import app.rianstudio.norvel.core.ui.NorvelStatusBanner
import app.rianstudio.norvel.core.ui.NorvelStatusPill
import app.rianstudio.norvel.core.ui.NorvelTopBar
import app.rianstudio.norvel.core.ui.rememberThemeMode
import app.rianstudio.norvel.core.ui.withNorvelLocale

class LocalVisionActivity : ComponentActivity() {
    private val main = Handler(Looper.getMainLooper())
    private var surface by mutableStateOf<PreviewView?>(null)
    private var status by mutableIntStateOf(R.string.vision_idle)
    private var useFrontCamera by mutableStateOf(false)
    private var provider: ProcessCameraProvider? = null
    private var cameraInfo: CameraInfo? = null
    private var preview: Preview? = null
    private val timeout = Runnable { stop(R.string.vision_timeout) }
    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        status = if (granted) R.string.vision_idle else R.string.vision_permission
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(newBase.withNorvelLocale())
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        enableEdgeToEdge()
        setContent {
            val (themeMode, _) = rememberThemeMode()
            RianTheme(product = Product.Norvel, darkTheme = themeMode.isDark(isSystemInDarkTheme())) {
                VisionScreen(
                    current = surface,
                    status = status,
                    useFrontCamera = useFrontCamera,
                    onBack = ::finish,
                    onSwitchCamera = ::switchCamera,
                    onToggleCamera = { if (surface == null) start() else stop() },
                )
            }
        }
    }

    private fun switchCamera() {
        val wasRunning = surface != null
        if (wasRunning) stop()
        useFrontCamera = !useFrontCamera
        if (wasRunning) start()
    }

    private fun start() {
        if (!hasWindowFocus() || !canStartLocalMedia() || surface != null) return
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            permission.launch(Manifest.permission.CAMERA)
            return
        }
        val selector = if (useFrontCamera) {
            CameraSelector.DEFAULT_FRONT_CAMERA
        } else {
            CameraSelector.DEFAULT_BACK_CAMERA
        }
        val view = PreviewView(this).apply { implementationMode = PreviewView.ImplementationMode.COMPATIBLE }
        surface = view
        status = R.string.vision_opening
        main.postDelayed(timeout, 60_000)
        try {
            val ready = ProcessCameraProvider.getInstance(this)
            ready.addListener({
                if (surface !== view) return@addListener
                if (!hasWindowFocus() || !canStartLocalMedia()) {
                    stop()
                    return@addListener
                }
                try {
                    val cameras = ready.get()
                    val useCase = Preview.Builder().build()
                    provider = cameras
                    preview = useCase
                    useCase.setSurfaceProvider(view.surfaceProvider)
                    val camera = cameras.bindToLifecycle(this, selector, useCase)
                    cameraInfo = camera.cameraInfo
                    camera.cameraInfo.cameraState.observe(this) { state ->
                        if (surface === view && state.error != null) stop(R.string.vision_error)
                    }
                    view.previewStreamState.observe(this) { state ->
                        if (surface === view) {
                            status = if (state == PreviewView.StreamState.STREAMING) {
                                R.string.vision_active
                            } else {
                                R.string.vision_opening
                            }
                        }
                    }
                } catch (_: Exception) {
                    stop(R.string.vision_error)
                }
            }, ContextCompat.getMainExecutor(this))
        } catch (_: RuntimeException) {
            stop(R.string.vision_error)
        }
    }

    private fun stop(message: Int = R.string.vision_idle) {
        val previous = surface ?: return
        surface = null
        main.removeCallbacks(timeout)
        cameraInfo?.cameraState?.removeObservers(this)
        cameraInfo = null
        previous.previewStreamState.removeObservers(this)
        preview?.let { provider?.unbind(it) }
        provider = null
        preview = null
        status = message
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) stop()
    }

    override fun onPause() {
        stop()
        super.onPause()
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun VisionScreen(
    current: PreviewView?,
    status: Int,
    useFrontCamera: Boolean,
    onBack: () -> Unit,
    onSwitchCamera: () -> Unit,
    onToggleCamera: () -> Unit,
) {
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
        topBar = {
            NorvelTopBar(
                title = "Video Chat",
                onBack = onBack,
                scrollBehavior = scrollBehavior,
            )
        },
    ) { insets ->
        Column(
            Modifier.fillMaxSize().padding(insets).padding(horizontal = RianMargin, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            NorvelStatusPill(
                text = if (current != null) "Capturing locally (${if (useFrontCamera) "Front" else "Rear"})"
                else "Waiting to start camera",
                showDot = current != null,
            )
            NorvelStatusBanner(stringResource(status), isError = status == R.string.vision_error || status == R.string.vision_permission)
            Surface(
                Modifier.fillMaxWidth().weight(1f),
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
            ) {
                if (current != null) {
                    key(current) {
                        AndroidView(
                            factory = { current },
                            modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(24.dp)),
                        )
                    }
                } else {
                    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                        Text(
                            "Camera is off by default. Tap below to preview locally in a secure window; capture stops immediately when leaving or backgrounding.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = onSwitchCamera,
                    colors = RianDefaults.outlinedButtonColors(),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(if (useFrontCamera) "Switch to Rear" else "Switch to Front")
                }
                Button(
                    onClick = onToggleCamera,
                    shapes = ButtonDefaults.shapes(),
                    modifier = Modifier.heightIn(min = 52.dp),
                ) {
                    val startLabel = if (useFrontCamera) "Start Front Camera" else stringResource(R.string.vision_start)
                    Text(if (current == null) startLabel else stringResource(R.string.vision_stop))
                }
                Button(
                    onClick = onBack,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    ),
                    shapes = ButtonDefaults.shapes(),
                    modifier = Modifier.heightIn(min = 52.dp),
                ) {
                    Text(stringResource(R.string.chat_back))
                }
            }
        }
    }
}
