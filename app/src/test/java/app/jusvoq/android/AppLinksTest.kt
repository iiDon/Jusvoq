package app.jusvoq.android

import org.junit.Assert.*
import org.junit.Test

/** Issue #75. One command to an app's results or directions, and which whole sentences use it without a model. */
class AppLinksTest {
    private val installed = listOf(
        "YouTube" to AppLinks.YOUTUBE, "Maps" to AppLinks.MAPS, "Play Store" to AppLinks.STORE, "X" to AppLinks.X,
        "Spotify" to AppLinks.SPOTIFY, "Gmail" to "com.google.android.gm", "WhatsApp" to "com.whatsapp", "المصحف" to "app.quran",
    )
    private val apps = AppNames(installed)
    private fun command(text: String, apps: AppNames = this.apps) = QuickRequest.command(text, false, apps)
    private fun search(app: String, words: String) = "search \"$app\" \"$words\""

    // ---- the command language ----

    @Test fun bothCommandsParseStrictly() {
        for ((line, expected) in mapOf(
            "search \"YouTube\" \"سورة الكهف\"" to Command("search", text = "سورة الكهف", with = "YouTube"),
            "search Google Maps \"coffee\"" to Command("search", text = "coffee", with = "Google Maps"),
            "search \"Google\" \"a \\\"b\\\" & c#d\"" to Command("search", text = "a \"b\" & c#d", with = "Google"),
            "search \"Google\" \"one\\ntwo\\\\\"" .replace("\\\\\"", "\"") to Command("search", text = "one two", with = "Google"),
            "route \"Riyadh Park\"" to Command("route", text = "Riyadh Park"),
            "route \"المطار\" WALK" to Command("route", text = "المطار", with = "walk"),
            "route \"Jeddah\" drive" to Command("route", text = "Jeddah", with = "drive"),
        )) {
            assertEquals(line, expected, Lines.parse(line))
            assertTrue(line, Lines.parse(line).acts)
        }
        for (line in listOf("search", "search \"YouTube\"", "search \"words\"", "search \"\" \"words\"", "search \"YouTube\" \" \"", "search YouTube words",
            "search \"YouTube\" \"a\" \"b\"", "search \"YouTube\" \"${"a".repeat(201)}\"", "route", "route Jeddah", "route \"\"",
            "route \"Jeddah\" fly", "route \"Jeddah\" drive now", "route \"${"a".repeat(201)}\"")) {
            assertThrows(line, BadLine::class.java) { Lines.parse(line) }
        }
        val guide = AssistancePolicy(guide = true, drawing = true, silent = false, remember = false)
        for (line in listOf("search \"YouTube\" \"a\"", "route \"a\"")) assertNotNull(guide.refusal(Lines.parse(line)))
    }

    @Test fun wordsCannotAddAnythingToALink() {
        for ((words, encoded) in mapOf(
            "سورة" to "%D8%B3%D9%88%D8%B1%D8%A9", "a b" to "a%20b", "salt & pepper" to "salt%20%26%20pepper", "c# = 1+1" to "c%23%20%3D%201%2B1",
            "\"x\" 'y'" to "%22x%22%20%27y%27", "a\nb" to "a%0Ab", "100%?q=1" to "100%25%3Fq%3D1",
        )) assertEquals(words, encoded, AppLinks.encode(words))
        val nasty = "a&c=books#x\n\"q\" ?dir_action=navigate"
        val route = AppLinks.route(nasty, "walk").link!!
        assertEquals(3, route.substringAfter('?').split('&').size)
        assertFalse('#' in route || '\n' in route || '"' in route || "dir_action=" in route)
        for (app in listOf(AppLinks.YOUTUBE, AppLinks.MAPS, AppLinks.STORE, AppLinks.X, AppLinks.GOOGLE)) for (ask in AppLinks.search(app, nasty)) {
            val link = ask.link ?: continue
            assertFalse(link, '#' in link || '\n' in link || '"' in link || ' ' in link || "c=books" in link)
            assertTrue(link, Rules.urlAllowed(link))
        }
        for (words in listOf("a\r\nb", "a\u2028b", " a \u202Eb ", "a\\b", "a\tb")) assertEquals("a b", AppLinks.clean(words))
        for (words in listOf("say \"hi\"", "end\\", "\"", "سورة \"الكهف\"", "x\ny"))
            assertEquals(words, AppLinks.clean(words), Lines.parse("search \"Google\" ${AppLinks.quote(words)}").text)
    }

