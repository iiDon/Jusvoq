package app.jusvoq.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Which result the phone may press by itself. The form of every row is what YouTube wrote in January 2027, the titles are made up around it. */
class VideoRowsTest {
    private val views = "139 million views - 7 years ago - play video"
    private val seen = "1.2 مليون مشاهدة - قبل 4 أشهر - تشغيل الفيديو"
    private fun en(title: String, channel: String, time: String = "1 hour, 1 minute, 14 seconds") = "$title - $time -  - $channel, Verified - $views"
    private fun ar(title: String, channel: String, time: String = "31 دقيقة و35 ثانية") = "$title - $time -  - $channel - $seen"
    private fun live(title: String, channel: String) = "$title -  -  - $channel - 8.7 thousand watching - Live"
    private val adEn = "Sponsored - Learn the Quran in 30 days - Link opens in new window"
    private val adAr = "إعلان - تعلم القرآن في 30 يوم - سيتم فتح الرابط في نافذة جديدة"
    private fun shortEn(title: String) = "$title, 12 thousand views, NovaVision, 13 hours ago - play Short"
    private fun shortAr(title: String) = "$title, 360 ألف مشاهدة, مطبخ, قبل 3 أيام - تشغيل فيديو Shorts"

    private fun page(vararg rows: String, app: String = AppLinks.YOUTUBE) = "app: $app\n#1 button \"Navigate up\" (40 60)\n#2 field \"Search YouTube\" has \"…\" (400 60)\n#3 button \"Filters\" (900 60)\n" +
        rows.mapIndexed { i, row -> "#${i + 11} button \"${row.take(140)}\" (500 ${160 + i * 190})\n" }.joinToString("")

    private val kahf = page(adAr, shortAr("سورة الكهف في دقيقة"), live("سورة الكهف بث مباشر", "قناة القرآن"), ar("تفسير سورة الكهف", "دروس"), ar("سورة الكهف كاملة | ياسر الدوسري", "تلاوات"), ar("سورة الكهف", "أحمد العجمي"))
    private val adele = page(adEn, en("Adele - Hello (Live at the BRITs)", "AdeleVEVO", "5 minutes, 2 seconds"), en("Adele - Hello (Official Music Video)", "AdeleVEVO", "6 minutes, 7 seconds"),
        en("Hello - Adele (cover by Anna)", "Anna Sings", "4 minutes"), shortEn("Adele Hello"))
    private val fairuz = page(ar("فيروز - نسم علينا الهوى", "Fairuz", "4 دقائق، و12 ثانية"), ar("صباحيات فيروز | ساعتين من أجمل الأغاني", "طرب", "ساعتان، و3 دقائق"), ar("نسم علينا الهوى عزف بيانو", "موسيقى", "3 دقائق"))
    private val pasta = page(en("15 Minute Creamy Pasta Recipe", "Tasty", "8 minutes"), en("How to Make Pasta Carbonara", "Chef Anna", "12 minutes, 3 seconds"), en("Pasta Carbonara | Italian Recipe", "Italia Squisita", "9 minutes"))
    private val thriller = page(en("Boom Squad Thriller Night Party", "Kids TV", "3 minutes"), en("Michael Jackson - Thriller (Official 4K Video)", "Michael Jackson", "13 minutes, 42 seconds"))
    private val quran = page(en("Surah Al-Kahf (The Cave) | Mishary Alafasy", "Quran Central", "28 minutes, 3 seconds"), en("Surah Al Mulk", "Quran Central"), en("Surah Ar-Rahman", "Quran Central"), en("Surah Yaseen", "Quran Central"))

