package app.rianstudio.norvel.ui

import android.Manifest
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import androidx.camera.view.PreviewView
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.Callable
import java.util.concurrent.FutureTask
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class VisionFrameMeasurement {
    @Test fun measurePreviewReadbackAndLocalLuminance() {
        assumeTrue(hasCameraTestFixture())
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val target = instrumentation.targetContext
        val automation = instrumentation.uiAutomation
        val ui = ForegroundControls(automation)
        automation.grantRuntimePermission(target.packageName, Manifest.permission.CAMERA)
        val activity = instrumentation.startActivitySync(
            Intent(target, LocalVisionActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        try {
            ui.visible("Camera is off. Frames stay on this device for preview only.")
            automation.waitForIdle(250, 5_000)
            ui.click("Start Rear Camera")
            ui.visible("Camera preview active (60s limit per session).")
            repeat(10) { index ->
                var readNs = 0L
                val read = FutureTask(Callable {
                    val preview = requireNotNull(findPreview(activity.window.decorView))
                    val start = SystemClock.elapsedRealtimeNanos()
                    requireNotNull(preview.bitmap).also { readNs = SystemClock.elapsedRealtimeNanos() - start }
                })
                instrumentation.runOnMainSync(read)
                val frame = read.get()
                try {
                    val start = SystemClock.elapsedRealtimeNanos()
                    assertTrue(hasLuminanceRange(frame))
                    val analysisNs = SystemClock.elapsedRealtimeNanos() - start
                    instrumentation.sendStatus(2, Bundle().apply {
                        putInt("frame", index)
                        putString("size", "${frame.width}x${frame.height}")
                        putInt("bitmapBytes", frame.allocationByteCount)
                        putInt("rowBytes", frame.width * Int.SIZE_BYTES)
                        putLong("readUs", readNs / 1000)
                        putLong("analysisUs", analysisNs / 1000)
                    })
                } finally {
                    frame.recycle()
                }
                SystemClock.sleep(150)
            }
            ui.click("Stop Camera")
            ui.visible("Camera is off. Frames stay on this device for preview only.")
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }

    private fun findPreview(view: View): PreviewView? {
        if (view is PreviewView) return view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) findPreview(view.getChildAt(i))?.let { return it }
        }
        return null
    }

    private fun hasLuminanceRange(bitmap: Bitmap): Boolean {
        val row = IntArray(bitmap.width)
        var min = 255
        var max = 0
        for (y in 0 until bitmap.height) {
            bitmap.getPixels(row, 0, row.size, 0, y, row.size, 1)
            for (pixel in row) {
                val red = (pixel ushr 16) and 255
                val green = (pixel ushr 8) and 255
                val blue = pixel and 255
                val luma = (77 * red + 150 * green + 29 * blue) ushr 8
                min = minOf(min, luma)
                max = maxOf(max, luma)
            }
        }
        return max > min
    }
}
