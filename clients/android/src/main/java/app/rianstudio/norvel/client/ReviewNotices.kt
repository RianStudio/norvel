package app.rianstudio.norvel.client

import android.Manifest
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.google.gson.JsonParser
import java.io.IOException
import java.security.KeyStore
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import app.rianstudio.norvel.core.account.AccountApi

private const val CHANNEL = "remote_reviews"
private const val PERIODIC = 4711
private const val INITIAL = 4712
internal const val REVIEW_PERIODIC_INTERVAL_MS = 15 * 60_000L
internal const val REVIEW_PERIODIC_FLEX_MS = 5 * 60_000L
internal const val REVIEW_INITIAL_ENABLE_DELAY_MS = 8_000L
internal const val REVIEW_INITIAL_STOP_DELAY_MS = 1_000L
internal const val REVIEW_INITIAL_DEADLINE_WINDOW_MS = 12_000L
internal const val REVIEW_RETRY_BACKOFF_MS = 10_000L
private const val GAP = REVIEW_PERIODIC_INTERVAL_MS
internal const val OPEN_REMOTE_REVIEWS = "app.rianstudio.norvel.client.OPEN_REMOTE_REVIEWS"

private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }

internal class ReviewNotices(context: Context) {
    private val app = context.applicationContext
    val prefs = app.getSharedPreferences("review_listener", Context.MODE_PRIVATE)
    private val jobs = app.getSystemService(JobScheduler::class.java)
    private val notices = app.getSystemService(NotificationManager::class.java)
    val device: String? get() = prefs.getString("device", null)
    val stopping get() = prefs.getBoolean("revoking", false)
    private val origin = app.getString(R.string.account_origin)