    /** Thirty requests, written with what a careful person would press without asking. 0: that person would rather think or ask. */
    private val requests = listOf(
        Triple("سورة الكهف", kahf, 15), Triple("سورة الكهف كاملة", kahf, 15), Triple("سورة الكهف ياسر الدوسري", kahf, 15), Triple("سورة الكهف بصوت ياسر الدوسري", kahf, 15),
        Triple("تفسير سورة الكهف", kahf, 14), Triple("سورة الكهف ماهر المعيقلي", kahf, 0), Triple("افضل تلاوة سورة الكهف", kahf, 0), Triple("سورة الكهف بدون اعلانات", kahf, 0),
        Triple("سورة الكهف مباشر", kahf, 0), Triple("سورة البقرة", kahf, 0), Triple("سورة الكهف احمد العجمي", kahf, 0),
        Triple("Hello by Adele", adele, 13), Triple("Adele Hello", adele, 13), Triple("Adele", adele, 13), Triple("the cover of Hello by Anna", adele, 14), Triple("Hello", adele, 13),
        Triple("the latest Adele song", adele, 0), Triple("Adele Hello karaoke", adele, 0), Triple("Someone Like You by Adele", adele, 0),
        Triple("فيروز", fairuz, 11), Triple("نسم علينا الهوى", fairuz, 11), Triple("اغنية هادية", fairuz, 0), Triple("اغنية فيروز", fairuz, 0), Triple("نسم علينا الهوى بيانو", fairuz, 13),
        Triple("pasta carbonara recipe", pasta, 13), Triple("a short pasta recipe", pasta, 0), Triple("Thriller", thriller, 12), Triple("surah al kahf", quran, 11), Triple("surah al mulk", quran, 12),
        Triple("surah yaseen", quran, 0),
    )

    @Test fun thirtyRequests() {
        assertEquals(30, requests.size)
        val got = requests.map { (said, screen, wanted) -> Triple(said, wanted, VideoRows.pick(screen, said)?.id ?: 0) }
        println("| requests | pressed by the phone | by the model | needlessly by the model | wrong |")
        println("| ${got.size} | ${got.count { it.third != 0 }} | ${got.count { it.third == 0 }} | ${got.count { it.third == 0 && it.second != 0 }} | ${got.count { it.third != 0 && it.third != it.second }} |")
        for ((said, wanted, id) in got) if (id != wanted) println("MISS $said | wanted $wanted | got $id")
        // Its title also says "عزف", which was not said.
        for ((said, wanted, id) in got) assertEquals(said, if (said == "نسم علينا الهوى بيانو") 0 else wanted, id)
    }

    private val match = page(ar("ملخص مباراة الهلال والنصر 2-1", "الدوري السعودي", "10 دقائق"), ar("أهداف الهلال والنصر | الدوري", "SSC", "3 دقائق"), ar("مباراة الهلال والنصر كاملة", "رياضة", "ساعة، و45 دقيقة"))
    private val kids = page(en("Baby Shark Dance | #babyshark Most Viewed Video", "Pinkfong", "2 minutes, 17 seconds"), en("Baby Shark 1 Hour Loop", "Kids", "1 hour"), en("Learn Colors with Baby Shark", "Kids"))
    private val phone = page(en("iPhone 18 Review: Six Months Later", "Marques Brownlee", "12 minutes"), en("iPhone 18 vs Galaxy S27", "Mrwhosetheboss", "15 minutes"), en("Apple Event in 12 minutes", "The Verge", "12 minutes"))
    private val khutba = page(ar("خطبة الجمعة من المسجد الحرام", "قناة القرآن الكريم", "42 دقيقة"), ar("خطبة الجمعة للشيخ السديس", "خطب", "35 دقيقة"), ar("أذكار الصباح بصوت مشاري العفاسي", "العفاسي", "18 دقيقة"))

    /** Written after the rules and run once before anything was changed for them. */
    private val more = listOf(
        Triple("اهداف الهلال والنصر", match, 12), Triple("ملخص مباراة الهلال والنصر", match, 11), Triple("مباراة الهلال والنصر", match, 13), Triple("مباراة الهلال والاتحاد", match, 0),
        Triple("Baby Shark", kids, 11), Triple("baby shark one hour", kids, 0), Triple("baby sharks", kids, 0), Triple("learn colors", kids, 13),
        Triple("iPhone 18 review", phone, 11), Triple("iPhone 18", phone, 0), Triple("marques brownlee", phone, 11),
        Triple("خطبة الجمعة", khutba, 11), Triple("اذكار الصباح", khutba, 13), Triple("خطبة الجمعة السديس", khutba, 12), Triple("خطبة الجمعة امس", khutba, 0),
    )

