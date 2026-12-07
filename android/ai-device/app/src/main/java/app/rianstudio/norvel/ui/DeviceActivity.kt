package app.rianstudio.norvel.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.rianstudio.designsystem.theme.Product
import com.rianstudio.designsystem.theme.RianTheme
import app.rianstudio.norvel.core.ui.NorvelLocalized
import app.rianstudio.norvel.core.ui.rememberThemeMode
import app.rianstudio.norvel.core.ui.withNorvelLocale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import app.rianstudio.norvel.reminders.ReminderNotifications
import app.rianstudio.norvel.storage.DeviceStore
import app.rianstudio.norvel.storage.StoreFailure
import app.rianstudio.norvel.storage.StoreIssue

class DeviceActivity : ComponentActivity() {
    private val store by lazy { DeviceStore(applicationContext) }
    private val pairing by lazy {
        if (intent.action == ACCOUNT_WORKSPACE) null else DevicePairing(applicationContext, store)
    }
    private var foreground: CoroutineScope? = null
    private var operation: Job? = null
    private var screen by mutableStateOf<Screen>(Screen.Loading)
    private val draft = TextFieldState()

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
                NorvelLocalized {
                    DeviceScreen(screen, draft, ::initialize, ::refresh, ::save, ::manageMemories, ::openBackup) { deviceId ->
                        DeviceChatEntry()
                        pairing?.Controls(deviceId)
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        ReminderNotifications(this).requestRefresh()
        foreground = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        foreground?.launch {
            store.remoteMemoryChanges.collect {
                operation?.join()
                val observedOperation = operation
                if (screen !is Screen.Ready) return@collect
                try {
                    val snapshot = store.read()
                    val ready = screen as? Screen.Ready
                    if (ready != null && snapshot != null && operation === observedOperation) {
                        screen = ready.copy(snapshot = snapshot)
                    }
                } catch (failure: StoreFailure) {
                    if (screen is Screen.Ready && operation === observedOperation) {
                        pairing?.stop()
                        screen = Screen.Error(failure.issue)
                    }
                }
            }
        }
        refresh()
    }

    override fun onStop() {
        foreground?.cancel()
        foreground = null
        operation = null
        draft.clearText()
        screen = Screen.Loading
        super.onStop()
    }

    override fun onTopResumedActivityChanged(isTopResumedActivity: Boolean) {
        super.onTopResumedActivityChanged(isTopResumedActivity)
        if (!isTopResumedActivity) pairing?.stop()
    }

    override fun onPause() {
        pairing?.stop()
        super.onPause()
    }

    private fun refresh() = submit { store.read()?.let { Screen.Ready(it) } ?: Screen.Setup }

    private fun initialize() = submit { Screen.Ready(store.initialize()) }

    private fun manageMemories() {
        startActivity(Intent(this, MemoryActivity::class.java))
    }

    private fun openBackup() {
        startActivity(Intent(this, BackupActivity::class.java)
            .putExtra(BackupActivity.EXTRA_CAN_EXPORT, screen is Screen.Ready))
    }

    private fun save() {
        val ready = screen as? Screen.Ready ?: return
        val text = draft.text.toString()
        submit {
            try {
                val snapshot = store.save(text)
                draft.clearText()
                Screen.Ready(snapshot, saved = true)
            } catch (failure: StoreFailure) {
                if (failure.issue != StoreIssue.INVALID_TEXT) throw failure
                ready.copy(saved = false, invalid = true)
            }
        }
    }

    private fun submit(action: suspend () -> Screen) {
        if (operation?.isActive == true) return
        val scope = foreground ?: return
        screen = Screen.Loading
        operation = scope.launch {
            screen = try {
                action()
            } catch (failure: StoreFailure) {
                pairing?.stop()
                Screen.Error(failure.issue)
            }
        }
    }

    internal companion object {
        const val ACCOUNT_WORKSPACE = "app.rianstudio.norvel.action.ACCOUNT_WORKSPACE"
    }
}
