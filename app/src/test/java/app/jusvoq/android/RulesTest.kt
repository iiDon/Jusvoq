package app.jusvoq.android

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class RulesTest {
    @Test fun onlyTiesAtTheStrongestTierAreAmbiguous() {
        val rows = listOf("Open settings", "More settings", "Settings menu", "Settings page")
        assertEquals(2, Rules.pick("settings", rows.take(3)))
        assertNull(Rules.pick("settings", rows))
        assertEquals(4, Rules.pick("settings", rows + "SETTINGS" + "Settings tab"))
        assertNull(Rules.pick("اعدادات", listOf("إعْدادات", "آعدادات", "اعدادات اللغة")))
    }

    @Test fun moneyAndDeletionNeedApproval() {
        for (l in listOf("Pay now", "Delete", "حذف", "إلغاء التثبيت", "ادفع الآن", "التحويل", "Place order")) {
            assertTrue(l, Rules.needsConfirm(l, ""))
        }
    }

    @Test fun ordinaryButtonsDoNot() {
        for (l in listOf("Display", "Send", "إرسال", "Search", "حول الهاتف", "Payload", "")) {
            assertFalse(l, Rules.needsConfirm(l, "hello"))
        }
    }

    @Test fun aRefusalOrAPageNameAsTheWholeLabelDoesNot() {
        for (l in listOf("Don't allow", "Don’t allow", "DON'T ALLOW", "Deny", "عدم السماح", "رفض", "لا تسمح", "Payment methods", "طرق الدفع")) {
            for (screen in listOf("", "Total 12", "المبلغ 500 ر.س")) assertEquals(l, Rules.Ask.NOTHING, Rules.ask(listOf(l), screen))
        }
    }

    @Test fun anythingAroundThoseLabelsStillNeedsApproval() {
        for (l in listOf("Allow", "Always allow", "السماح", "سماح", "Pay now", "ادفع الآن", "الدفع", "Don't allow ads, allow the rest",
            "Don't allow · Pay now", "عدم السماح بالحذف", "طرق الدفع · ادفع الآن", "Deny and delete", "Payment methods: pay now")) {
            assertTrue(l, Rules.needsConfirm(l, ""))
        }
        // The action's own name still counts beside a harmless element.
        assertEquals(Rules.Ask.CONFIRM, Rules.ask(listOf("Payment methods", "Delete"), ""))
        assertTrue(Rules.needsConfirm("Continue", "Payment methods\nTotal 12"))
    }

    @Test fun plainConfirmOnAMoneyScreenNeedsApproval() {
        assertTrue(Rules.needsConfirm("تأكيد", "المبلغ 500 ر.س"))
        assertTrue(Rules.needsConfirm("Continue", "Total 12"))
        assertFalse(Rules.needsConfirm("تأكيد", "اختر اللغة"))
    }

    @Test fun ambiguousNamesAreNotGuessed() {
        assertNull(Rules.pick("أحمد", listOf("احمد علي", "احمد سعد")))
        assertEquals(1, Rules.pick("أحمد", listOf("احمد علي", "احمد")))
        assertEquals(-1, Rules.pick("نورة", listOf("احمد")))
        assertEquals(0, Rules.pick("internet", listOf("Network & internet")))
        assertEquals(-1, Rules.pick("internet", listOf("Network & internet"), loose = false))
    }

    @Test fun sendingIsRecognised() {
        for (l in listOf("Send", "إرسال", "Post")) assertTrue(l, Rules.isSend(l))
        for (l in listOf("Sender", "Search", "Postpone", "الرسائل")) assertFalse(l, Rules.isSend(l))
    }

    @Test fun readsActLines() {
        assertEquals(Command("click", Target.Named("Send now")), Lines.parse("click @\"Send now\""))
        assertEquals(Command("click", Target.Ref(12)), Lines.parse("tap #12"))
        assertEquals(Command("type", Target.Ref(3), text = "قال \"هلا\"", enter = true), Lines.parse("type #3 \"قال \\\"هلا\\\"\" enter"))
        assertEquals(Command("open", text = "WhatsApp"), Lines.parse("open WhatsApp"))
        assertEquals(Command("scroll", Target.Ref(9), text = "up"), Lines.parse("scroll up #9"))
    }

    @Test fun readsDrawLines() {
        assertEquals("أبشر هنا", Call.plain("<Steps><Step title=\"x\">أبشر </Step> هنا </Ste"))
        assertEquals(450L, Lines.parse("alarm 07:30 \"دوام\"").ms)
        assertEquals(300L, Lines.parse("timer 300").ms)
        assertTrue(runCatching { Lines.parse("alarm 25:00") }.exceptionOrNull() is BadLine)
        assertEquals("الشاشة", Lines.parse("circle #4 icon \"الشاشة\" color=red").ink!!.text)
        assertTrue(Lines.parse("circle #4 icon").ink!!.icon)
        // A 400x80 row: grey disc at 20..60, then text-like strokes.
        val px = IntArray(400 * 80) { 0xFFFFFF }
        for (y in 20 until 60) for (x in 20 until 60) if ((x - 40) * (x - 40) + (y - 40) * (y - 40) < 400) px[y * 400 + x] = 0x335577
        for (y in 30 until 50) for (x in 90 until 300 step 6) px[y * 400 + x] = 0
        val b = Icons.blob(px, 400, 80, 2f)!!
        assertTrue(b.toList().zip(listOf(20, 20, 60, 60)).all { (p, q) -> kotlin.math.abs(p - q) <= 2 })
        val a = Lines.parse("arrow #4 \"هنا\" @first color=red keep").ink!!
        assertEquals(listOf(Target.Ref(4)), a.places)
        assertEquals("first", a.id)
        assertTrue(a.keep)
        assertEquals(listOf(Target.At(10, 20), Target.At(30, 40)), Lines.parse("arrow 10 20 30 40").ink!!.places)
        assertEquals(listOf(2), Lines.parse("step 2 @\"Wi-Fi\" \"اضغط\"").ink!!.nums)
        assertEquals(listOf(5, 5, -5, 5), Lines.parse("pen 100 100 5 5 -5 5 blue").ink!!.nums)
        assertEquals("a\nb", Lines.parse("answer \"a\\nb\"").ink!!.text)
        assertFalse(Lines.parse("box #1").acts)
    }

    @Test fun badLinesAreRefused() {
        for (l in listOf("click", "click 2000 5", "press f1", "dance", "type #1", "box 10 10", "label #1", "say \"x",
            "label #1 \"Enter your password\"", "card #1 \"اكتب كلمة المرور هنا\"")) {
            assertThrows(l, BadLine::class.java) { Lines.parse(l) }
        }
    }

    @Test fun dangerousLinksAreRefused() {
        assertTrue(Rules.urlAllowed("whatsapp://send?phone=1"))
        for (u in listOf("intent://x", "file:///x", "javascript:1", "content://x", "x")) assertFalse(u, Rules.urlAllowed(u))
    }

    @Test fun readsAndWritesTheWireFormat() {
        val m = LiveProtocol.parse("""{"toolCall":{"functionCalls":[{"id":"a","name":"act","args":{"actions":[]}}]}}""")
        assertEquals("act", m.calls.single().name)
        assertTrue(LiveProtocol.parse("""{"serverContent":{"interrupted":true}}""").interrupted)
        assertNull(LiveProtocol.parse("""{"sessionResumptionUpdate":{"newHandle":"","resumable":false}}""").handle)
        val s = JSONObject(LiveProtocol.setup(Prefs.DEFAULT_MODEL, "hi", JSONArray("""[{"name":"act"}]"""), "MINIMAL", "h")).getJSONObject("setup")
        assertEquals("models/gemini-live-1", s.getString("model"))
        assertEquals("BLOCKING", s.getJSONArray("tools").getJSONObject(0).getJSONArray("functionDeclarations").getJSONObject(0).getString("behavior"))
        assertEquals("h", s.getJSONObject("sessionResumption").getString("handle"))
    }

    @Test fun cutsSpeechIntoSentences() {
        fun sound(level: Int) = ByteArray(1280).also { b ->
            for (i in 0 until 640) { b[i * 2] = level.toByte(); b[i * 2 + 1] = (level shr 8).toByte() }
        }
        val got = ArrayList<Int>()
        val ears = Ears { got += it.size / 1280 }
        fun say(level: Int, times: Int) = repeat(times) { ears.hear(sound(level)) }
        say(80, 50); say(3000, 25)
        say(80, 12) // a breath in the middle does not split it
        say(3000, 25); say(80, 60)
        say(3000, 3) // a knock is not a sentence
        say(80, 60)
        assertEquals(1, got.size)
        assertTrue(got[0] in 80..100)
    }
}
