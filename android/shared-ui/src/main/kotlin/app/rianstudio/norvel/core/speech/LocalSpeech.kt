package app.rianstudio.norvel.core.speech

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import androidx.core.content.ContextCompat
import java.io.IOException
import java.util.Locale

internal fun Context.canStartLocalMedia(): Boolean =
    getSystemService(PowerManager::class.java).isInteractive &&
        !getSystemService(KeyguardManager::class.java).isKeyguardLocked

internal class LocalMediaInterrupted : IOException("Foreground media unavailable")

/** One foreground voice operation. A callback from an earlier operation cannot interrupt its successor. */
internal class VoiceAudioFocus(private val context: Context, private val interrupted: () -> Unit) {
    private val manager = context.getSystemService(AudioManager::class.java)
    val attributes: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANT)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()
    private var request: AudioFocusRequest? = null
    private var unplugged: BroadcastReceiver? = null

    fun acquire(): Boolean {
        release()
        if (!context.canStartLocalMedia()) return false
        lateinit var next: AudioFocusRequest
        next = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(attributes)
            .setWillPauseWhenDucked(true)
            .setOnAudioFocusChangeListener({ change ->
                if (request === next && change < 0) interrupted()
            }, Handler(Looper.getMainLooper()))
            .build()
        if (manager.requestAudioFocus(next) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return false
        request = next
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY && request === next) interrupted()
            }
        }
        ContextCompat.registerReceiver(context, receiver, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
            ContextCompat.RECEIVER_NOT_EXPORTED)
        unplugged = receiver
        return true
    }

    fun release() {
        val previous = request
        request = null
        unplugged?.let(context::unregisterReceiver)
        unplugged = null
        if (previous != null) manager.abandonAudioFocusRequest(previous)
    }
}

internal data class OfflineVoiceCandidate(
    val name: String,
    val locale: Locale,
    val quality: Int,
    val isNetworkConnectionRequired: Boolean,
    val features: Set<String> = emptySet(),
)

internal fun detectSpokenLanguage(text: String, fallback: Locale = Locale.getDefault()): Locale {
    var kanaCount = 0
    var hangulCount = 0
    var hanCount = 0
    var latinCount = 0
    for (ch in text) {
        when (Character.UnicodeScript.of(ch.code)) {
            Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA -> kanaCount++
            Character.UnicodeScript.HANGUL -> hangulCount++
            Character.UnicodeScript.HAN -> hanCount++
            Character.UnicodeScript.LATIN -> latinCount++
            else -> Unit
        }
    }
    return when {
        kanaCount > 0 -> Locale.JAPANESE
        hangulCount > 0 -> Locale.KOREAN
        hanCount > 0 && hanCount >= latinCount / 4 -> Locale.SIMPLIFIED_CHINESE
        else -> {
            val lang = canonicalSpeechLanguage(fallback.language)
            if (lang in setOf("en", "es", "de", "fr", "it", "pt", "nl", "pl", "ru", "tr", "vi", "id")) {
                fallback
            } else {
                Locale.US
            }
        }
    }
}

internal fun canonicalSpeechLanguage(code: String): String = when (code.lowercase(Locale.ROOT)) {
    "en", "eng" -> "en"
    "zh", "cmn", "zho", "chi" -> "zh"
    "ja", "jpn" -> "ja"
    "ko", "kor" -> "ko"
    "es", "spa" -> "es"
    "de", "deu", "ger" -> "de"
    "fr", "fra", "fre" -> "fr"
    else -> code.lowercase(Locale.ROOT)
}

internal fun selectOfflineVoice(
    candidates: Collection<OfflineVoiceCandidate>,
    preferred: Locale,
    fallback: Locale = Locale.getDefault(),
): OfflineVoiceCandidate? {
    val installedOffline = candidates.filter { voice ->
        !voice.isNetworkConnectionRequired &&
            TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in voice.features
    }
    if (installedOffline.isEmpty()) return null

    fun pickForLocale(target: Locale): OfflineVoiceCandidate? {
        val targetLang = canonicalSpeechLanguage(target.language)
        if (targetLang.isBlank()) return null
        val matching = installedOffline.filter {
            canonicalSpeechLanguage(it.locale.language) == targetLang
        }
        if (matching.isEmpty()) return null
        val targetCountry = target.country.uppercase(Locale.ROOT)
        return matching.sortedWith(
            compareByDescending<OfflineVoiceCandidate> {
                targetCountry.isNotEmpty() && it.locale.country.uppercase(Locale.ROOT) == targetCountry
            }.thenByDescending {
                targetLang == "zh" && it.locale.country.uppercase(Locale.ROOT) in setOf("CN", "CHN")
            }.thenByDescending {
                targetLang == "en" && it.locale.country.uppercase(Locale.ROOT) in setOf("US", "USA", "GB", "GBR")
            }.thenByDescending { it.quality }.thenBy { it.name },
        ).first()
    }

    return pickForLocale(preferred)
        ?: pickForLocale(fallback)
        ?: pickForLocale(Locale.US)
        ?: installedOffline.sortedWith(compareByDescending<OfflineVoiceCandidate> { it.quality }.thenBy { it.name }).first()
}

// Language-aware strictly-offline voice selector; never chooses network-required voices.
internal fun localOfflineVoice(
    engine: TextToSpeech,
    preferred: Locale = Locale.getDefault(),
    fallback: Locale = Locale.getDefault(),
): Voice? {
    val voices = engine.voices.orEmpty().toList()
    if (voices.isEmpty()) return null
    val candidates = voices.map { v ->
        OfflineVoiceCandidate(
            name = v.name,
            locale = v.locale,
            quality = v.quality,
            isNetworkConnectionRequired = v.isNetworkConnectionRequired,
            features = v.features.orEmpty(),
        )
    }
    val chosen = selectOfflineVoice(candidates, preferred, fallback) ?: return null
    return voices.firstOrNull { it.name == chosen.name && it.locale == chosen.locale }
        ?: voices.firstOrNull { it.name == chosen.name }
}

// Preserved helper for explicit Mandarin TTS engine diagnostics and regression tests.
internal fun localMandarinVoice(engine: TextToSpeech): Voice? =
    engine.voices.orEmpty().filter { voice ->
        val locale = voice.locale
        (locale.language == "cmn" || (locale.language in setOf("zh", "zho", "chi") &&
            locale.country in setOf("CN", "CHN", "TW", "TWN", "SG", "SGP", ""))) &&
            !voice.isNetworkConnectionRequired &&
            TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in voice.features.orEmpty()
    }.sortedWith(compareByDescending<Voice> { it.locale.country in setOf("CN", "CHN") }.thenByDescending { it.quality }.thenBy { it.name })
        .firstOrNull()
