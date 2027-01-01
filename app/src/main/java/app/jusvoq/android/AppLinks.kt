package app.jusvoq.android

import android.app.SearchManager
import android.content.Intent
import android.provider.MediaStore
import androidx.core.net.toUri
import java.net.URLEncoder

/**
 * One step to an app's search results or directions, instead of open, find the field, tap and type. Only documented
 * intents and public addresses, always for one named package. No Android calls outside [Ask.intent], so it is unit tested.
 */
internal object AppLinks {
    const val YOUTUBE = "com.google.android.youtube"
    const val MAPS = "com.google.android.apps.maps"
    const val STORE = "com.android.vending"
    const val X = "com.twitter.android"
    const val SPOTIFY = "com.spotify.music"
    const val ANGHAMI = "com.anghami"
    const val YOUTUBE_MUSIC = "com.google.android.apps.youtube.music"
    /** Stands for a web search. Without the Google app the default browser takes it. */
    const val GOOGLE = "com.google.android.googlequicksearchbox"

    const val CHROME = "com.android.chrome"

    private const val SEARCH = Intent.ACTION_SEARCH
    private const val WEB_SEARCH = Intent.ACTION_WEB_SEARCH
    private const val PLAY = MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH
    private const val VIEW = Intent.ACTION_VIEW

    const val MAX_WORDS = 200

    /** [app] null means the default browser. */
    data class Ask(val app: String?, val action: String, val link: String? = null, val query: String? = null) {
        val plays get() = action == PLAY

        fun intent(target: String): Intent = Intent(action).setPackage(target).also { i ->
            link?.let { i.data = it.toUri() }
            query?.let {
                i.putExtra(SearchManager.QUERY, it)
                // Android ignores extras when it compares intents: a second search would only bring the first one's results back.
                i.identifier = it
            }
            // Required extra, here for a search without a known type. developer.android.com/guide/components/intents-common#PlaySearch
            if (plays) i.putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*")
        }
    }

    private val music = setOf(SPOTIFY, ANGHAMI, YOUTUBE_MUSIC, "com.apple.android.music", "deezer.android.app")

    /** Known to play music or video. Others say so themselves. */
    fun media(app: String) = app == YOUTUBE || app in music

    /** What to try, best first. The first one the app accepts is used. */
    fun search(app: String, words: String): List<Ask> {
        val q = encode(words)
        // Android's documented search actions: developer.android.com/reference/android/content/Intent#ACTION_SEARCH
        fun ask(action: String) = Ask(app, action, query = words)
        fun link(url: String) = Ask(app, VIEW, link = url)
        return when (app) {
            // The address the site itself shows for a search.
            YOUTUBE -> listOf(ask(SEARCH), link("https://www.youtube.com/results?search_query=$q"))
            // Without a position Maps looks nearby: developer.android.com/guide/components/google-maps-intents
            MAPS -> listOf(link("geo:0,0?q=$q"))
            // developer.android.com/distribute/marketing-tools/linking-to-google-play#PerformingSearch
            STORE -> listOf(link("https://play.google.com/store/search?q=$q&c=apps"))
            // The address the site itself shows for a search, under both of its names.
            X -> listOf(link("https://x.com/search?q=$q"), link("https://twitter.com/search?q=$q"), ask(SEARCH))
            // Android opens a web address given to ACTION_WEB_SEARCH instead of searching for it.
            GOOGLE -> listOfNotNull(ask(WEB_SEARCH).takeIf { !words.startsWith("http", ignoreCase = true) },
                Ask(null, VIEW, link = "https://www.google.com/search?q=$q"))
            // Chrome takes the search actions too, but only opens its search box with suggestions.
            CHROME -> listOf(link("https://www.google.com/search?q=$q"))
            in music -> listOf(ask(PLAY), ask(SEARCH))
            else -> listOf(ask(SEARCH), ask(WEB_SEARCH), ask(PLAY))
        }
    }

    /**
     * Shows the route and starts nothing: that would need dir_action=navigate. Without a mode Maps picks one.
     * developers.google.com/maps/documentation/urls/get-started#directions-action
     */
    fun route(place: String, by: String): Ask {
        val mode = when (by) { "drive" -> "&travelmode=driving"; "walk" -> "&travelmode=walking"; else -> "" }
        return Ask(MAPS, VIEW, link = "https://www.google.com/maps/dir/?api=1&destination=${encode(place)}$mode")
    }

    /** Every reserved character is escaped, so the words can never add a parameter or a fragment. */
    fun encode(words: String): String = URLEncoder.encode(words, "UTF-8").replace("+", "%20")

    // Control and direction characters, line breaks included, and a backslash, which the command language reads itself.
    private val unsafe = Regex("[\\p{Cc}\\u2028\\u2029\\u061C\\u200E\\u200F\\u202A-\\u202E\\u2066-\\u2069\\\\\\s]+")
    fun clean(words: String) = words.replace(unsafe, " ").trim()

    fun quote(words: String) = "\"" + clean(words).replace("\"", "\\\"") + "\""

