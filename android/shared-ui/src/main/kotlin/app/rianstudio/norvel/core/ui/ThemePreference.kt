package app.rianstudio.norvel.core.ui

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext

internal enum class ThemeMode(val storageValue: String, val label: String) {
    SYSTEM("system", "Follow System"),
    LIGHT("light", "Light"),
    DARK("dark", "Dark");

    fun isDark(systemDark: Boolean): Boolean = when (this) {
        SYSTEM -> systemDark
        LIGHT -> false
        DARK -> true
    }

    companion object {
        fun fromStorage(raw: String?): ThemeMode =
            entries.firstOrNull { it.storageValue == raw } ?: SYSTEM
    }
}

// Non-sensitive appearance preference only; never stores credentials, host URLs, or personal content.
internal object ThemePreferences {
    private const val PREFS_NAME = "norvel_appearance"
    private const val KEY_MODE = "theme_mode"

    fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun read(context: Context): ThemeMode =
        ThemeMode.fromStorage(prefs(context).getString(KEY_MODE, null))

    fun write(context: Context, mode: ThemeMode) {
        prefs(context).edit().putString(KEY_MODE, mode.storageValue).apply()
    }
}

@Composable
internal fun rememberThemeMode(): Pair<ThemeMode, (ThemeMode) -> Unit> {
    val context = LocalContext.current.applicationContext
    val prefs = remember(context) { ThemePreferences.prefs(context) }
    var revision by remember { mutableIntStateOf(0) }
    DisposableEffect(prefs) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == "theme_mode") revision++
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    val mode = remember(revision) { ThemePreferences.read(context) }
    return mode to { next -> ThemePreferences.write(context, next) }
}
