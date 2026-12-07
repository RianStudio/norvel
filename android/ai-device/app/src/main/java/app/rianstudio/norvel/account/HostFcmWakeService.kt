package app.rianstudio.norvel.account

import android.content.Intent
import android.os.UserManager
import androidx.core.content.ContextCompat
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class HostFcmWakeService : FirebaseMessagingService() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onNewToken(token: String) {
        if (token.isBlank()) return
        val session = HostStandbyRuntime.attachedSession() ?: return
        serviceScope.launch {
            val ok = runCatching {
                session.api.registerPushToken("fcm", token)
                true
            }.getOrDefault(false)
            if (ok) HostStandbyRuntime.updatePushWakeReady(true)
        }
    }

    override fun onMessageReceived(message: RemoteMessage) {
        if (message.data["type"] != WAKE_TYPE) return
        val app = applicationContext
        if (!HostStandbyPreference.isEnabled(app)) return
        val userManager = app.getSystemService(UserManager::class.java) ?: return
        if (!userManager.isUserUnlocked) return
        runCatching {
            ContextCompat.startForegroundService(
                app,
                Intent(app, HostStandbyService::class.java).setAction(HostStandbyService.ACTION_REMOTE_WAKE),
            )
        }
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    private companion object {
        const val WAKE_TYPE = "norvel_wake"
    }
}
