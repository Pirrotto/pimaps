package app.pimaps.next

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.TextToSpeech
import android.speech.tts.TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED
import androidx.compose.runtime.*
import java.util.Locale

internal class Speech(context: Context) {
    companion object {
        /** Voice chosen by the last engine that started, for the settings. */
        var inUse by mutableStateOf<String?>(null)
            private set

        /** Order of preference: the phrase language offline, then online; then the phone language
         *  if PiMaps has its phrases; then English. Returns the voice and its phrase language. */
        internal fun <V> choose(voices: List<V>, language: (V) -> String, online: (V) -> Boolean,
            phraseLanguage: String, phoneLanguage: String, available: Set<String>, rank: (V) -> Int = { 0 }): Pair<V,String>? {
            val order = listOf(phraseLanguage, phoneLanguage.takeIf { it in available }, "en").filterNotNull().distinct()
            for (lang in order) for (network in listOf(false,true)) {
                voices.filter { language(it) == lang && online(it) == network }.maxByOrNull(rank)?.let { return it to lang }
            }
            return null
        }
    }
    private var engine: TextToSpeech? = null
    private val audio = context.applicationContext.getSystemService(AudioManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        .setAudioAttributes(attributes)
        .setOnAudioFocusChangeListener({ change -> if (change < 0) stop() },main).build()
    private var sequence = 0L
    private var active: String? = null
    private val expiry = Runnable { stop() }
    private fun relinquish() {
        main.removeCallbacks(expiry)
        if (active != null) audio.abandonAudioFocusRequest(focus)
        active = null
    }
    private val listener = object : UtteranceProgressListener() {
        override fun onStart(id: String?) { Diagnostics.event(EventLog.Event.VOICE_START) }
        override fun onDone(id: String?) { Diagnostics.event(EventLog.Event.VOICE_DONE); main.post { if (id == active) relinquish() } }
        @Deprecated("Legacy TTS callback")
        override fun onError(id: String?) { Diagnostics.event(EventLog.Event.VOICE_FAILED); main.post { if (id == active) relinquish() } }
        override fun onStop(id: String?, interrupted: Boolean) { main.post { if (id == active) relinquish() } }
    }
    private var pending: String? = null
    var available by mutableStateOf<Boolean?>(null)
        private set
    init {
        engine = TextToSpeech(context.applicationContext) { result ->
            val tts = engine ?: return@TextToSpeech
            if (result == TextToSpeech.SUCCESS) {
                val installed = runCatching { tts.voices.orEmpty() }.getOrDefault(emptySet())
                    .filter { KEY_FEATURE_NOT_INSTALLED !in it.features.orEmpty() }
                val phone = Locale.getDefault()
                val choice = choose(installed,{ it.locale.language },{ it.isNetworkConnectionRequired },
                    Texts.voiceLanguage,phone.language,Texts.phraseLanguages) { v ->
                    (if (v.locale.country == phone.country) 1000 else 0) + v.quality
                }
                if (choice != null && tts.setVoice(choice.first) == TextToSpeech.SUCCESS) {
                    val (voice,language) = choice
                    Texts.speak(language)
                    inUse = res(if (voice.isNetworkConnectionRequired) R.string.voice_online else R.string.voice_offline,
                        voice.locale.getDisplayName(phone).replaceFirstChar { it.titlecase(phone) })
                    tts.setAudioAttributes(attributes)
                    tts.setOnUtteranceProgressListener(listener)
                    available = true
                    pending?.let { say(it) }
                    pending = null
                    return@TextToSpeech
                }
            }
            fail()
        }
    }
    private fun fail() {
        available = false
        if (inUse == null) inUse = res(R.string.voice_none)
        Diagnostics.event(EventLog.Event.VOICE_FAILED)
    }
    fun say(text: String) {
        if (available == null) {
            pending = text
            main.removeCallbacks(expiry)
            main.postDelayed(expiry,3000)
        }
        else if (available == true) {
            if (audio.mode == AudioManager.MODE_IN_CALL || audio.mode == AudioManager.MODE_IN_COMMUNICATION) return
            if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return
            active = "turn-${++sequence}"
            main.removeCallbacks(expiry)
            main.postDelayed(expiry,15000)
            if (engine?.speak(text,TextToSpeech.QUEUE_FLUSH,null,active) == TextToSpeech.ERROR) {
                relinquish()
                fail()
            }
        }
    }
    fun stop() { pending = null; engine?.stop(); relinquish() }
    fun release() { stop(); engine?.shutdown(); engine = null }
}
