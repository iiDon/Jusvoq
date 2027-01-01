package app.jusvoq.android

/**
 * Chooses the result to play without a model, only when nothing speaks against it: one of the first three videos, whose title and channel
 * hold every word the user said, and no word that makes it another version. Only for YouTube, whose rows say what they are
 * (January 2027). Everything else is for the model.
 */
internal object VideoRows {
    class Video(val id: Int, val title: String, val channel: String, val live: Boolean)

    private const val FIRST = 3
    /** The list cuts a longer row, see [ScreenText.line]. */
    private const val CUT = 140

    private val row = Regex("^#(\\d+) button \"(.*)\"(?: .*)?$")
    // In the spelling of [Titles.key], which also joins the two spaces around a field that is empty.
    private const val TIME = "(?:\\d+ )?(?:hours?|minutes?|seconds?|ساعه|ساعات|ساعتان|ساعتين|دقيقه|دقايق|دقائق|دقيقتان|دقيقتين|ثانيه|ثوان|ثواني|ثانيتان|ثانيتين)(?: واحده)?"
    private val video = Regex("^(.+?) - $TIME(?:[,،]? و?$TIME)* - (?:(?:go to channel|الانتقال الي القناه)[^-]* )?- (?!- )(.+)$")
    private val live = Regex("^(.+?) - - - (.+)$")
    private val short = Regex(".*(?: - play short|تشغيل فيديو shorts)$|.+[,،] [\\d.,]+ (?:\\p{L}+ )?(?:views?|مشاهد[هة]|مشاهدات)[,،] .+")
    private val ad = Regex("^(?:sponsored|ad|اعلان|ممول) - .*")

    /** The videos of [screen] from the top. Null when a row that was cut may be one. */
    private fun videos(screen: String): List<Video>? {
        val all = ArrayList<Video>()
        for (line in screen.lineSequence()) {
            val (id, label) = row.matchEntire(line)?.destructured ?: continue
            val text = Titles.key(label)
            if (ad.matches(text) || short.matches(text)) continue
            val found = video.matchEntire(text) ?: live.matchEntire(text)
            if (found != null) all += Video(id.toInt(), found.groupValues[1], found.groupValues[2].substringBefore(" - ").replace(verified, ""), !video.matches(text))
            else if (label.length >= CUT && all.size < FIRST) return null
        }
        return all
    }
    private val verified = Regex("[,،] (?:verified|تم التحقق.*|قناه موثقه.*)$")

    /**
     * Only these words of the user need not be found: small words that name nothing, who it is by, and "video", because every row is one.
     * "سورة", "song" and all others must be there, so "اغنية هادية" is never just any song.
     */
    private val small = set("the a an of by in on for and to with from من في علي عن الي مع ل ب و حق حقت بصوت video videos clip فيديو مقطع كليب")

    /** A taste, an order in time or a kind of thing that no title can prove. */
    private val taste = set("""
        best top good great nice cool popular famous favorite favourite trending recommended random any some something other another similar like
        latest newest new last recent today yesterday first next previous old oldest
        relaxing relax calm calming quiet soft slow sad happy funny romantic chill short shorter long longer quick loud clean
        without no not except only live stream playlist album channel shorts my our his her
        افضل احسن اجمل احلي ارقي اقوي اشهر مشهور مشهوره حلو حلوه زين زينه رايع رايعه جميل جميله عشوايي عشواييه اي شي شيء مثل زي يشبه تشبه ثاني ثانيه غير
        جديد جديده الجديد الجديده احدث اخر الاخير الاخيره اول الاول قديم قديمه اليوم امس حديث حديثه
        هادي هاديه الهادي الهاديه هدوء رايق رايقه حزين حزينه سعيد فرح مضحك مضحكه يضحك رومانسي رومانسيه حماسي حماسيه قصير قصيره طويل طويله سريع سريعه بطيء بطييه
        بدون بلا مو لا ما الا فقط بس مباشر بث قايمه البوم قناه شورت شورتس مناسب مناسبه يناسب
    """)

    /** With one of these, unless the user said it, a title is another version of the thing or talks about it. */
    private val other = set("""
        cover covers reaction reacts reacting karaoke instrumental remix mashup parody tutorial lesson explained explanation review trailer teaser preview
        slowed reverb sped nightcore loop live concert making behind interview analysis meaning how why vs part acoustic piano guitar drum 8d bass
        كوفر ريمكس كاريوكي مسرع مسرعه بطيء بطييه ريفيرب تفسير شرح قصه قصص فضل فضايل اسرار تدبر خواطر تحليل مراجعه رده رد فعل تعليم تعلم طريقه اعلان برومو تشويقي حفله جلسه
        عزف موسيقي بيانو عود كواليس مقابله لقاء ترجمه معني كيف لماذا ليش جزء الجزء مقتطف مقتطفات ملخص
    """)

    private fun set(words: String) = words.trimIndent().split(' ', '\n').filter { it.isNotEmpty() }.map(::plain).toSet()

    private val word = Regex("[\\p{L}\\p{N}]+")
    /** One form of each letter keyboards mix, and no article: "الكهف" and "كهف" are one word. Nothing is taken for the start of a longer one. */
    private fun plain(word: String) = NumberRequest.fold(Titles.key(word)).let { if (it.length > 4 && it.startsWith("ال")) it.drop(2) else it }
    private fun words(text: String) = word.findAll(Titles.key(text)).map { plain(it.value) }.toList()

    /** [said]: what the user wants to hear or see, without the name of the app. */
    fun pick(screen: String, said: String): Video? {
        if (PlayProof.app(screen) != AppLinks.YOUTUBE) return null
        val all = words(said)
        val wanted = all.filter { it !in small }
        if (wanted.isEmpty() || all.any { it in taste }) return null
        val found = videos(screen)?.take(FIRST)?.firstOrNull { !it.live && fits(it, wanted, all) } ?: return null
        // A title can hold what the safety check asks about. Then it is no choice without doubt.
        return found.takeIf { Rules.ask(listOf(it.title), "") == Rules.Ask.NOTHING }
    }

    private fun fits(v: Video, wanted: List<String>, all: List<String>): Boolean {
        val title = words(v.title)
        val channel = words(v.channel)
        if (!wanted.all { it in title || it in channel } || title.any { it in other && it !in all }) return false
        // One word alone can stand in any title. It has to be a whole part of it, "Adele - Hello", or the channel.
        return wanted.size > 1 || wanted[0] in channel || v.title.split(part).any { words(it).filter { w -> w !in small } == wanted }
    }
    private val part = Regex(" - |[|()\\[\\]:•،,/\"«»]")
}