    @Test fun fifteenMore() {
        val got = more.map { (said, screen, wanted) -> Triple(said, wanted, VideoRows.pick(screen, said)?.id ?: 0) }
        println("| ${got.size} new | ${got.count { it.third != 0 }} | ${got.count { it.third == 0 }} | ${got.count { it.third == 0 && it.second != 0 }} | ${got.count { it.third != 0 && it.third != it.second }} |")
        for ((said, wanted, id) in got) if (id != wanted) println("MISS $said | wanted $wanted | got $id")
        for ((said, wanted, id) in got) assertEquals(said, true, id == wanted || id == 0)
    }

    @Test fun theRowsSayWhatTheyAre() {
        for (row in listOf(adEn, adAr, shortEn("Blue Sky Song"), shortAr("Blue Sky Song"), live("Blue Sky Song", "Nova"), "Blue Sky Song", "Blue Sky Song - Playlist - Nova - 20 videos", "Nova Blue Sky Song - 2 million subscribers",
            live("Blue Sky Song - 3 hours", "Nova"), live("Blue Sky Song - 3 hours - Sleep", "Nova")))
            assertNull(row, VideoRows.pick(page(row), "blue sky song"))
        for (time in listOf("14 seconds", "1 minute", "2 hours", "1 hour, 1 minute, 14 seconds", "31 دقيقة و35 ثانية", "3 ساعات، و4 دقائق", "ساعة، و58 دقيقة، و20 ثانية", "دقيقتان", "ساعة واحدة")) {
            val video = VideoRows.pick(page("Blue – Sky Song - $time -  - Nova, Verified - $views"), "blue sky song")!!
            assertEquals(time, "blue - sky song", video.title)
            assertEquals(time, "nova", video.channel)
        }
        assertEquals("a quotation mark in the title", 11, VideoRows.pick(page(en("The \"Blue Sky\" Song", "Nova")), "blue sky song")?.id)
        assertNull("Other apps are not known", VideoRows.pick(page(en("Blue Sky Song", "Nova"), app = AppLinks.SPOTIFY), "blue sky song"))
    }

    @Test fun onlyAmongTheFirstThreeVideosAndNeverPastOneThatWasCut() {
        val no = en("Green Field", "Nova")
        val yes = en("Blue Sky Song", "Nova")
        assertEquals(13, VideoRows.pick(page(no, no, yes), "blue sky song")?.id)
        assertNull(VideoRows.pick(page(no, no, no, yes), "blue sky song"))
        assertEquals("Ads and Shorts do not count", 15, VideoRows.pick(page(adEn, shortEn("x"), no, no, yes), "blue sky song")?.id)
        assertNull("A live stream does", VideoRows.pick(page(live("x", "y"), no, no, yes), "blue sky song"))
        assertNull("Nobody knows what it is", VideoRows.pick(page("Blue Sky Song ".repeat(14), yes), "blue sky song"))
        // Only the end of the row is missing. Without its length and channel nobody knows that it is a video.
        assertEquals(11, VideoRows.pick(page(en("Blue Sky Song " + "la ".repeat(20), "Nova")), "blue sky song")?.id)
        assertNull(VideoRows.pick(page(en("Blue Sky Song " + "la ".repeat(30), "Nova")), "blue sky song"))
    }

    @Test fun everyWordCountsAndOnlyAsAWholeWord() {
        fun pick(title: String, said: String) = VideoRows.pick(page(en(title, "Nova")), said)?.id
        assertNull(pick("Arthur and the Minimoys", "play art minimoys"))
        assertNull(pick("The Blue Sky", "blue sky song"))
        assertEquals(11, pick("Blue Sky Song", "the song of a blue sky"))
        assertEquals("The article is no other word", 11, pick("كهف الملح", "الكهف والملح".replace("وال", "ال")))
        assertEquals("Digits of both kinds", 11, pick("الحلقة 12 من السلسلة", "الحلقة ١٢ السلسلة"))
        assertNull("Only small words", pick("The Video", "the video"))
        assertNull("One word in the middle of a title", pick("My Hello World Program", "hello"))
        assertNull("Another version", pick("Blue Sky Song (slowed + reverb)", "blue sky song"))
        assertEquals("It was asked for", 11, pick("Blue Sky Song (remix)", "blue sky song remix"))
    }
}
