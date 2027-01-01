package app.jusvoq.android

import org.junit.Assert.*
import org.junit.Test

/** Issue #75. Timers and exact volumes that run without a model, and the many sentences that must not. */
class NumberRequestTest {
    private fun command(text: String) = QuickRequest.command(text, false)

    private fun runs(line: String, vararg texts: String) {
        for (text in texts) {
            assertEquals(text, line, command(text))
            assertNull(text, QuickRequest.command(text, guide = true))
            Lines.parse(line)
        }
    }

    private fun model(vararg texts: String) { for (text in texts) assertNull(text, command(text)) }

    @Test fun arabicTimers() {
        runs("timer 300", "حط مؤقت 5 دقايق", "حط مؤقت ٥ دقائق", "حط مؤقت ۵ دقايق", "حطّ لي مؤقت خمس دقائق.", "مؤقت خمس دقايق", "موقت 5دقايق",
            "سوي لي تايمر خمسة دقايق", "شغل المؤقت 5 دقايق", "ضع مؤقتًا لمدة 5 دقائق", "حط مؤقت لخمس دقايق", "حط مؤقت لـ5 دقايق",
            "لو سمحت حط مؤقت 5 دقايق", "حط مؤقت 5 دقايق لو سمحت", "ابدأ مؤقت 5 دقايق", "أبغى مؤقت 5 دقايق")
        runs("timer 600", "مؤقت عشر دقائق", "حط مؤقت 10 دقايق")
        runs("timer 60", "مؤقت دقيقة", "مؤقت دقيقة وحدة", "مؤقت دقيقه واحده")
        runs("timer 120", "مؤقت دقيقتين", "حط مؤقت لدقيقتين", "مؤقت 2 دقيقة")
        runs("timer 660", "مؤقت 11 دقيقة", "مؤقت احدعش دقيقة", "مؤقت إحدى عشرة دقيقة")
        runs("timer 720", "مؤقت اثنعش دقيقة", "مؤقت اثنتا عشرة دقيقة")
        runs("timer 900", "مؤقت ربع ساعة", "مؤقت خمسطعش دقيقة", "مؤقت خمس عشرة دقيقة", "مؤقت خمسة عشر دقيقة")
        runs("timer 1500", "مؤقت خمسة وعشرين دقيقة", "مؤقت خمس و عشرون دقيقة", "مؤقت 25 دقيقة")
        runs("timer 1800", "حط مؤقت نص ساعة", "مؤقت نصف ساعة", "مؤقت لنص ساعة", "مؤقت ثلاثين دقيقة")
        runs("timer 1200", "مؤقت ثلث ساعة")
        runs("timer 2700", "مؤقت ساعة إلا ربع", "مؤقت ثلاثة أرباع ساعة")
        runs("timer 3600", "مؤقت ساعة", "مؤقت ستين دقيقة", "مؤقت ساعة واحدة")
        runs("timer 5400", "مؤقت ساعة ونص", "حط مؤقت ساعة و نصف", "مؤقت ساعة و30 دقيقة", "مؤقت ساعة وثلاثين دقيقة")
        runs("timer 7200", "مؤقت ساعتين")
        runs("timer 8100", "مؤقت ساعتين وربع")
        runs("timer 10800", "مؤقت ثلاث ساعات")
        runs("timer 90", "مؤقت تسعين ثانية", "مؤقت دقيقة ونص", "مؤقت دقيقة وثلاثين ثانية")
        runs("timer 30", "مؤقت 30 ثانية", "مؤقت نص دقيقة")
        runs("timer 3723", "مؤقت ساعة ودقيقتين و3 ثواني")
    }

    @Test fun englishTimers() {
        runs("timer 600", "Set a timer for 10 minutes", "set a timer for ten minutes.", "Set a 10-minute timer", "set a 10 minute timer",
            "10 minute timer", "timer 10 min", "please set a timer for 10 minutes", "set a timer for 10 minutes, please", "start a timer for 10mins")
        runs("timer 90", "timer 90 seconds", "ninety second timer", "set a timer for a minute and a half", "set a timer for 1 minute 30 seconds")
        runs("timer 1500", "set a timer for twenty-five minutes", "set a timer for twenty five minutes")
        runs("timer 5400", "set a timer for an hour and a half", "set an hour and a half timer", "set a timer for one and a half hours",
            "timer for 1 hour and 30 minutes", "set a timer for one hour thirty minutes")
        runs("timer 1800", "set a timer for half an hour", "set a half hour timer", "set a half-hour timer")
        runs("timer 900", "set a timer for a quarter of an hour", "timer quarter of an hour")
        runs("timer 2700", "set a timer for three quarters of an hour")
        runs("timer 3600", "set a timer for an hour", "set an hour timer", "one hour timer")
        runs("timer 60", "set a timer for a minute", "set a one-minute timer")
        runs("timer 150", "set a timer for two and a half minutes")
    }

