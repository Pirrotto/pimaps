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
                val italian = tts.voices.orEmpty().filter {
                    it.locale.language == "it" && !it.isNetworkConnectionRequired &&
                        KEY_FEATURE_NOT_INSTALLED !in it.features.orEmpty()
                }.maxByOrNull { if (it.locale == Locale.ITALY) 1 else 0 }
                if (italian != null && tts.setVoice(italian) == TextToSpeech.SUCCESS) {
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
