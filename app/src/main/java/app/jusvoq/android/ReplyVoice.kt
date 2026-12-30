package app.jusvoq.android

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.Locale

/** [factor] multiplies the speed set on the phone, so people who need very fast or slow speech keep it. */
internal enum class ReplySpeed(val saved: String, val factor: Float) {
    Slow("slow", 0.8f), Normal("normal", 1f), Fast("fast", 1.25f), Faster("faster", 1.5f);

    companion object {
        fun from(value: String?) = entries.find { it.saved == value } ?: Normal
    }
}

/** How the phone reads replies in one app language. A blank [name] is the automatic choice. */
internal data class ReplyVoice(val name: String = "", val speed: ReplySpeed = ReplySpeed.Normal) {
    fun save(english: Boolean, put: (key: String, value: String) -> Unit) {
        put(key("replyVoice", english), name)
        put(key("replySpeed", english), speed.saved)
    }

    companion object {
        private fun key(what: String, english: Boolean) = "$what.${if (english) "en" else "ar"}"

        fun saved(english: Boolean, get: (key: String) -> String?) =
            ReplyVoice(get(key("replyVoice", english)).orEmpty(), ReplySpeed.from(get(key("replySpeed", english))))
    }
}

/** One voice of the phone's speech engine. An [online] voice sends the text it reads to the engine's server. */
internal data class PhoneVoice(
    val name: String,
    val locale: Locale,
    val quality: Int,
    val latency: Int,
    val online: Boolean = false,
    val installed: Boolean = true,
) {
    // Some engines use three-letter codes.
    fun speaks(english: Boolean) = locale.language.lowercase(Locale.ROOT) in if (english) EN else AR
    fun home(english: Boolean) = locale.country.uppercase(Locale.ROOT) in if (english) US else SA

    /** Blank for codes that are not a real country. */
    fun country(english: Boolean): String =
        if (locale.country in Locale.getISOCountries()) locale.getDisplayCountry(Locale.forLanguageTag(if (english) "en" else "ar")) else ""

    private companion object {
        val EN = setOf("en", "eng")
        val AR = setOf("ar", "ara")
        val US = setOf("US", "USA")
        val SA = setOf("SA", "SAU")
    }
}

/** Which voice reads the replies. */
internal object ReplyVoices {
    /** The voices the user can choose from, best first. The numbers shown in Settings follow this order. */
    fun choices(all: List<PhoneVoice>, english: Boolean) = all.filter { it.installed && it.speaks(english) }
        .distinctBy { it.name }
        .sortedWith(compareBy({ !it.home(english) }, { it.online }, { -it.quality }, { it.latency }, { it.name }))

    /** Never an online voice. [current] is the engine's own default, which stays when nothing is better. */
    fun automatic(all: List<PhoneVoice>, current: String?, english: Boolean): PhoneVoice? {
        val offline = choices(all, english).filterNot { it.online }
        val best = offline.firstOrNull() ?: return null
        return offline.find { it.name == current && it.home(english) == best.home(english) && it.quality >= best.quality } ?: best
    }

    /** The saved voice while the phone still has it, else the automatic one. */
    fun pick(all: List<PhoneVoice>, current: String?, english: Boolean, saved: String) =
        choices(all, english).find { it.name == saved } ?: automatic(all, current, english)

    /**
     * An engine that has only just started can report no voices, or only some, for its first moments (seen on Android 11).
     * A choice made while this is false is not final.
     */
    fun offers(all: List<PhoneVoice>, english: Boolean, saved: String) =
        choices(all, english).any { saved.isBlank() || it.name == saved }

    /** How long one reply may take before it counts as stuck, at a [rate] where 1 is normal. */
    fun limit(rate: Float) = (120_000 / rate.coerceIn(0.2f, 1f)).toLong()
}

private fun Voice.plain() = PhoneVoice(name, locale, quality, latency, isNetworkConnectionRequired,
    TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in features.orEmpty())

/** Some engines fail here instead of returning nothing. */
private fun TextToSpeech.installedVoices(): List<Voice> = runCatching { voices }.getOrNull().orEmpty().filterNotNull()