    private fun bearer(nonce: String): String {
        val alias = "norvel.review.listener"
        val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val key = keys.getKey(alias, null) as? SecretKey ?: KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_HMAC_SHA256, "AndroidKeyStore"
        ).run {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN).build())
            generateKey()
        }
        return Mac.getInstance("HmacSHA256").run {
            init(key)
            doFinal("review-notice/$origin/$nonce".encodeToByteArray()).hex()
        }
    }

    fun permitted() = notices.areNotificationsEnabled() &&
        notices.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE &&
        (Build.VERSION.SDK_INT < 33 || app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)

    fun enable(api: AccountApi, target: UUID) = synchronized(lock) {
        check(permitted() && device == null && api.serviceOrigin.trimEnd('/') == origin.trimEnd('/'))
        val nonce = UUID.randomUUID().toString()
        val digest = MessageDigest.getInstance("SHA-256").digest(bearer(nonce).encodeToByteArray()).hex()
        notices.createNotificationChannel(NotificationChannel(CHANNEL, "Host Reviews", NotificationManager.IMPORTANCE_DEFAULT)
            .apply { lockscreenVisibility = Notification.VISIBILITY_SECRET })
        // An interrupted registration always starts disabled. Its periodic job can finish revocation.
        check(prefs.edit().putString("nonce", nonce).putString("device", target.toString()).putBoolean("revoking", true).commit())
        try {
            schedulePeriodic()
        } catch (failure: Exception) {
            clear(nonce)
            throw failure
        }
        try {
            api.subscribeToReviews(target, digest)
            check(prefs.edit().putBoolean("revoking", false).commit())
            scheduleInitial(REVIEW_INITIAL_ENABLE_DELAY_MS)
        } catch (failure: Exception) {
            stop()
            throw failure
        }
    }

    private fun builder(id: Int) = JobInfo.Builder(id, ComponentName(app, ReviewNoticeJob::class.java))
        .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPersisted(true)

    private fun schedulePeriodic() {
        check(jobs.schedule(builder(PERIODIC).setPeriodic(REVIEW_PERIODIC_INTERVAL_MS, REVIEW_PERIODIC_FLEX_MS).build()) == JobScheduler.RESULT_SUCCESS)
    }

    private fun scheduleInitial(delayMs: Long) {
        check(jobs.schedule(
            builder(INITIAL)
                .setMinimumLatency(delayMs)
                .setOverrideDeadline(delayMs + REVIEW_INITIAL_DEADLINE_WINDOW_MS)
                .setBackoffCriteria(REVIEW_RETRY_BACKOFF_MS, JobInfo.BACKOFF_POLICY_LINEAR)
                .build(),
        ) == JobScheduler.RESULT_SUCCESS)
    }

    fun stop() = synchronized(lock) {
        check(prefs.edit().putBoolean("revoking", true).commit())
        notices.cancel(PERIODIC)
        schedulePeriodic()
        scheduleInitial(REVIEW_INITIAL_STOP_DELAY_MS)
    }

    private fun clear(nonce: String) = synchronized(lock) {
        if (prefs.getString("nonce", null) == nonce) {
            check(prefs.edit().clear().commit())
            notices.cancel(PERIODIC)
            jobs.cancel(PERIODIC)
            jobs.cancel(INITIAL)
        }
    }

    private fun request(token: String, path: String, revoke: Boolean = false): Pair<Int, String> {
        val url = origin.toHttpUrl().also { require(it.isHttps && it.username.isEmpty() && it.password.isEmpty() &&
            it.encodedPath == "/" && it.query == null && it.fragment == null) }.newBuilder().addPathSegments("v1/account/review-notice$path").build()
        val builder = Request.Builder().url(url).header("Authorization", "Bearer $token")
        if (revoke) builder.delete()
        http.newCall(builder.build()).execute().use { response ->
            val source = response.body.source()
            if (source.request(2049)) throw IOException("Oversized notice response")
            return response.code to source.readUtf8()
        }
    }

    suspend fun checkHost() = polling.withLock { checkCurrentHost() }

    private suspend fun checkCurrentHost() {
        // Registration schedules work before enabling the grant so a process death can be recovered.
        // A worker in this process must see the completed registration or the committed revocation.
        val (nonce, revoke) = synchronized(lock) {
            (prefs.getString("nonce", null) ?: return) to stopping
        }
        val token = bearer(nonce)
        if (revoke) {
            val status = request(token, "/self", revoke = true).first
            if (status in setOf(200, 403)) clear(nonce)
            return
        }
        if (!permitted() || app.getSystemService(KeyguardManager::class.java).isDeviceLocked) {
            notices.cancel(PERIODIC)
            return
        }
        val (code, body) = request(token, "")
        if (code == 403) { clear(nonce); return }
        if (code != 200) { notices.cancel(PERIODIC); return }
        val challenge = UUID.fromString(JsonParser.parseString(body).asJsonObject.get("challenge").asString)
        repeat(16) {
            delay(1_700)
            if (stopping || prefs.getString("nonce", null) != nonce) return
            val (status, reply) = request(token, "/$challenge")
            if (status == 403) { clear(nonce); return }
            if (status == 202) return@repeat
            if (status != 200) { notices.cancel(PERIODIC); return }
            val signal = JsonParser.parseString(reply).asJsonObject.get("signal").asString
            currentCoroutineContext().ensureActive()
            publish(nonce, signal)
            return
        }
        notices.cancel(PERIODIC)
    }

    private fun publish(nonce: String, signal: String) = synchronized(lock) {
        if (stopping || prefs.getString("nonce", null) != nonce) return@synchronized
        if (signal.isEmpty() || !permitted() || app.getSystemService(KeyguardManager::class.java).isDeviceLocked) {
            notices.cancel(PERIODIC)
            return@synchronized
        }
        require(UUID.fromString(signal).toString() == signal)
        val now = System.currentTimeMillis()
        val last = prefs.getLong("last", 0L)
        val recent = prefs.getString("delivered", null)?.split(",").orEmpty()
        if (signal in recent || signal == prefs.getString("signal", null) || (now >= last && now - last < GAP)) return@synchronized
        val pending = PendingIntent.getActivity(app, 0, Intent(app, ClientAccountActivity::class.java)
            .setAction(OPEN_REMOTE_REVIEWS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
            PendingIntent.FLAG_IMMUTABLE)
        check(prefs.edit().putString("delivered", (recent.takeLast(127) + signal).joinToString(",")).remove("signal").putLong("last", now).commit())
        notices.notify(PERIODIC, Notification.Builder(app, CHANNEL).setSmallIcon(android.R.drawable.ic_popup_reminder)
            .setContentTitle("Task Review").setContentText("Open Norvel to check due reviews on your host device.")
            .setVisibility(Notification.VISIBILITY_SECRET).setAutoCancel(true).setContentIntent(pending).build())
    }

    companion object {
        private val lock = Any()
        private val polling = Mutex()
        private val http = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
            // Every background operation is a replay-safe query or an idempotent self-revocation.
            .retryOnConnectionFailure(true).callTimeout(5, TimeUnit.SECONDS).build()
    }
}

class ReviewNoticeJob : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val running = mutableMapOf<Int, Job>()
    override fun onStartJob(params: JobParameters): Boolean {
        running[params.jobId] = scope.launch {
            try {
                withContext(Dispatchers.IO) { ReviewNotices(this@ReviewNoticeJob).checkHost() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                getSystemService(NotificationManager::class.java).cancel(PERIODIC)
            } finally {
                if (isActive) {
                    running.remove(params.jobId)
                    jobFinished(params, false)
                }
            }
        }
        return true
    }
    override fun onStopJob(params: JobParameters): Boolean {
        running.remove(params.jobId)?.cancel()
        return ReviewNotices(this).device != null
    }
    override fun onDestroy() { scope.cancel(); super.onDestroy() }
}
