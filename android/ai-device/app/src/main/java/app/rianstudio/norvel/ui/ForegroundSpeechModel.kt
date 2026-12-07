package app.rianstudio.norvel.ui

import android.app.ActivityManager
import android.content.Context
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext

/** One serial worker owns the recognizer, expiry timer and each use of the native model. */
internal class ForegroundSpeechModel(private val context: Context) : AutoCloseable {
    private val worker = ScheduledThreadPoolExecutor(1).apply { removeOnCancelPolicy = true }
    private val dispatcher = worker.asCoroutineDispatcher()
    private val memory = context.getSystemService(ActivityManager::class.java)
    private var recognizer: OnlineRecognizer? = null
    private var expiry: ScheduledFuture<*>? = null

    suspend fun <T> withModel(use: (OnlineRecognizer) -> T): T = withContext(dispatcher) {
        expiry?.cancel(false)
        var completed = false
        try {
            val current = recognizer ?: MandarinModel.createRecognizer(context).also { recognizer = it }
            use(current).also { completed = true }
        } finally {
            if (completed && canRetain()) {
                expiry = worker.schedule(::release, 12, TimeUnit.SECONDS)
            } else {
                release()
            }
        }
    }

    private fun canRetain(): Boolean {
        if (memory.isLowRamDevice) return false
        val info = ActivityManager.MemoryInfo().also(memory::getMemoryInfo)
        return !info.lowMemory && info.availMem - info.threshold >= 128L * 1024 * 1024
    }

    // The caller stops its recorder before queuing a release.
    fun clear() { worker.execute(::release) }

    private fun release() {
        expiry?.cancel(false)
        expiry = null
        recognizer?.release()
        recognizer = null
    }

    override fun close() {
        worker.execute {
            release()
            dispatcher.close()
        }
    }
}