    @Test fun everyAppIsAskedInItsOwnWay() {
        fun links(app: String) = AppLinks.search(app, "x y").map { it.link ?: it.action.substringAfterLast('.') }
        assertEquals(listOf("SEARCH", "https://www.youtube.com/results?search_query=x%20y"), links(AppLinks.YOUTUBE))
        assertEquals(listOf("geo:0,0?q=x%20y"), links(AppLinks.MAPS))
        assertEquals(listOf("https://play.google.com/store/search?q=x%20y&c=apps"), links(AppLinks.STORE))
        assertEquals("https://x.com/search?q=x%20y", links(AppLinks.X).first())
        assertEquals(listOf("MEDIA_PLAY_FROM_SEARCH", "SEARCH"), links(AppLinks.SPOTIFY))
        assertEquals(listOf("SEARCH", "WEB_SEARCH", "MEDIA_PLAY_FROM_SEARCH"), links("com.google.android.gm"))
        assertEquals(listOf("WEB_SEARCH", "https://www.google.com/search?q=x%20y"), links(AppLinks.GOOGLE))
        assertEquals("its search action only opens the search box", listOf("https://www.google.com/search?q=x%20y"), links(AppLinks.CHROME))
        // Only the web search may leave its app, for the default browser.
        for (app in listOf(AppLinks.YOUTUBE, AppLinks.MAPS, AppLinks.X, "app.any")) assertTrue(AppLinks.search(app, "x").all { it.app == app })
        assertEquals("an address is searched for, not opened", listOf(null), AppLinks.search(AppLinks.GOOGLE, "https://a.example").map { it.app })
        val route = "https://www.google.com/maps/dir/?api=1&destination=x"
        assertEquals(listOf(route, "$route&travelmode=driving", "$route&travelmode=walking"), listOf("", "drive", "walk").map { AppLinks.route("x", it).link })
        for ((name, app) in mapOf("YouTube" to AppLinks.YOUTUBE, "اليوتيوب" to AppLinks.YOUTUBE, "Google Maps" to AppLinks.MAPS, "إكس" to AppLinks.X,
            AppLinks.STORE to AppLinks.STORE, "قوقل" to AppLinks.GOOGLE)) assertEquals(name, app, AppLinks.app(name))
        for (name in listOf("WhatsApp", "", "you")) assertNull(name, AppLinks.app(name))
    }

    // ---- whole sentences ----

    @Test fun searchesRunLocally() {
        for ((app, texts) in mapOf(
            AppLinks.YOUTUBE to mapOf("ابحث في يوتيوب عن سورة الكهف" to "سورة الكهف", "ابحث لي في اليوتيوب عن أغنية هادئة." to "أغنية هادئة",
                "دور سورة الكهف في اليوتيوب" to "سورة الكهف", "دوّر لي على طبخ كبسة في يوتيوب" to "طبخ كبسة", "شغل سورة الكهف في يوتيوب" to "سورة الكهف",
                "شغّل في يوتيوب محمد عبده" to "محمد عبده", "لو سمحت ابحث في يوتيوب عن iPhone 20" to "iPhone 20", "ابحث عن أهداف الهلال باليوتيوب" to "أهداف الهلال",
                "Search YouTube for how to make pasta" to "how to make pasta", "search for AC/DC on YouTube" to "AC/DC", "Play Adele on YouTube" to "Adele",
                "please search YouTube for rock & roll please" to "rock & roll", "search YouTube for \"lofi\" beats" to "\\\"lofi\\\" beats",
                "search YouTube for C# basics" to "C# basics", "look up salt and pepper chicken on YouTube" to "salt and pepper chicken"),
            AppLinks.GOOGLE to mapOf("ابحث في قوقل عن أرخص رحلة لدبي" to "أرخص رحلة لدبي", "دور في جوجل عن موعد المباراة" to "موعد المباراة",
                "search Google for cheap flights to Dubai" to "cheap flights to Dubai"),
            AppLinks.MAPS to mapOf("ابحث في الخرائط عن مطعم بخاري" to "مطعم بخاري", "search Google Maps for sushi" to "sushi", "وين أقرب صيدلية" to "صيدلية",
                "وين أقرب صيدلية؟" to "صيدلية", "أقرب محطة بنزين" to "محطة بنزين", "وين فيه صيدلية قريبة مني" to "صيدلية", "ودني لأقرب مستشفى" to "مستشفى",
                "أبي أقرب مطعم بيتزا" to "مطعم بيتزا", "find a pharmacy near me" to "pharmacy", "Where's the nearest gas station?" to "gas station",
                "where is the closest ATM" to "ATM", "coffee shops nearby" to "coffee shops", "navigate to the nearest hospital" to "hospital"),
            AppLinks.STORE to mapOf("search Google Play for chess" to "chess", "ابحث في قوقل بلاي عن شطرنج" to "شطرنج"),
            AppLinks.X to mapOf("ابحث في تويتر عن الهلال" to "الهلال", "search for Riyadh Season on X" to "Riyadh Season"),
            AppLinks.SPOTIFY to mapOf("شغل فيروز في سبوتيفاي" to "فيروز", "play Fairuz on Spotify" to "Fairuz"),
        )) for ((text, words) in texts) {
            assertEquals(text, search(app, words), command(text))
            val parsed = Lines.parse(command(text)!!)
            assertEquals(text, app to words.replace("\\", ""), parsed.with to parsed.text)
        }
    }

