package app.jusvoq.android

import org.junit.Assert.*
import org.junit.Test

/** Issue #75. How long a silence must be for the words heard so far. Every doubt keeps the longest wait. */
class SentenceEndTest {
    private val apps = AppNames(listOf("WhatsApp" to "com.whatsapp", "Telegram" to "org.telegram.messenger"))

    private fun check(silence: Int, vararg words: String) {
        for (w in words) assertEquals(w, silence, SentenceEnd.after(w, apps))
    }

    @Test fun aCompleteLocalRequestNeedsAShortSilence() = check(SentenceEnd.COMPLETE,
        "open WhatsApp", "Turn on the flashlight", "could you open WhatsApp", "stop now", "volume 50 percent", "Open battery settings.", "again",
        "افتح واتساب", "شغل الكشاف", "ممكن تفتح لي الواتساب", "وقف خلاص", "افتح إعدادات البلوتوث", "مرة ثانية")

    /** One word more makes another request: "stop the music", "ساعة ونص", "ارجع للشاشة الرئيسية", "كم الساعة في لندن". */
    @Test fun aRequestThatOftenGoesOnWaitsALittleLonger() = check(SentenceEnd.SETTLED,
        "stop", "go back", "turn up the volume", "set a timer for 5 minutes", "set an alarm for 7 am", "what time is it", "What time is it?",
        "وقف", "ارجع", "ارفع الصوت", "حط مؤقت 5 دقايق", "صحني الساعة 7 الصبح", "كم الساعة", "كم باقي بطارية؟")

    @Test fun otherWordsThatCanStandAloneNeedALittleMore() = check(SentenceEnd.SETTLED,
        "find the brightness slider", "open the last email", "read the first one", "summarize this page",
        "وين ألقى شريط السطوع", "افتح آخر إيميل", "لخص الصفحة", "قول لي ملخص الصفحة")

    @Test fun wordsThatTrailOffKeepTheLongWait() = check(SentenceEnd.OPEN,
        "", "  ", "open WhatsApp and", "go to", "open WhatsApp, no, I meant", "find a cafe in", "open settings...", "open WhatsApp,",
        "turn on the", "open", "pizza", "um", "show me the photos from",
        "افتح واتساب و", "افتح الصور بس", "افتح واتساب، لا، قصدي", "ابحث عن", "دور لي مطعم في", "افتح الإعدادات…", "افتح واتساب،",
        "افتح", "بيتزا", "افتح الصور وبعدين", "ارجع الى")

    @Test fun unfinishedNumbersAndTimersKeepTheLongWait() = check(SentenceEnd.OPEN,
        "set a timer", "set a timer for", "timer for twenty", "set the volume to 5", "wake me up at 7", "set an alarm for tomorrow",
        "حط مؤقت", "حط لي مؤقت خمسة", "الصوت على خمسة", "صحني الساعة 7", "حط منبه بكرة الصبح", "افتح القناة خمسة وعشرين")

    @Test fun aNumberThatCanStillGrowIsNotTreatedAsComplete() = check(SentenceEnd.SETTLED, "set the volume to twenty", "خل الصوت عشرين")

    @Test fun contactsAndDictatedTextKeepTheLongWait() = check(SentenceEnd.OPEN,
        "call Mohammed", "call Abu", "open my WhatsApp chat with Mohammed", "send Mohammed I am late", "write hello there", "text Ahmed I am here",
        "remind me to buy milk",
        "اتصل على محمد", "اتصل بأبو", "افتح محادثة محمد", "ارسل لمحمد اني بتأخر", "افتح واتساب وارسل لمحمد", "اكتب السلام عليكم", "ذكرني اشتري حليب")

    @Test fun guideAndPrivateSessionsRunNothingLocallySoTheyWaitLikeOtherWords() {
        for (w in listOf("open WhatsApp", "افتح واتساب")) {
            assertEquals(SentenceEnd.SETTLED, SentenceEnd.after(w, apps, guide = true))
            assertEquals(SentenceEnd.SETTLED, SentenceEnd.after(w, readOnly = true))
        }
        assertEquals(SentenceEnd.COMPLETE, SentenceEnd.after("وقف خلاص", readOnly = true))
    }

    @Test fun anAppThatIsNotInstalledIsNotAPhoneRequest() = check(SentenceEnd.SETTLED, "open Snapchat", "افتح سناب شات")

    @Test fun searchWordsAndPlacesCanAlwaysTakeOneMore() {
        val some = AppNames(listOf("YouTube" to AppLinks.YOUTUBE, "Maps" to AppLinks.MAPS))
        for (words in listOf("ابحث في يوتيوب عن سورة", "search YouTube for surah", "navigate to Riyadh", "وين أقرب صيدلية")) {
            assertNotNull(words, SpeechDraft.Prepared(words).withApps(some).command)
            assertEquals(words, SentenceEnd.SETTLED, SentenceEnd.after(words, some))
        }
        for (words in listOf("ابحث في يوتيوب عن", "search YouTube for", "navigate to", "search YouTube for the")) assertEquals(words, SentenceEnd.OPEN, SentenceEnd.after(words, some))
    }

    @Test fun theThreeWaitsStayInOrder() {
        assertTrue(SentenceEnd.COMPLETE * 40 in 400..500)
        assertTrue(SentenceEnd.SETTLED * 40 in 700..800)
        assertEquals(1520, SentenceEnd.OPEN * 40)
    }
}
