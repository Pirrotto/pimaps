package app.pimaps.next

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import java.util.Locale

/**
 * String resources for code without a Context (routing, guidance, voice).
 * Screen texts follow the phone language. Spoken texts and maneuver texts follow the language
 * of the voice in use, which can differ when the phone language has no voice (see Speech).
 * JVM tests install their own lookup that reads the resource files.
 */
// Only the application context is kept (see init): it lives as long as the process.
@SuppressLint("StaticFieldLeak")
internal object Texts {
    fun interface Lookup { fun get(id: Int, args: Array<out Any>): String }

    @Volatile private var screen: Lookup = Lookup { id, _ -> "#$id" }
    @Volatile private var voice: Lookup = screen
    @Volatile private var app: Context? = null

    /** Language of the spoken phrases ("it" or "en"): the one of the resources in use. */
    @Volatile var voiceLanguage = "en"
        private set

    fun install(screen: Lookup, voice: Lookup = screen, voiceLanguage: String = "en") {
        this.screen = screen
        this.voice = voice
        this.voiceLanguage = voiceLanguage
    }

    fun init(context: Context) {
        val c = context.applicationContext
        app = c
        val lookup = lookup(c)
        install(lookup, lookup, c.getString(R.string.phrase_language))
    }

    /** Phrase languages available in the resources. */
    val phraseLanguages = setOf("it", "en")

    /** Speaks [language] from now on ("it" or "en"); screen texts do not change.
     *  PiMaps ships one APK with every language, so no language split can be missing. */
    @SuppressLint("AppBundleLocaleChanges")
    fun speak(language: String) {
        val c = app ?: return
        if (language == voiceLanguage || language !in phraseLanguages) return
        val config = Configuration(c.resources.configuration).apply { setLocale(Locale.forLanguageTag(language)) }
        voice = lookup(c.createConfigurationContext(config))
        voiceLanguage = language
    }

    private fun lookup(c: Context) = Lookup { id, args -> if (args.isEmpty()) c.getString(id) else c.getString(id, *args) }

    fun screen(id: Int, args: Array<out Any>) = screen.get(id, args)
    fun voice(id: Int, args: Array<out Any>) = voice.get(id, args)
}

/** Text shown on screen, in the phone language. */
internal fun res(id: Int, vararg args: Any): String = Texts.screen(id, args)

/** Maneuver and spoken text, in the language of the voice. */
internal fun phrase(id: Int, vararg args: Any): String = Texts.voice(id, args)
