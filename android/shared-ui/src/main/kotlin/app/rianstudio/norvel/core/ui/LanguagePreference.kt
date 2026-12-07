package app.rianstudio.norvel.core.ui

import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import android.content.res.Resources
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import app.rianstudio.norvel.design.R as DesignR
import java.util.Locale

internal enum class AppLanguage(
    val storageValue: String,
    val tag: String,
    val nativeLabel: String,
) {
    SYSTEM("system", "", "Follow System"),
    EN("en", "en", "English"),
    ZH_CN("zh-CN", "zh-CN", "简体中文"),
    JA("ja", "ja", "日本語"),
    KO("ko", "ko", "한국어"),
    ES("es", "es", "Español"),
    DE("de", "de", "Deutsch"),
    FR("fr", "fr", "Français");

    companion object {
        fun fromStorage(raw: String?): AppLanguage =
            entries.firstOrNull { it.storageValue == raw } ?: SYSTEM
    }
}

internal fun AppLanguage.displayLabel(resources: Resources): String =
    if (this == AppLanguage.SYSTEM) resources.getString(DesignR.string.norvel_lang_follow_system) else nativeLabel

// Non-sensitive appearance preference stored alongside theme mode in norvel_appearance.
internal object LanguagePreferences {
    private const val KEY_LANGUAGE = "app_language"

    fun read(context: Context): AppLanguage =
        AppLanguage.fromStorage(ThemePreferences.prefs(context).getString(KEY_LANGUAGE, null))

    fun write(context: Context, language: AppLanguage) {
        ThemePreferences.prefs(context).edit().putString(KEY_LANGUAGE, language.storageValue).apply()
    }
}

@Composable
internal fun rememberAppLanguage(): Pair<AppLanguage, (AppLanguage) -> Unit> {
    val context = LocalContext.current.applicationContext
    val prefs = remember(context) { ThemePreferences.prefs(context) }
    var revision by remember { mutableIntStateOf(0) }
    DisposableEffect(prefs) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == "app_language") revision++
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    val language = remember(revision) { LanguagePreferences.read(context) }
    return language to { next -> LanguagePreferences.write(context, next) }
}

internal val LocalNorvelResources = compositionLocalOf<Resources?> { null }
internal val LocalNorvelLanguage = compositionLocalOf { AppLanguage.SYSTEM }

@Composable
internal fun NorvelLocalized(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val baseResources = LocalResources.current
    val baseConfig = LocalConfiguration.current
    val (language, _) = rememberAppLanguage()
    val resources = remember(context, baseResources, baseConfig, language) {
        if (language == AppLanguage.SYSTEM) {
            baseResources
        } else {
            val config = Configuration(baseConfig)
            config.setLocale(Locale.forLanguageTag(language.tag))
            context.createConfigurationContext(config).resources
        }
    }
    CompositionLocalProvider(
        LocalNorvelResources provides resources,
        LocalNorvelLanguage provides language,
    ) {
        content()
    }
}

@Composable
@ReadOnlyComposable
internal fun norvelResources(): Resources =
    LocalNorvelResources.current ?: LocalResources.current

@Composable
@ReadOnlyComposable
internal fun norvelString(@StringRes id: Int, vararg formatArgs: Any): String {
    val resources = norvelResources()
    return if (formatArgs.isEmpty()) {
        resources.getString(id)
    } else {
        resources.getString(id, *formatArgs)
    }
}

internal fun Context.withNorvelLocale(): Context {
    val language = runCatching { LanguagePreferences.read(this) }.getOrDefault(AppLanguage.SYSTEM)
    if (language == AppLanguage.SYSTEM) return this
    val config = Configuration(resources.configuration)
    config.setLocale(Locale.forLanguageTag(language.tag))
    return createConfigurationContext(config)
}
