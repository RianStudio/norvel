package app.rianstudio.norvel.account

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.UserManager
import androidx.core.content.ContextCompat

class HostStandbyBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action !in SUPPORTED_ACTIONS) return
        val app = context.applicationContext
        if (!HostStandbyPreference.isEnabled(app)) return
        val userManager = app.getSystemService(UserManager::class.java) ?: return
        if (!userManager.isUserUnlocked) return
        runCatching {
            ContextCompat.startForegroundService(app, Intent(app, HostStandbyService::class.java))
        }
    }

    private companion object {
        val SUPPORTED_ACTIONS = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_USER_UNLOCKED,
        )
    }
}