    @Test fun everyNumberFromOneToSixtyWorksInBothLanguages() {
        val en = listOf("one", "two", "three", "four", "five", "six", "seven", "eight", "nine")
        val ar = listOf("واحد", "اثنين", "ثلاثة", "أربعة", "خمسة", "ستة", "سبعة", "ثمانية", "تسعة")
        val teensEn = "ten eleven twelve thirteen fourteen fifteen sixteen seventeen eighteen nineteen".split(" ")
        val teensAr = "عشرة احدعش اثنعش ثلطعش اربعطعش خمسطعش ستطعش سبعطعش ثمنطعش تسعطعش".split(" ")
        val tensEn = "twenty thirty forty fifty sixty".split(" ")
        val tensAr = "عشرين ثلاثين أربعين خمسين ستين".split(" ")
        for (n in 1..60) {
            val (e, a) = when {
                n < 10 -> en[n - 1] to ar[n - 1]
                n < 20 -> teensEn[n - 10] to teensAr[n - 10]
                n % 10 == 0 -> tensEn[n / 10 - 2] to tensAr[n / 10 - 2]
                else -> "${tensEn[n / 10 - 2]} ${en[n % 10 - 1]}" to "${ar[n % 10 - 1]} و${tensAr[n / 10 - 2]}"
            }
            runs("timer ${n * 60}", "set a timer for $e minutes", "set a timer for $n minutes", "مؤقت $a دقيقة", "مؤقت $n دقيقة")
            if (n > 10) runs("volume $n", "set the volume to $e", "خل الصوت $a", "خل الصوت $n")
        }
    }

    @Test fun timerLimits() {
        runs("timer 86400", "set a timer for 24 hours", "مؤقت 86400 ثانية", "مؤقت 24 ساعة")
        runs("timer 1", "set a timer for 1 second", "مؤقت ثانية واحدة")
        assertEquals(86_400L, Lines.parse("timer 86400").ms)
        for (line in listOf("timer 0", "timer 86401", "timer NaN", "timer -5", "timer x")) assertThrows(line, BadLine::class.java) { Lines.parse(line) }
        model("set a timer for 25 hours", "مؤقت 25 ساعة", "timer 86401 seconds", "timer 0 minutes", "مؤقت صفر دقيقة", "timer 24 hours 1 second",
            "timer 99999 hours", "timer 9999999999 seconds", "timer -5 minutes")
    }

    @Test fun unclearNamedOrLongerTimersStayWithTheModel() {
        model(
            // no number, no unit, or more than one meaning
            "مؤقت", "حط مؤقت", "timer", "set a timer", "حط مؤقت 5", "set a timer for 10", "set a timer for minutes", "مؤقت دقايق", "مؤقت كم دقيقة",
            "set a timer for a few minutes", "set a timer for a couple of minutes", "مؤقت ثانية", "حط مؤقت ثاني", "set a second timer", "حط مؤقت مرة ثانية",
            "مؤقت خمس عشر دقايق", "مؤقت 5 10 دقايق", "set a timer for 5-10 minutes", "set a timer for five ten minutes", "مؤقت 1.5 ساعة",
            "set a timer for 1.5 hours", "set a timer for 1:30", "مؤقت ساعة وخمس", "مؤقت ساعة و20", "مؤقت ساعة 10 دقايق", "مؤقت 5 دقيقتين",
            "set a timer for an hour ten minutes", "مؤقت ساعة إلا خمس", "timer 1 hour 90 minutes", "مؤقت ساعة واحد وعشرين دقيقة", "timer 30 seconds and a half",
            // a name, a second task, a condition
            "حط مؤقت 5 دقايق للبيض", "حط مؤقت الرز 5 دقايق", "set a 5 minute timer for eggs", "set an egg timer for 5 minutes",
            "set a timer for 5 minutes called pasta", "حط مؤقت 5 دقايق وشغل الكشاف", "set a timer for 5 minutes and turn on the flashlight",
            "حط مؤقت 5 دقايق بعدين", "حط مؤقت 5 دقايق بعد الصلاة", "set a timer for 5 minutes and", "مؤقتين 5 دقايق", "set two five minute timers",
            // questions, negations, other timer requests
            "حط مؤقت 5 دقايق؟", "set a timer for 5 minutes?", "لا تحط مؤقت 5 دقايق", "don't set a timer for 5 minutes", "ليش مؤقت 5 دقايق",
            "how do I set a timer for 5 minutes", "وقف مؤقت 5 دقايق", "cancel the 5 minute timer",
            "start the 5 minute timer", "المؤقت 5 دقايق", "add 5 minutes to the timer", "ذكرني بعد 5 دقايق", "5 دقايق", "5 minutes",
        )
    }

