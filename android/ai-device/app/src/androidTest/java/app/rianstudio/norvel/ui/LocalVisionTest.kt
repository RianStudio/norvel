package app.rianstudio.norvel.ui

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.hardware.camera2.CameraManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.WindowManager
import androidx.camera.camera2.interop.cameraId
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.CameraSelector
import androidx.camera.lifecycle.ProcessCameraProvider
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test

// On hardware the operator must first point the rear lens at a synthetic test chart.
internal fun hasCameraTestFixture(): Boolean {
    val required = if (Build.HARDWARE == "ranchu") "syntheticCamera" else "physicalCameraChart"
    return InstrumentationRegistry.getArguments().getString(required) == "true"
}

class LocalVisionTest {
    @androidx.annotation.OptIn(ExperimentalCamera2Interop::class)
    @Test fun cameraNeedsAnExplicitStartAfterStopTimeoutAndBackground() {
        assumeTrue(hasCameraTestFixture())
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val target = instrumentation.targetContext
        val automation = instrumentation.uiAutomation
        val ui = ForegroundControls(automation)
        val intent = Intent(target, LocalVisionActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val activity = instrumentation.startActivitySync(intent)
        val idle = "Camera is off. Frames stay on this device for preview only."
        val active = "Camera preview active (60s limit per session)."
        val manager = target.getSystemService(CameraManager::class.java)
        val cameras = ProcessCameraProvider.getInstance(target).get(10, TimeUnit.SECONDS)
        val backCamera = cameras.getCameraInfo(CameraSelector.DEFAULT_BACK_CAMERA).cameraId
        val available = AtomicReference<Boolean?>(null)
        val callback = object : CameraManager.AvailabilityCallback() {
            override fun onCameraAvailable(cameraId: String) {
                if (cameraId == backCamera) available.set(true)
            }
            override fun onCameraUnavailable(cameraId: String) {
                if (cameraId == backCamera) available.set(false)
            }
        }
        fun expectAvailability(expected: Boolean) {
            val deadline = SystemClock.elapsedRealtime() + 5_000
            while (available.get() != expected && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(50)
            assertEquals(expected, available.get())
        }
        manager.registerAvailabilityCallback(callback, Handler(Looper.getMainLooper()))
        try {
            instrumentation.runOnMainSync {
                activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
            ui.visible(idle)
            expectAvailability(true)
            automation.grantRuntimePermission(target.packageName, Manifest.permission.CAMERA)
            ui.visible(idle)
            expectAvailability(true)
            ui.click("Start Rear Camera")
            ui.visible(active)
            expectAvailability(false)
            ui.click("Stop Camera")
            ui.visible(idle)
            expectAvailability(true)
            ui.click("Start Rear Camera")
            ui.visible(active)
            expectAvailability(false)
            ui.visible("Preview timed out. Camera stopped.", timeoutMs = 70_000)
            expectAvailability(true)
            ui.click("Start Rear Camera")
            ui.visible(active)
            expectAvailability(false)
            automation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
            instrumentation.waitForIdleSync()
            target.startActivity(intent)
            ui.visible(idle)
            expectAvailability(true)
        } finally {
            manager.unregisterAvailabilityCallback(callback)
            instrumentation.runOnMainSync { activity.finish() }
        }
    }
}
