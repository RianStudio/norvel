package app.rianstudio.norvel.account

import android.content.Context
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.messaging.FirebaseMessaging
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import app.rianstudio.norvel.core.account.AccountApi
import app.rianstudio.norvel.R

internal object HostPushWake {
    private const val TOKEN_FETCH_TIMEOUT_MS = 8_000L

    fun ensureInitialized(context: Context): Boolean {
        val app = context.applicationContext
        if (runCatching { FirebaseApp.getApps(app).isNotEmpty() }.getOrDefault(false)) {
            return true
        }
        val appId = runCatching { app.getString(R.string.norvel_fcm_app_id).trim() }.getOrDefault("")
        val apiKey = runCatching { app.getString(R.string.norvel_fcm_api_key).trim() }.getOrDefault("")
        val projectId = runCatching { app.getString(R.string.norvel_fcm_project_id).trim() }.getOrDefault("")
        val senderId = runCatching { app.getString(R.string.norvel_fcm_sender_id).trim() }.getOrDefault("")
        if (appId.isEmpty() || apiKey.isEmpty() || projectId.isEmpty() || senderId.isEmpty()) {
            return false
        }
        val options = FirebaseOptions.Builder()
            .setApplicationId(appId)
            .setApiKey(apiKey)
            .setProjectId(projectId)
            .setGcmSenderId(senderId)
            .build()
        return runCatching {
            FirebaseApp.initializeApp(app, options) != null || FirebaseApp.getApps(app).isNotEmpty()
        }.getOrDefault(false)
    }

    suspend fun syncToken(context: Context, api: AccountApi): Boolean {
        if (!ensureInitialized(context)) {
            HostStandbyRuntime.updatePushWakeReady(false)
            return false
        }
        val token = fetchToken() ?: run {
            HostStandbyRuntime.updatePushWakeReady(false)
            return false
        }
        val uploaded = withContext(Dispatchers.IO) {
            runCatching {
                api.registerPushToken("fcm", token)
                true
            }.getOrDefault(false)
        }
        HostStandbyRuntime.updatePushWakeReady(uploaded)
        return uploaded
    }

    fun clearTokenBestEffort(api: AccountApi) {
        HostStandbyRuntime.updatePushWakeReady(false)
        runCatching { api.clearPushToken() }
    }

    private suspend fun fetchToken(): String? = withTimeoutOrNull(TOKEN_FETCH_TIMEOUT_MS) {
        suspendCancellableCoroutine { cont ->
            val task = runCatching { FirebaseMessaging.getInstance().token }.getOrNull()
            if (task == null) {
                if (cont.isActive) cont.resume(null)
                return@suspendCancellableCoroutine
            }
            task.addOnCompleteListener { done ->
                if (cont.isActive) {
                    cont.resume(if (done.isSuccessful) done.result?.takeIf { it.isNotBlank() } else null)
                }
            }
        }
    }
}
