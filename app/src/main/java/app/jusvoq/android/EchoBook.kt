package app.jusvoq.android

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Where a reply is heard. [name]: a fingerprint of the kinds and names of the outputs. [ids]: Android's numbers for them, new after each
 * connection. [named]: false when one of them has no name of its own, so the next session could not tell it from another.
 */
internal data class SoundPlace(val name: String, val volume: Int, val ids: Set<Int> = emptySet(), val named: Boolean = true) {
    companion object {
        /** [outputs]: the kind and the product name of each. A name can be a person's, so only its fingerprint leaves this function. */
        fun of(outputs: List<Triple<Int, String, Int>>, volume: Int) =
            SoundPlace(WayProof.mark(outputs.map { (type, product, _) -> "$type|$product" }.sorted().joinToString("\n")), volume, outputs.map { it.third }.toSet(), outputs.isNotEmpty() && outputs.none { it.second.isBlank() })
    }
}

/**
 * How loud our own voice came back into the microphone, for a few places. Two numbers each, never a sound or a word. Without it a
 * session has to read one reply first. An update of the phone can change the echo canceller, so [build] must be the same.
 */
internal class EchoBook(private val store: WayStore, private val build: String, private val background: (() -> Unit) -> Unit = { it() },
    private val now: () -> Long = System::currentTimeMillis) {
    private class Entry(val place: String, val volume: Int, val share: Double, val loudest: Double, val at: Long)

    private val entries = ArrayList<Entry>()
    private var loaded = false

    /**
     * What an earlier session learned, or null. A louder step counts too, because the echo there was not less. A quieter one never does:
     * by how much a step is louder depends on the phone, and an echo canceller does not follow the volume evenly.
     */
    @Synchronized
    fun find(place: SoundPlace): ReplyEar.Echo? {
        if (!place.named) return null
        load()
        return entries.filter { it.place == place.name && it.volume >= place.volume && now() - it.at in 0..AGE_MS }.minByOrNull { it.volume }
            ?.let { ReplyEar.Echo(it.share, it.loudest).remembered() }
    }

    /** The room changes from day to day, so a smaller echo is believed only step by step. */
    @Synchronized
    fun learned(place: SoundPlace, echo: ReplyEar.Echo) {
        if (!place.named || !valid(echo.share, echo.loudest)) return
        load()
        val old = entries.find { it.place == place.name && it.volume == place.volume }
        entries.remove(old)
        entries += Entry(place.name, place.volume, maxOf(echo.share, (old?.share ?: 0.0) / 2), maxOf(echo.loudest, (old?.loudest ?: 0.0) / 2), now())
        while (entries.size > MOST) entries.remove(entries.minBy { it.at })
        save()
    }

    /** A reply stopped itself there, so nothing known about these outputs is right. */
    @Synchronized
    fun remove(place: SoundPlace) {
        load()
        if (entries.removeAll { it.place == place.name }) save()
    }

    @Synchronized
    fun clear() {
        loaded = true
        entries.clear()
        save()
    }

    private fun valid(share: Double, loudest: Double) = share.isFinite() && loudest.isFinite() && share in 0.0..100.0 && loudest in 1.0..40_000.0

    /** Reading decrypts a file, so it is done before the first reply needs it. */
    fun prepare() = background { load() }

    @Synchronized
    private fun load() {
        if (loaded) return
        loaded = true
        runCatching {
            val all = JSONObject(store.read() ?: return)
            if (all.getString("build") != build) return
            val list = all.getJSONArray("echoes")
            for (i in 0 until minOf(list.length(), MOST)) list.getJSONObject(i).let { e ->
                val (share, loudest) = e.getDouble("share") to e.getDouble("loudest")
                if (valid(share, loudest)) entries += Entry(e.getString("place"), e.getInt("volume"), share, loudest, e.getLong("at"))
            }
        }
    }

    private fun save() {
        val text = if (entries.isEmpty()) null else JSONObject().put("build", build).put("echoes", JSONArray(entries.map {
            JSONObject().put("place", it.place).put("volume", it.volume).put("share", it.share).put("loudest", it.loudest).put("at", it.at)
        })).toString()
        background { runCatching { store.write(text) } }
    }

    companion object {
        const val MOST = 8
        const val AGE_MS = 30L * 24 * 60 * 60 * 1000
        private var shared: EchoBook? = null
        /** One thread, so the last change is also written last. */
        private val writer by lazy { java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it, "echo").apply { isDaemon = true } } }

        /** One per process, so "Clear memory" also reaches a running call. */
        fun of(context: Context): EchoBook = synchronized(EchoBook) {
            shared ?: EchoBook(EncryptedFile(context.applicationContext, "echo.enc"), WayProof.mark(android.os.Build.FINGERPRINT), { writer.execute(it) }).also { shared = it }
        }
    }
}

/** The echoes one session may use. [book] is null in a private session, which neither reads nor writes it. */
internal class Echoes(private val book: EchoBook?) {
    private var here: Pair<SoundPlace, ReplyEar.Echo>? = null
    private val fooled = HashSet<String>()

    /** What this session learned in exactly this place comes first. */
    fun of(place: SoundPlace): ReplyEar.Echo? =
        if (place.name in fooled) null else here?.takeIf { it.first == place }?.second ?: book?.find(place)

    fun learned(place: SoundPlace, echo: ReplyEar.Echo) {
        if (place.name in fooled) return
        here = place to echo
        book?.learned(place, echo)
    }

    /** A reply was stopped there by what was most likely its own voice. This session goes back to the long wait, and the next one starts anew. */
    fun fooled(place: SoundPlace) {
        fooled += place.name
        here = null
        book?.remove(place)
    }
}
