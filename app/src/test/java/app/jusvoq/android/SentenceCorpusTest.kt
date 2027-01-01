package app.jusvoq.android

import org.junit.Assert.*
import org.junit.Test

/**
 * Sentences as people say them, through the real routers in the order of [Chat]. A wrong action is the worst result, so there may be
 * none. A "~" before a line marks one the phone could do but leaves to the model.
 */
class SentenceCorpusTest {
    private class Sentence(val area: String, val expected: String, val text: String, val known: Boolean)

    private fun read(name: String): List<Sentence> {
        var area = ""
        return checkNotNull(javaClass.getResourceAsStream("/$name")).bufferedReader().readLines().mapNotNull { line ->
            if (line.startsWith("== ")) area = line.drop(3)
            if (line.isBlank() || line.startsWith("#") || line.startsWith("== ")) null
            else Sentence(area, line.removePrefix("~").substringBefore(" | ").trim(), line.substringAfter(" | ").trim(), line.startsWith("~"))
        }
    }

    private val every by lazy { listOf("sentences.txt", "sentences_second.txt", "sentences_joined.txt", "sentences_joined_second.txt").flatMap(::read) }

    private val apps = AppNames(listOf("WhatsApp" to "com.whatsapp", "YouTube" to "com.google.android.youtube", "Snapchat" to "com.snapchat.android",
        "TikTok" to "com.zhiliaoapp.musically", "Instagram" to "com.instagram.android", "X" to "com.twitter.android", "Telegram" to "org.telegram.messenger",
        "Maps" to "com.google.android.apps.maps", "Chrome" to "com.android.chrome", "Gmail" to "com.google.android.gm", "Photos" to "com.google.android.apps.photos",
        "Gallery" to "com.sec.android.gallery3d", "Camera" to "com.sec.android.app.camera", "Clock" to "com.sec.android.app.clockpackage",
        "Calculator" to "com.sec.android.app.popupcalculator", "Spotify" to "com.spotify.music", "Play Store" to "com.android.vending",
        "Google" to "com.google.android.googlequicksearchbox", "Phone" to "com.samsung.android.dialer", "Contacts" to "com.samsung.android.app.contacts",
        "Messages" to "com.samsung.android.messaging", "Calendar" to "com.samsung.android.calendar", "Settings" to "com.android.settings"))

    private fun route(text: String): String {
        val request = SpeechDraft.Prepared(text).withApps(apps)
        return when {
            request.stop -> "stop"
            request.question != null -> "ask ${request.question}"
            request.unfinished || request.pausedQuestion -> "clarify"
            request.command != null -> JoinedRequest.lines(request.command).joinToString(" + ")
            request.repeat -> "repeat"
            request.contact != null -> (if (request.contact.chat) "chat " else "call ") + request.contact.name
            else -> "model"
        }
    }

    private fun check(name: String): List<Sentence> {
        val all = read(name)
        println("| $name | sentences | for the model | right | needlessly to the model | wrong action |")
        fun row(title: String, some: List<Sentence>) = println("| $title | ${some.size} | ${some.count { it.expected == "model" }} | ${some.count { route(it.text) == it.expected }} | " +
            "${some.count { it.expected != "model" && route(it.text) == "model" }} | ${some.count { route(it.text) !in setOf(it.expected, "model") }} |")
        all.groupBy { it.area }.forEach(::row)
        row("all", all)
        for (s in all) route(s.text).let { if (it != s.expected) println("MISS ${s.area} | ${s.text} | wanted ${s.expected} | got $it") }
        return all
    }

    @Test fun aQuarterOfTheCorpusBelongsToTheModel() {
        val all = read("sentences.txt")
        assertTrue("${all.size}", all.size >= 300 && all.count { it.area.startsWith("ar") } >= 200 && all.count { it.area.startsWith("en") } >= 90)
        assertTrue(all.count { it.expected == "model" } * 4 >= all.size)
        assertEquals("no sentence twice", all.size, all.map { it.text }.toSet().size)
        for (s in all) if (s.expected.substringBefore(' ') !in setOf("model", "ask", "stop", "repeat", "call", "chat")) s.expected.split(" + ").forEach { Lines.parse(it) }
    }

    @Test fun severalRequestsInOneSentence() {
        val all = read("sentences_joined.txt")
        assertTrue("${all.size}", all.size >= 60 && all.count { it.area.startsWith("ar") } >= 40 && all.count { it.expected == "model" } * 3 >= all.size)
        for (s in check("sentences_joined.txt")) assertEquals(s.text, if (s.known) "model" else s.expected, route(s.text))
    }

    @Test fun theSecondSetOfSeveralRequests() {
        for (s in check("sentences_joined_second.txt")) assertEquals(s.text, if (s.known) "model" else s.expected, route(s.text))
    }

