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

// Some Android engines expose ISO 639-2 and ISO 3166-1 alpha-3 codes.
internal fun localMandarinVoice(engine: TextToSpeech): Voice? =
    engine.voices.orEmpty().filter { voice ->
        val locale = voice.locale
        (locale.language == "cmn" || (locale.language in setOf("zh", "zho", "chi") &&
            locale.country in setOf("CN", "CHN", "TW", "TWN", "SG", "SGP", ""))) &&
            !voice.isNetworkConnectionRequired &&
            TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in voice.features.orEmpty()
    }.sortedWith(compareByDescending<Voice> { it.locale.country in setOf("CN", "CHN") }.thenByDescending { it.quality }.thenBy { it.name })
        .firstOrNull()
