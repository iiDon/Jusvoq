package app.jusvoq.android

/**
 * How much silence ends a sentence, judged by its partial words. It only decides when the sound stops: nothing runs
 * before the final words. People pause inside a sentence, so every doubt gives [OPEN], the longest wait.
 */
internal object SentenceEnd {
    // In pieces of 40 ms.
    /** 0.48 s. A complete request the phone handles itself. Longer than the gaps between words of one breath. */
    const val COMPLETE = 12
    /** 0.76 s. Words that can stand alone, but nothing proves that they are all. */
    const val SETTLED = 19
    const val OPEN = VoiceGate.SENTENCE_END

    /** [apps] are the installed apps a complete "open" request may name. */
    fun after(words: String, apps: AppNames = AppNames.NONE, guide: Boolean = false, readOnly: Boolean = false): Int {
        val key = QuickRequest.normalized(words)
        if (key.isEmpty() || key.last() in PAUSE) return OPEN
        val said = NumberRequest.fold(PlainRequest.of(key)).split(' ').map { it.trim(*MARKS) }.filter { it.isNotEmpty() }
        val last = said.lastOrNull() ?: return OPEN
        if (key.length <= 128) {
            val request = SpeechDraft.Prepared(words).withApps(apps)
            if (request.unfinished || request.pausedQuestion) return OPEN
            // "وقف" can go on with "الاغنية", and "كم الساعة" with "في لندن". An answer read aloud would wait as long anyway.
            if (request.stop) return if (STOPS.matches(key.substringAfterLast(' '))) SETTLED else COMPLETE
            if (!readOnly && request.question != null) return SETTLED
            // Several requests in one sentence end like the last of them.
            if (!readOnly && request.command?.contains('\n') == true) QuickRequest.parts(words, apps)?.let { return after(it.last.text, apps, guide) }
            // "Volume twenty" can still become twenty-five, and "search YouTube for surah" always takes another word.
            if (request.command != null || request.repeat)
                return if (readOnly || guide || number(last) || request.command?.let { grows(it, said, apps) } == true) SETTLED else COMPLETE
            if (ContactRequest.expected(words)) return OPEN
        }
        val grows = said.size == 1 || number(last) || last in LEADS || said.first() in OPENERS || said.any { bare(it) in TIMERS } ||
            said.indices.any { bare(said[it]) in CONTENT && !(bare(said[it]) in TELL && said.getOrNull(it + 1) in ME) }
        return if (grows || bare(last) in LEADS) OPEN else SETTLED
    }

    /** One more word often makes another request of it: "ارجع للشاشة الرئيسية", "ارفع الصوت على الاخر", "ساعة ونص", "open Google Maps". */
    private fun grows(command: String, said: List<String>, apps: AppNames) = LocalReply.link(command) || command.substringBefore(' ') in setOf("timer", "alarm") ||
        said.last() == "الواي" || command in STEPS || command == "press back" && said.size <= 2 || said.getOrNull(1) == "my" && command.startsWith("open ") ||
        said.drop(1).joinToString(" ").let { apps.longer(it) || QuickRequest.longerPage(it) }

    private val STEPS = setOf("press volume_up", "press volume_down", "switch brightness up", "switch brightness down")
    private val STOPS = Regex("stop|[تا]?وقف(?:ي|ين)?")

    /** "وعشرين" and "وارسل" without the joined "and". */
    private fun bare(word: String) = if (word.length > 2 && word[0] == 'و') word.drop(1) else word

    // "The first one" is no number.
    private fun number(word: String) = word != "one" && listOf(word, bare(word)).any { w -> NumberRequest.isNumber(w) || w.all { it in '0'..'9' } }

    private fun set(words: String) = words.trimIndent().split(' ', '\n').filter { it.isNotEmpty() }.toSet()

    private val PAUSE = setOf('.', '…', ',', '،', '-', '—', ':', '؛', ';')
    private val MARKS = charArrayOf('?', '؟', '!', '.', ',', '،', ':', '؛', ';', '"', '«', '»', '“', '”')

    // Folded spellings, see [NumberRequest.fold].
    /** A sentence that stops after one of these goes on: joining words, corrections, prepositions, sounds of thinking, bare verbs. */
    private val LEADS = set("""
        الله و او ثم بعدين بعدها بس لكن لان لانه عشان علشان اذا لو لما يعني اللي ان انه انو مع كمان برضو حتي الا غير مثل زي
        لا لحظه قصدي اقصد اصبر اسف في من علي عن الي عند بين ل ب لي عبر حق وش ايش كم اي هذا هذي ال اه امم اممم ممم طيب
        افتح افتحي افتحلي شغل طف طفي سكر حط خل خلي سو سوي ابغي ابغا ابي اريد ممكن ابحث دور اتصل دق روح ورني غير حول
        and or then but because so if when that which who also plus like than as not no actually wait mean meant sorry instead
        to in on at for from with without of by about into onto over under between the a an my your his her their this these those
        is are was be can could would should will what how please um uh erm hmm er okay ok
        open launch turn set put find search show play call go make change want need let start
    """)
    /** What follows is somebody's own text, and people stop to think about it. */
    private val CONTENT = set("""
        ارسل ارسلي ارسله رسل رسلي اكتب اكتبي كلم كلمي خبر خبري بلغ قول قل رد ردي ذكرني ذكريني ترجم ترجمي اطلب
        send write type reply tell say remind translate dictate
    """)
    private val TELL = set("قول قل tell")
    private val ME = set("لي me")
    /** The same, but these are also names of things, so only at the start. */
    private val OPENERS = set("سجل علق انشر text message note post comment add اضف ضيف")
    /** Not complete, or it would be a request of its own by now: a length, a time or a name may follow. */
    private val TIMERS = set("موقت موقتا الموقت تايمر التايمر منبه المنبه timer countdown alarm")
}