    /** Names as people say them, folded with [Rules.norm]. Other apps go by their label. */
    private val names: Map<String, String> = buildMap {
        fun app(id: String, words: String) = words.split('|').forEach { put(it, id) }
        app(YOUTUBE, "youtube|you tube|يوتيوب|اليوتيوب|يوتوب|اليوتوب")
        app(GOOGLE, "google|web|the web|browser|internet|قوقل|جوجل|غوغل|الويب|الانترنت|النت")
        app(MAPS, "maps|google maps|قوقل ماب|قوقل مابس|خرائط قوقل|خرايط قوقل|الخرائط|الخرايط")
        app(STORE, "play store|the play store|google play|google play store|قوقل بلاي|بلاي ستور|متجر قوقل|متجر بلاي")
        app(X, "x|twitter|تويتر|اكس")
        app(SPOTIFY, "spotify|سبوتيفاي")
        app(ANGHAMI, "anghami|انغامي")
        app(YOUTUBE_MUSIC, "youtube music|يوتيوب ميوزك")
    }

    fun app(name: String): String? = Rules.norm(name).let { names[it] ?: it.takeIf { id -> id in names.values } }
    fun namesOf(vararg apps: String) = names.filterValues { it in apps }.keys

    // ---- receipts: the app in front is checked, what it shows or plays is not ----

    fun results(label: String) = "$label is in front, results opened"
    fun asked(label: String) = "$label is in front, asked it to play, playback unverified"
    fun directions(label: String) = "$label is in front, directions opened, navigation not started"
    const val RESULTS = "results"
    const val DIRECTIONS = "directions"
    private const val UNSEEN = "are not visible yet"
    fun unseen(label: String, what: String) = "$label opened, but the $what $UNSEEN"
    fun unseen(receipt: String) = receipt.endsWith(UNSEEN)
    const val NO_SEARCH = "takes no direct search. Open it and use its own search field"
    const val NOT_INSTALLED = "is not installed"
    const val NOT_IN_FRONT = "did not come to the foreground"
    const val UNCHANGED = "was already in front and nothing changed"

    private val receipt = Regex("(.+) is in front, (results|asked|directions) .*")

    /** The results of a search were opened, so nothing plays yet. */
    fun opened(line: String) = hidden.matches(line) || receipt.matchEntire(line)?.groupValues?.get(2) == RESULTS
    /** The app that was asked to play, or null. */
    fun player(line: String) = receipt.matchEntire(line)?.takeIf { it.groupValues[2] == "asked" }?.groupValues?.get(1)
    fun playing(label: String) = Said("Playing in $label.", "اشتغل في $label.")

    private val hidden = Regex("(.+) opened, but the (results|directions) $UNSEEN")

    // An address holds the words before anything was found.
    private val address = Regex("\\S*(?:://|[?&][\\w.-]+=)\\S*")
    private val word = Regex("[\\p{L}\\p{N}]+")
    /** Words that nearly every page has. */
    private val common = setOf("the", "and", "for", "with", "from", "near", "best", "how", "what", "you", "your", "this", "that", "app",
        "من", "في", "على", "الى", "عن", "مع", "او", "هذا", "هذه", "كيف", "وش", "ما", "افضل", "احسن", "قريب").mapTo(HashSet(), Rules::norm)

    /** At least one of [words] begins a word on [page]. Arabic may join "and", "in" or "the" to it. */
    fun shows(words: String, page: String): Boolean {
        val all = word.findAll(Rules.norm(words)).map { it.value }.toList()
        val telling = all.filter { it.length > 2 && it !in common }.ifEmpty { all.filter { it !in common } }.ifEmpty { all }
        val text = Rules.norm(page.replace(address, " "))
        return telling.any { w ->
            val bare = if (w.startsWith("ال") && w.length > 4) w.drop(2) else w
            Regex("(?<![\\p{L}\\p{N}])(?:[وف]?(?:[بكل]?ال|لل|[بكل]))?" + Regex.escape(bare)).containsMatchIn(text)
        }
    }

    fun said(line: String): Said? {
        hidden.matchEntire(line)?.destructured?.let { (label, what) ->
            return if (what == RESULTS) Said("$label is open, but I can't see the results yet.", "فتحت $label، بس النتائج ما ظهرت لي للحين.")
                else Said("$label is open, but I can't see the directions yet.", "فتحت $label، بس الطريق ما ظهر لي للحين.")
        }
        val (label, what) = receipt.matchEntire(line)?.destructured ?: return null
        return when (what) {
            "results" -> Said("Results are open in $label.", "فتحت لك النتائج في $label.")
            "asked" -> Said("I asked $label to play it. I can't confirm that it started.", "طلبت من $label يشغّلها، وما أقدر أتأكد إنها اشتغلت.")
            else -> Said("Directions are open in $label. Start when you're ready.", "فتحت لك الطريق في $label، وابدأ متى ما كنت جاهز.")
        }
    }

    fun failed(why: String): Said = when {
        why.endsWith(NOT_INSTALLED) -> Said("That app isn't installed.", "التطبيق مو مثبّت عندك.")
        why.endsWith(NO_SEARCH) -> Said("That app doesn't take a search from outside.", "التطبيق ما يقبل البحث من برا.")
        else -> Said("I couldn't confirm that it opened.", "ما قدرت أتأكد إنه انفتح.")
    }
}
