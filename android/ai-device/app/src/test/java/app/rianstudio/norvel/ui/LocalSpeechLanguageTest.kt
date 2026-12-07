package app.rianstudio.norvel.ui

import android.speech.tts.TextToSpeech
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import app.rianstudio.norvel.core.speech.OfflineVoiceCandidate
import app.rianstudio.norvel.core.speech.detectSpokenLanguage
import app.rianstudio.norvel.core.speech.selectOfflineVoice

class LocalSpeechLanguageTest {
    private val sampleVoices = listOf(
        OfflineVoiceCandidate("en-us-local", Locale.US, quality = 400, isNetworkConnectionRequired = false),
        OfflineVoiceCandidate("en-gb-net", Locale.UK, quality = 500, isNetworkConnectionRequired = true),
        OfflineVoiceCandidate("zh-cn-local", Locale.SIMPLIFIED_CHINESE, quality = 400, isNetworkConnectionRequired = false),
        OfflineVoiceCandidate("ja-jp-local", Locale.JAPAN, quality = 400, isNetworkConnectionRequired = false),
        OfflineVoiceCandidate("ko-kr-local", Locale.KOREA, quality = 400, isNetworkConnectionRequired = false),
        OfflineVoiceCandidate("es-es-local", Locale.forLanguageTag("es-ES"), quality = 400, isNetworkConnectionRequired = false),
        OfflineVoiceCandidate(
            "de-de-missing",
            Locale.GERMANY,
            quality = 500,
            isNetworkConnectionRequired = false,
            features = setOf(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED),
        ),
        OfflineVoiceCandidate("de-de-local", Locale.GERMANY, quality = 300, isNetworkConnectionRequired = false),
        OfflineVoiceCandidate("fr-fr-local", Locale.FRANCE, quality = 400, isNetworkConnectionRequired = false),
    )

    @Test
    fun detectsScriptAndFallsBackForLatinText() {
        assertEquals("en", detectSpokenLanguage("Rest up Saturday morning.", Locale.US).language)
        assertEquals("es", detectSpokenLanguage("Mañana salimos a correr.", Locale.forLanguageTag("es-ES")).language)
        assertEquals("de", detectSpokenLanguage("Guten Morgen aus München.", Locale.GERMANY).language)
        assertEquals("fr", detectSpokenLanguage("Bonjour tout le monde.", Locale.FRANCE).language)
        assertEquals("zh", detectSpokenLanguage("周日上午去公园慢跑 5 公里。").language)
        assertEquals("ja", detectSpokenLanguage("渋谷のカフェでノートを整理しました。").language)
        assertEquals("ko", detectSpokenLanguage("주말에 한강 공원에서 달렸습니다.").language)
    }

    @Test
    fun selectsStrictlyOfflineVoiceMatchingPreferredLocaleWithFallbacks() {
        assertEquals("en-us-local", selectOfflineVoice(sampleVoices, Locale.UK, Locale.US)?.name)
        assertEquals("zh-cn-local", selectOfflineVoice(sampleVoices, Locale.SIMPLIFIED_CHINESE, Locale.US)?.name)
        assertEquals("ja-jp-local", selectOfflineVoice(sampleVoices, Locale.JAPANESE, Locale.US)?.name)
        assertEquals("ko-kr-local", selectOfflineVoice(sampleVoices, Locale.KOREAN, Locale.US)?.name)
        assertEquals("es-es-local", selectOfflineVoice(sampleVoices, Locale.forLanguageTag("es-MX"), Locale.US)?.name)
        assertEquals("de-de-local", selectOfflineVoice(sampleVoices, Locale.GERMAN, Locale.US)?.name)
        assertEquals("fr-fr-local", selectOfflineVoice(sampleVoices, Locale.FRENCH, Locale.US)?.name)

        // Falls back to fallback/English when preferred locale has no offline voice installed.
        assertEquals("en-us-local", selectOfflineVoice(sampleVoices, Locale.forLanguageTag("it-IT"), Locale.US)?.name)

        // Rejects network-only and not-installed voices.
        val networkOrMissingOnly = sampleVoices.filter {
            it.isNetworkConnectionRequired || TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED in it.features
        }
        assertNull(selectOfflineVoice(networkOrMissingOnly, Locale.GERMAN, Locale.US))
    }
}
