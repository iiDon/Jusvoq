package app.jusvoq.android

import org.junit.Assert.*
import org.junit.Test

/** Issue #75. When another reading of a sentence is better than the first. */
class HeardRightTest {
    private val apps = AppNames(listOf("WhatsApp" to "com.whatsapp", "YouTube" to "com.google.android.youtube", "Snapchat" to "com.snapchat.android",
        "خرائط Google" to "com.google.android.apps.maps", "Clock" to "com.sec.android.app.clockpackage", "My Bank" to "com.example.bank", "Dating" to "com.example.dating"))

    // ---- another reading ----

    private fun choose(vararg readings: String, scores: FloatArray? = null, busy: Boolean = false) = OtherHearing.choose(readings.toList(), scores, apps, busy)

    @Test fun aReadingThatIsARequestReplacesOneLetterOrTheLostWord() {
        for ((first, other) in listOf("طغي الواي فاي" to "طفي الواي فاي", "ممكن تطغي الواي فاي" to "ممكن تطفي الواي فاي", "افتح إعدادات الواي" to "افتح إعدادات الواي فاي", "طق الكشاف" to "طف الكشاف",
            "turn off bluetooch" to "turn off bluetooth")) {
            assertEquals(other, choose(first, "شي ثاني", other))
            assertEquals("the recognizer doubts it", first, choose(first, other, scores = floatArrayOf(0.9f, 0.2f)))
            assertEquals("no confidence given", other, choose(first, other, scores = floatArrayOf(-1f, -1f)))
        }
    }

    @Test fun stopCountsOnlyWhileSomethingRuns() {
        assertEquals("وقف", choose("وقت", "وقف", busy = true))
        assertEquals("وقت", choose("وقت", "وقف"))
    }

    @Test fun theFirstReadingStaysWheneverThereIsADoubt() {
        for (readings in listOf(
            listOf("شغل الواي فاي", "طفي الواي فاي"), // a request already
            listOf("كلم محمد", "طف الواي فاي"), listOf("طغي الضوء", "طفي الصوت"), // more than one word or letter
            listOf("اتصل على محمود", "اتصل على محمد"), listOf("حط موقت عشر دقايق للرز", "حط موقت عشر دقايق"), // never calls or timers
            listOf("turn of the wifi", "turn on the wifi"), listOf("turn of the wifi", "turn off the wifi"), // may mean either
            listOf("ودني مكة", "ودني مكه"), listOf("كم ساعه", "كم الساعة"), listOf("افتح الباب", "افتح الواتساب"),
        )) assertEquals(readings[0], choose(*readings.toTypedArray()))
        assertNull(choose())
        assertEquals("", choose("", "طف الواي فاي"))
        assertEquals("one that only goes back is not worth a guess", "ارجغ", choose("ارجغ", "ارجف", "ارجع"))
    }

    // ---- the early request ----

    @Test fun aTimeThatIsStillBeingSaidIsOnlyABeginning() {
        for (words in listOf("حط منبه الساعة ثمان", "حط منبه الساعة ثمان الا ربع", "صحيني الساعة ست ونص", "ممكن تحط لي مؤقت خمسة وعشرين", "حط مؤقت", "set a timer for twenty", "wake me up at 7:30", "set an alarm for seven"))
            assertTrue(words, NumberRequest.begins(QuickRequest.normalized(words)))
        for (words in listOf("حط منبه للدوام", "حط مؤقت للرز عشر", "ذكرني الساعة ثمان", "كم باقي على المؤقت", "set a timer for the pasta", "وين المنبه", "open the clock"))
            assertFalse(words, NumberRequest.begins(QuickRequest.normalized(words)))
    }
}