    @Test fun alarmsBeforeTheFullHour() {
        runs("alarm 07:45", "صحني ثمان الا ربع الصبح", "حط منبه الساعة ثمان إلا ربع الصبح")
        runs("alarm 19:45", "نبهني الساعة ثمان الا ربع الليل")
        runs("alarm 06:50", "صحني سبع الا عشر دقايق الصبح")
        runs("alarm 23:45", "حط منبه اثنعش الا ربع الليل")
        runs("alarm 06:30", "Set an alarm for 6 30 in the morning", "حط منبه الساعة 6 30 الصبح")
        model("set an alarm for 6 5 in the morning", "set an alarm for 6 75 in the morning", "set an alarm for 6 30")
        model("صحني ثمان الا ربع", "صحني ثمان الا الصبح", "حط منبه 7:75 الصبح")
    }

    @Test fun alarmsAndClockTimesStayWithTheModel() = model(
        "حط منبه الساعة 7", "المنبه الساعة 7", "صحني الساعة 7", "حط مؤقت الساعة 7", "مؤقت الساعة سبع", "set an alarm for 7", "wake me up at 7",
        "set a timer for 7 o'clock", "set a timer for 7 pm", "set a timer until 7", "set an alarm for 10 minutes",
    )

    @Test fun exactVolume() {
        runs("volume 50", "خل الصوت 50", "خلي الصوت على خمسين بالمية", "خلّ الصوت ٥٠٪", "خل الصوت %50", "خل الصوت على 50 %", "الصوت على النص",
            "خلي الصوت على النص", "الصوت عالنص", "حط الصوت على خمسين في المئة", "خل صوت الجوال 50", "خل الصوت لـ50", "خل الصوت لخمسين", "الصوت 50",
            "Set the volume to 50 percent", "set volume to 50%", "volume 50", "volume fifty", "set the volume to half", "put the volume at 50 per cent",
            "please set the volume to 50", "set the media volume to 50")
        runs("volume 30", "set the volume to 30 percent", "set the volume to thirty percent", "خل الصوت ثلاثين بالمئة")
        runs("volume 25", "خل الصوت خمسة وعشرين", "set the volume to twenty-five")
        runs("volume 100", "الصوت كامل", "الصوت على الآخر", "خل الصوت على الأخر", "ارفع الصوت للآخر", "علّي الصوت على الآخر", "خل الصوت مية بالمية",
            "Max volume", "full volume", "set the volume to maximum", "set the volume to one hundred percent", "turn the volume all the way up")
        runs("volume 5", "خل الصوت 5 بالمية", "set the volume to 5%", "set the volume to five percent")
        runs("volume 0", "خل الصوت صفر", "set the volume to 0", "volume zero percent")
    }

    @Test fun unclearVolumeStaysWithTheModel() = model(
        "خل الصوت", "الصوت", "volume", "set the volume", "خل الصوت على", "خل الصوت 5", "set the volume to 5", "volume ten", "خل الصوت 101", "volume 101%",
        "volume -5", "set the volume to 200 percent", "خل الصوت 50 60", "ارفع الصوت 10", "ارفع الصوت 20 بالمية", "turn the volume up by 20 percent",
        "turn up the volume 20", "lower the volume to 20", "خل صوت المنبه 50", "set the alarm volume to 50", "set the ringer volume to 50",
        "خل الصوت 50 في يوتيوب", "set the volume to 50 in YouTube", "خل الصوت 50 وشغل الموسيقى", "set the volume to 50 and play music",
        "خل الصوت 50؟", "is the volume 50", "volume 50?", "كم الصوت", "لا تخلي الصوت 50", "don't set the volume to 50", "الصوت عالي", "خل الصوت عادي",
        "خل الصوت 50 لا 30", "خل الصوت 50 دقيقة", "set the volume to 50 for 10 minutes", "set the volume to 12.5",
    )