    @Test fun theSecondSet() {
        for (s in check("sentences_second.txt")) assertEquals(s.text, if (s.known) "model" else s.expected, route(s.text))
    }

    /** Every sentence with one letter or a "فاي" that a recognizer may have confused: no such reading may turn a request for the model into an action. */
    @Test fun aSecondReadingNeverActsOnASentenceForTheModel() {
        val pairs = listOf("طت", "تد", "غف", "قف", "تف", "قك", "غق", "سص", "ذز", "زظ", "ضظ", "حه", "ثس").flatMap { listOf(it, it.reversed()) }
        fun near(text: String) = text.indices.flatMap { i -> pairs.filter { it[0] == text[i] }.map { text.replaceRange(i, i + 1, it[1].toString()) } } + text.replace("واي فاي", "واي") + text.replace("واي", "واي فاي")
        var saved = 0
        for (s in every) for (other in near(s.text).filter { it != s.text }) {
            if (s.expected == "model") for (busy in listOf(true, false)) assertEquals(s.text, OtherHearing.choose(listOf(s.text, other), null, apps, busy))
            // The other way round: the confused one came first.
            else if (OtherHearing.choose(listOf(other, s.text), null, apps, false) == s.text) { saved++; assertEquals(s.expected, route(s.text)) }
        }
        println("Second reading: $saved confused sentences are understood again")
        assertTrue("$saved", saved > 100)
    }

    /** What Android's recognizer really wrote for spoken Arabic: joined words, lost letters and a lost first word. */
    @Test fun spellingsOfTheSpeechRecognizer() {
        for ((text, expected) in listOf(
            "ممكن تفتحون لليوتيوب" to "open \"com.google.android.youtube\"", "افتح لليوتيوب" to "open \"com.google.android.youtube\"",
            "في اليوتيوب عن سوره الكهف" to "search \"com.google.android.youtube\" \"سوره الكهف\"", "وقف لو سمح" to "stop",
            "صحيني الساعه 6:30 الصبح" to "alarm 06:30", "حط مؤقت ثلاث دقائق ونص" to "timer 210", "الصوت على النص" to "volume 50",
            "شغلي البلوتوث لو سمحت" to "switch bluetooth on", "وين اقرب صيدليه" to "search \"com.google.android.apps.maps\" \"صيدليه\"",
            "يا ليت تطفي الواي" to "switch wifi off", "شغل الواي" to "switch wifi on", "لا تطفي الواي" to "model",
            "افتح للبنك" to "model", "افتح لليوتيوب والواتساب" to "model", "في اليوتيوب" to "model", "في اليوتيوب عن هذا" to "model",
            "لو سمح محمد افتح الواتساب" to "model", "الله يعافيك كم ساعه" to "model", "يا ليت تطغي الواي" to "model",
        )) assertEquals(text, expected, route(text))
    }

    /** These begin a thought of their own, which can follow any request. The gate still hears it and holds the action back. */
    private val thoughts = setOf("ثم", "لما", "دقيقة", "then", "except", "اذا", "كل", "بعد", "الساعة", "في", "لمدة", "لين", "لا", "من", "حق", "when", "at", "in", "and", "but", "for")

    @Test fun aCutOffSentenceIsNotTakenForACompleteOne() {
        val wrong = ArrayList<String>()
        for (s in every) {
            val words = s.text.split(' ')
            for (n in 1 until words.size) {
                val cut = words.take(n).joinToString(" ")
                if (SentenceEnd.after(cut, apps) == SentenceEnd.COMPLETE && route(cut) != route(s.text))
                    if (words[n] !in thoughts && !words[n].startsWith('و')) wrong += "$cut | ${words[n]}"
            }
        }
        assertEquals(emptyList<String>(), wrong)
    }

    @Test fun completeRequestsDoNotGetTheLongWait() {
        for (s in every) if (" + " in s.expected) assertNotEquals(s.text, if (s.known) -1 else SentenceEnd.OPEN, SentenceEnd.after(s.text, apps))
        else when (s.expected.substringBefore(' ')) {
            "model", "call", "chat" -> Unit // a name can always go on
            "open", "torch", "media", "settings", "switch" -> if (!s.known && s.expected !in setOf("switch brightness up", "switch brightness down", "settings notifications"))
                assertEquals(s.text, SentenceEnd.COMPLETE, SentenceEnd.after(s.text, apps))
            else -> if (!s.known) assertNotEquals(s.text, SentenceEnd.OPEN, SentenceEnd.after(s.text, apps))
        }
    }

    @Test fun nothingWrongIsDoneAndNothingNeedlesslyAsked() {
        for (s in check("sentences.txt")) assertEquals(s.text, if (s.known) "model" else s.expected, route(s.text))
    }
}
