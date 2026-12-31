package app.jusvoq.android

/**
 * When a name said by the user or a model is the name of something on the screen. A press may open somebody's chat, so
 * "العائلة" is never "العائلة الكبيرة", and never a row whose message only mentions it. No Android types, so it is unit tested.
 */
internal object Titles {
    /** A label joins what a row says with " · ". Its title is the first part, the rest is a summary or a message. */
    fun of(label: String) = label.substringBefore(" · ").trim()

    private val space = Regex("[\u00A0\u202F\u2007]")

    /** The same characters in another typography or spelling are the same name. */
    fun key(text: String): String = Rules.norm(buildString {
        for (c in text.replace(space, " ")) append(when (c) {
            '\u2010', '\u2011', '\u2012', '\u2013', '\u2212' -> '-'
            '’', '‘', '`' -> '\''
            '“', '”', '„', '«', '»' -> '"'
            else -> if (c.isDigit()) '0' + c.digitToInt() else c
        })
    })

    // Folded spellings, see [Rules.norm].
    private const val THINGS = "messages?|notifications?|alerts?|emails?|e-mails?|chats?|(?:missed )?calls?|" +
        "رساله|رسالتان|رسالتين|رسايل|رسائل|اشعار|اشعاران|اشعارين|اشعارات|تنبيه|تنبيهات|مكالمه|مكالمات|محادثه|محادثات"
    private const val FRESH = "unread|new|غير مقروءه|غير مقروء|لم تتم قراءتها|لم تقرا|جديده|جديد|جديدتان|جديدتين|فايته|فائته"
    private const val STATE = "on|off|selected|not selected|checked|not checked|expanded|collapsed|enabled|disabled|connected|not connected|disconnected|" +
        "tab|button|tab [0-9]+ of [0-9]+|[0-9]+ of [0-9]+|" +
        "محدد|محدده|غير محدد|غير محدده|مفعل|مفعله|غير مفعل|غير مفعله|تشغيل|ايقاف|موسع|موسعه|مصغر|مصغره|متصل|غير متصل|علامه تبويب|زر|[0-9]+ من [0-9]+"
    /** "2 new messages" and "3 unread" can only be a count. "2 updates" can also be the end of a name. */
    private const val COUNT = "[0-9]+\\+? (?:$FRESH)(?: (?:$THINGS))?|[0-9]+\\+? (?:$THINGS) (?:$FRESH)|(?:$THINGS) (?:جديدتان|جديدتين|جديده|غير مقروءه)"
    /** After a comma these are no part of a name either. */
    private val state = Regex(" ?[,،] ?(?:$COUNT|[0-9]+\\+? (?:$THINGS)|رسالتان|رسالتين|اشعاران|اشعارين|$STATE)$")
    /** A bare number behind a tab: "Updates (12)", "Chats, 99+". Elsewhere it can be the end of a name. */
    private val number = Regex(" ?(?:\\([0-9]+\\+?\\)|[,،] ?[0-9]+\\+?)$")
    private val count = Regex("(?: has)? \\(?(?:$COUNT)\\)?$")

    /** [key] without the state or count an app adds to a name: "Inbox, 3 unread", "WhatsApp 2 new messages". */
    fun bare(key: String): String {
        var text = key
        while (true) {
            val less = text.replace(state, "").replace(count, "").trim()
            if (less == text || less.isEmpty()) return text
            text = less
        }
    }

    /**
     * The name of a tab. Apps put a count or a note behind it, like "Inbox, 3 new", "Updates (12)" or "Subscriptions: new content". Two tabs of one bar
     * that become equal by this are no use to anybody who looks for one of them.
     */
    fun tab(label: String) = bare(key(of(label).substringBefore(": ").substringBefore(":\n")).let { it.replace(number, "").ifEmpty { it } })

    /** Letters, digits and signs that make another name ("C++"), without other punctuation and emoji. */
    fun letters(key: String) = key.map { if (it.isLetterOrDigit() || it in "+#&@%$€£") it else ' ' }.joinToString("").trim().replace(Regex(" +"), " ")

    private fun shown(found: List<Pair<String, String>>) = found.take(MOST).joinToString(", ") { (title, id) -> "\"${title.replace('"', '\'').take(60)}\" $id" }

    /** [found]: titles and their numbers. */
    fun several(wanted: String, found: List<Pair<String, String>>) =
        "several elements match \"${wanted.take(60)}\": use #N" + if (found.isEmpty()) "" else ". They are ${shown(found)}"

    fun none(wanted: String, found: List<Pair<String, String>>) =
        "no exact match for \"${wanted.take(60)}\", nothing was pressed. Similar: ${shown(found)}. Use #N only if it is surely what the user means, else ask"

    const val MOST = 3
}