    @Test fun aCorrectionNeverRunsTheFirstNumber() {
        for (text in listOf("حط مؤقت 5 دقايق لا قصدي 10", "حط مؤقت 5 دقايق، لا، قصدي 10 دقايق", "حط مؤقت 5 دقايق لا 10 دقايق", "حط مؤقت 5 لا 10 دقايق",
            "حط مؤقت 5 دقايق 10 دقايق", "حط مؤقت 5 دقايق لا", "حط مؤقت 5 دقايق أقصد 10 دقايق", "set a timer for 5 minutes no I meant 10",
            "set a timer for 5 minutes, no, 10 minutes", "set a timer for 5 no 10 minutes", "set a timer for 5 minutes actually 10 minutes",
            "خل الصوت 50 لا قصدي 30", "set the volume to 50 no I meant 30")) {
            val request = SpeechDraft.Prepared(text)
            assertNull(text, request.command)
            assertFalse(text, request.unfinished)
        }
        for (text in listOf("حط مؤقت 5 دقايق لا قصدي", "حط مؤقت 5 دقايق، لا، قصدي…", "حط مؤقت 5 دقايق…", "حط مؤقت خمس دقايق...", "خل الصوت 50 لا قصدي",
            "set a timer for 5 minutes, no, I meant", "set a timer for 5 minutes…", "set the volume to 50 actually I mean", "max volume...")) {
            val request = SpeechDraft.Prepared(text)
            assertNull(text, request.command)
            assertTrue(text, request.unfinished)
        }
    }

    @Test fun onlyTheFinalWordsCount() {
        val draft = SpeechDraft { 0L }
        draft.partial("حط مؤقت 5 دقايق")
        assertNull(requireNotNull(draft.finish("حط مؤقت 5 دقايق لا قصدي 10")).request.command)
        val longer = SpeechDraft { 0L }
        longer.partial("مؤقت ساعة")
        assertEquals("timer 5400", requireNotNull(longer.finish("مؤقت ساعة ونص")).request.command)
        val cancelled = SpeechDraft { 0L }
        cancelled.partial("max volume")
        cancelled.cancel()
        assertNull(cancelled.finish("max volume"))
    }

    @Test fun guideModeRefusesTheCommandsToo() {
        val guide = AssistancePolicy(guide = true, drawing = true, silent = false, remember = false)
        for (text in listOf("حط مؤقت 5 دقايق", "max volume")) {
            assertNotNull(guide.refusal(Lines.parse(command(text)!!)))
            assertNull(ScrollContext({ 0L }) { null }.begin(SpeechDraft.Prepared(text), guide = true, busy = false))
        }
    }

    @Test fun lengthsFollowTheGrammarOfTheNumber() {
        for ((seconds, words) in mapOf(
            60 to ("1 minute" to "دقيقة"), 120 to ("2 minutes" to "دقيقتين"), 180 to ("3 minutes" to "3 دقايق"),
            600 to ("10 minutes" to "10 دقايق"), 660 to ("11 minutes" to "11 دقيقة"), 1500 to ("25 minutes" to "25 دقيقة"),
            1 to ("1 second" to "ثانية"), 2 to ("2 seconds" to "ثانيتين"), 5 to ("5 seconds" to "5 ثواني"), 45 to ("45 seconds" to "45 ثانية"),
            3600 to ("1 hour" to "ساعة"), 7200 to ("2 hours" to "ساعتين"), 10800 to ("3 hours" to "3 ساعات"), 86400 to ("24 hours" to "24 ساعة"),
            90 to ("1 minute 30 seconds" to "دقيقة و30 ثانية"), 3723 to ("1 hour 2 minutes 3 seconds" to "ساعة ودقيقتين و3 ثواني"),
        )) {
            assertEquals(words.first, LocalReply.length(seconds, english = true))
            assertEquals(words.second, LocalReply.length(seconds, english = false))
        }
    }

    @Test fun theReplySaysOnlyWhatAndroidConfirmed() {
        val receipt = LocalReply.timerReceipt(300)
        assertEquals("gave the clock app a timer of 300 seconds", receipt)
        assertEquals("I gave the clock app a timer for 5 minutes.", LocalReply.done("timer 300", receipt, english = true))
        assertEquals("أرسلت لتطبيق الساعة مؤقت 5 دقايق.", LocalReply.done("timer 300", receipt, english = false))
        val refused = "timer 300: ${PhoneControl.CLOCK_REFUSED}"
        assertEquals("The clock app didn't take it. Set it there by hand.", LocalReply.failed("timer 300", refused, english = true))
        assertEquals("تطبيق الساعة ما قبل الطلب. حطه من التطبيق نفسه.", LocalReply.failed("timer 300", refused, english = false))
        // The phone has few volume steps, so the real level can differ from the wanted one.
        assertEquals("الصوت 53%.", LocalReply.done("volume 50", "media volume is 53%", english = false))
    }
}