    @Test fun routesRunLocallyAndCarryOnlyAStatedMode() {
        for ((text, line) in mapOf(
            "ودني المطار" to "route \"المطار\"", "ودّني للمطار." to "route \"المطار\"", "ودني إلى برج المملكة" to "route \"برج المملكة\"",
            "وديني الرياض بارك الحين" to "route \"الرياض بارك\"", "ودني لجدة" to "route \"جده\"", "طريق المطار" to "route \"المطار\"",
            "الطريق إلى الدرعية" to "route \"الدرعية\"", "عطني الطريق للرياض بارك" to "route \"الرياض بارك\"", "ودني المسجد مشي" to "route \"المسجد\" walk",
            "ودني المطار بالسيارة" to "route \"المطار\" drive", "navigate to Riyadh Park" to "route \"Riyadh Park\"",
            "Get directions to King Fahd Library" to "route \"King Fahd Library\"", "walking directions to Riyadh Park" to "route \"Riyadh Park\" walk",
            "navigate to Riyadh Park on foot" to "route \"Riyadh Park\" walk", "drive to Jeddah" to "route \"Jeddah\" drive", "navigate to King's Mall" to "route \"King's Mall\"",
        )) {
            assertEquals(text, line, command(text))
            Lines.parse(line)
        }
    }

    @Test fun anythingElseGoesToTheModel() {
        for (text in listOf(
            // a second task
            "ابحث في يوتيوب عن سورة الكهف وارسلها لمحمد", "ابحث في يوتيوب عن سورة الكهف وشغل أول فيديو", "ابحث في يوتيوب عن الكهف ثم شغلها",
            "ابحث في قوقل عن الطقس وقل لي", "دور سورة الكهف وافتحها في اليوتيوب", "search YouTube for Adele and play the first one",
            "search YouTube for Adele and then send it to Sara", "search Google for the weather and tell me", "search YouTube for Adele, then stop",
            "navigate to Riyadh Park and call Sara", "ودني المطار وارسل موقعي لأحمد", "ودني المطار والفندق", "search YouTube for Adele\nopen WhatsApp",
            "search YouTube for Adele. Open WhatsApp", "search YouTube for Adele open the first result",
            // a correction or a choice
            "ابحث في يوتيوب عن الكهف لا مريم", "ابحث في يوتيوب عن الكهف لا قصدي مريم", "ابحث في يوتيوب عن الكهف أو مريم", "search YouTube for Adele no Drake",
            "search YouTube for Adele I mean Drake", "navigate to Jeddah actually Riyadh", "ودني المطار لا الفندق", "ابحث في يوتيوب عن الكهف بدال مريم",
            // pointers and the open app
            "ابحث في يوتيوب عن هذا", "search YouTube for this song", "search YouTube for it", "دور اللي قلت لك في يوتيوب", "ودني هناك", "navigate to there",
            "ودني للإعدادات", "ودني لليوتيوب", "ودني واتساب", "ودني المصحف", "ودني الصفحة الثانية", "ودني فوق", "navigate to settings", "navigate to the next page", "navigate to example.com",
            "شغل الترجمة في يوتيوب", "شغل الفيديو في يوتيوب", "شغل الوضع الداكن في يوتيوب", "play the video on YouTube", "play it on YouTube",
            // unclear places and trips
            "ودني البيت", "ودني بيت محمد", "navigate to work", "navigate to my car", "ودني لبنان مول", "طريق الملك فهد", "ودني من المطار إلى الفندق",
            "navigate from Jeddah to Makkah", "navigate to Jeddah via Taif", "navigate to Riyadh Park by bus", "ودني المطار بكرة", "navigate to Jeddah tomorrow",
            "take me to Jeddah", "وصلني طلب", "خذني معك", "وين أقرب موعد", "وين أقرب مباراة", "where is the nearest exit in this app", "find a friend near me",
            // questions, denials, unfinished or missing words
            "ابحث في يوتيوب عن الكهف؟", "ودني المطار؟", "how do I search YouTube for Adele", "كيف أبحث في يوتيوب عن الكهف", "لا تبحث في يوتيوب عن الكهف",
            "don't search YouTube for Adele", "ابحث في يوتيوب", "ابحث في يوتيوب عن", "ابحث في يوتيوب عن سورة الكهف و", "search YouTube for", "search YouTube for the",
            "ابحث عن سورة الكهف", "search for Adele", "شغل سورة الكهف", "play Adele", "navigate to", "ودني", "طريق", "أقرب",
            // apps that are unknown, or that may play at once
            "ابحث في واتساب عن محمد", "search WhatsApp for Sara", "ابحث في جيميل عن الفاتورة", "ابحث في سبوتيفاي عن فيروز", "search Spotify for Fairuz",
            "شغل فيروز في انغامي", "ابحث في نون عن سماعة", "search the web for news",
            "search YouTube for https://a.example", "search YouTube for ${"word ".repeat(13)}", "search YouTube for ${"a".repeat(120)}",
        )) assertNull(text, command(text))
    }