internal fun replyLanguage(english: Boolean): Locale = Locale.forLanguageTag(if (english) "en-US" else "ar-SA")

/** The phone's own speed times the chosen one. The engine speaks at this rate, so its sound and positions already have it. */
internal fun TextToSpeech.setSpeed(context: Context, speed: ReplySpeed): Float {
    val phone = runCatching { Settings.Secure.getInt(context.contentResolver, Settings.Secure.TTS_DEFAULT_RATE, 100) }.getOrDefault(100)
    return (phone.coerceAtLeast(1) / 100f * speed.factor).also { setSpeechRate(it) }
}

/**
 * Sets the language and voice for replies. Returns what to tell the user when they cannot be read, else null.
 * Without an offline voice the phone's own choice for the language stays, as in every app that reads aloud.
 */
internal fun TextToSpeech.setReplyVoice(english: Boolean, saved: String): Said? {
    val supported = setLanguage(replyLanguage(english)) >= 0
    val current = runCatching { voice }.getOrNull()
    val installed = installedVoices()
    val plain = installed.map { it.plain() }
    val pick = ReplyVoices.pick(plain, current?.name, english, saved)
    if (pick != null) {
        if (supported && pick.name == current?.name) return null
        if (setVoice(installed.first { it.name == pick.name }) == TextToSpeech.SUCCESS) return null
    }
    return if (supported) null else NO_VOICE
}

/** Whether [saved], or any voice for the language when it is blank, is there to choose. */
internal fun TextToSpeech.offers(english: Boolean, saved: String) =
    ReplyVoices.offers(installedVoices().map { it.plain() }, english, saved)

internal val NO_VOICE = Said("Voice output unavailable. Showing captions.", "الصوت غير متاح. الرد يظهر كنص.")

/** The phone's speech engine while Settings is open: its voices, and a short sample of one. Use it on the main thread. */
internal class VoiceSampler(private val context: Context, private val english: Boolean) {
    private val main = Handler(Looper.getMainLooper())
    private var engine: TextToSpeech? = null
    private var installed = emptyList<Voice>()

    /** Null until the engine has answered once. */
    var voices by mutableStateOf<List<PhoneVoice>?>(null)
        private set
    /** The engine's own default voice for this language. */
    var default by mutableStateOf<String?>(null)
        private set

    fun open() {
        close()
        var mine: TextToSpeech? = null
        mine = runCatching {
            TextToSpeech(context.applicationContext) { result ->
                main.post {
                    val ready = mine
                    if (ready == null || ready !== engine) return@post
                    if (result == TextToSpeech.SUCCESS) {
                        list(ready, LATE_TRIES)
                    } else voices = emptyList()
                }
            }
        }.getOrNull()
        engine = mine
        if (mine == null) voices = emptyList()
    }

    /** Asks again for a while when the engine has no voice for the language yet, before Settings says that there are none. */
    private fun list(ready: TextToSpeech, tries: Int) {
        if (ready !== engine) return
        ready.setLanguage(replyLanguage(english))
        default = runCatching { ready.voice }.getOrNull()?.name
        installed = ready.installedVoices()
        if (ReplyVoices.choices(installed.map { it.plain() }, english).isEmpty() && tries > 0) main.postDelayed({ list(ready, tries - 1) }, LATE_MS)
        else voices = installed.map { it.plain() }
    }

    /** Never during a session, where it could cover a reply. */
    fun play(name: String, speed: ReplySpeed) {
        val engine = engine ?: return
        val voice = installed.find { it.name == name } ?: return
        if (Call.active || engine.setVoice(voice) != TextToSpeech.SUCCESS) return
        engine.setSpeed(context, speed)
        engine.speak(if (english) "Hello. This is how I will read your replies." else "أهلًا. بهذا الصوت أقرأ لك الردود.",
            TextToSpeech.QUEUE_FLUSH, null, "sample")
    }

    fun stop() { engine?.stop() }

    fun close() {
        engine?.stop()
        engine?.shutdown()
        engine = null
        installed = emptyList()
    }

    private companion object {
        const val LATE_MS = 500L
        const val LATE_TRIES = 6
    }
}