    @Test fun missingAppsAndGuideModeLeaveItToTheModel() {
        val few = AppNames(listOf("WhatsApp" to "com.whatsapp"))
        for (text in listOf("ابحث في يوتيوب عن الكهف", "search YouTube for Adele", "ودني المطار", "navigate to Jeddah", "وين أقرب صيدلية",
            "find a pharmacy near me", "play Fairuz on Spotify", "search for Riyadh on X")) {
            assertNull(text, command(text, few))
            assertNull(text, command(text, AppNames.NONE))
            assertNotNull(text, command(text))
            assertNull(text, QuickRequest.command(text, guide = true, apps))
        }
        assertEquals("a browser is always there", search(AppLinks.GOOGLE, "news"), command("search Google for news", few))
    }

    @Test fun pausesAndTrailingCorrectionsAskInstead() {
        for (text in listOf("ابحث في يوتيوب عن سورة الكهف", "ودني المطار", "وين أقرب صيدلية", "search YouTube for Adele", "navigate to Jeddah")) {
            for (end in listOf("…", "...", " لا قصدي", "، لا، قصدي…", " no I meant")) {
                val request = SpeechDraft.Prepared(text + end).withApps(apps)
                assertNull(text + end, request.command)
                assertTrue(text + end, request.unfinished)
            }
        }
        val draft = SpeechDraft { 0L }
        draft.partial("ابحث في قوقل عن سورة")
        assertEquals(search(AppLinks.GOOGLE, "سورة الكهف"), draft.finish("ابحث في قوقل عن سورة الكهف")!!.request.withApps(apps).command)
    }

    // ---- what is said afterwards ----

    @Test fun repliesNeverClaimMoreThanWasChecked() {
        for (english in listOf(true, false)) {
            fun said(line: String, receipt: String) = LocalReply.done(line, receipt, english)!!
            val results = said("search \"a\" \"b\"", AppLinks.results("YouTube"))
            assertEquals(if (english) "Results are open in YouTube." else "فتحت لك النتائج في YouTube.", results)
            assertTrue(said("search \"a\" \"b\"", AppLinks.asked("Spotify")).contains(if (english) "can't confirm" else "ما أقدر أتأكد"))
            assertTrue(said("route \"b\"", AppLinks.directions("Maps")).contains(if (english) "Start when" else "ابدأ متى"))
            for (why in listOf("Maps ${AppLinks.NOT_INSTALLED}", "Gmail ${AppLinks.NO_SEARCH}", "Maps ${AppLinks.NOT_IN_FRONT}. Inspect the screen", PhoneControl.LOCKED))
                assertNotNull(why, LocalReply.failed("route \"b\"", "route \"b\": $why", english))
        }
        assertNull(AppLinks.said("opened YouTube"))
    }

    @Test fun resultsAreOnlyClaimedWhenTheirWordsAreOnThePage() {
        for ((words, page) in listOf("pizza near me" to "Pizza Hut\nOpen now", "restaurant" to "12 restaurants", "مطاعم الرياض" to "أفضل المطاعم",
            "المطار" to "طريق مطار الملك", "سورة الكهف" to "سوره الكهف كامله", "a b" to "plan b", "قهوة" to "والقهوة المختصة")) assertTrue(words, AppLinks.shows(words, page))
        for ((words, page) in listOf("pizza" to "Make it your map\nSkip", "spotify" to "Sign in to find the latest apps", "how to fix the tap" to "Here is how to use the app",
            "pizza" to "https://www.google.com/search?q=pizza", "pizza" to "google.com/search?q=pizza&c=1", "art" to "Start", "مطعم في جدة" to "سجل الدخول في التطبيق", "pizza" to ""))
            assertFalse("$words / $page", AppLinks.shows(words, page))
        for (what in listOf(AppLinks.RESULTS, AppLinks.DIRECTIONS)) {
            val receipt = AppLinks.unseen("Maps", what)
            assertTrue(receipt, AppLinks.unseen(receipt))
            assertTrue(AppLinks.said(receipt)!!.en.contains("can't see the $what yet"))
        }
        assertFalse(AppLinks.unseen(AppLinks.results("Maps")) || AppLinks.unseen(AppLinks.directions("Maps")))
    }
}
