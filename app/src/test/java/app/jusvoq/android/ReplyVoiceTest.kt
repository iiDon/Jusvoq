package app.jusvoq.android

import org.junit.Assert.*
import org.junit.Test
import java.util.Locale

/** The phone's voice for replies: a good one by default, and never one that sends the reply away unasked. */
class ReplyVoiceTest {
    private fun voice(name: String, tag: String, quality: Int = 300, latency: Int = 200, online: Boolean = false, installed: Boolean = true) =
        PhoneVoice(name, Locale.forLanguageTag(tag), quality, latency, online, installed)

    private fun automatic(vararg all: PhoneVoice, current: String? = null, english: Boolean = false) =
        ReplyVoices.automatic(all.toList(), current, english)?.name

    @Test fun theBestInstalledVoiceIsChosen() {
        assertEquals("good", automatic(voice("robot", "ar-SA", 200), voice("good", "ar-SA", 400), voice("missing", "ar-SA", 500, installed = false),
            voice("english", "en-US", 500), current = "robot"))
    }

    @Test fun theHomeCountryComesFirstThenAnyOther() {
        assertEquals("sa", automatic(voice("eg", "ar-EG", 500), voice("sa", "ar-SA")))
        assertEquals("us", automatic(voice("gb", "en-GB", 500), voice("us", "en-US"), english = true))
        assertEquals("eg", automatic(voice("eg", "ar-EG"), voice("en", "en-US")))
        assertEquals("gb", automatic(voice("ar", "ar-SA"), voice("gb", "en-GB"), english = true))
    }

    @Test fun threeLetterCodesCount() {
        val old = PhoneVoice("old", Locale.Builder().setLanguage("ara").build(), 300, 200)
        assertEquals("old", automatic(old))
        assertNull(automatic(old, english = true))
    }

    @Test fun anOnlineVoiceIsOnlyPickedWhenTheUserChoseIt() {
        val online = voice("cloud", "ar-SA", 500, online = true)
        val local = voice("local", "ar-EG", 100)
        assertEquals("local", automatic(online, local, current = "cloud"))
        assertNull(automatic(online, current = "cloud"))
        assertEquals("cloud", ReplyVoices.pick(listOf(online, local), "local", false, "cloud")?.name)
    }

    @Test fun aSavedVoiceThatIsGoneFallsBackToTheAutomaticOne() {
        val all = listOf(voice("a", "ar-SA", 400), voice("b", "ar-SA", 300), voice("gone", "ar-SA", 500, installed = false), voice("en", "en-US"))
        assertEquals("b", ReplyVoices.pick(all, null, false, "b")?.name)
        for (saved in listOf("", "removed", "gone", "en")) assertEquals(saved, "a", ReplyVoices.pick(all, null, false, saved)?.name)
    }

    @Test fun aChoiceIsFinalOnlyOnceTheVoiceIsOffered() {
        val english = voice("en", "en-US")
        val other = voice("other", "ar-SA")
        val loading = voice("mine", "ar-SA", installed = false)
        assertFalse("just started", ReplyVoices.offers(emptyList(), false, "mine"))
        assertFalse("only another language yet", ReplyVoices.offers(listOf(english), false, ""))
        assertFalse("listed but not ready", ReplyVoices.offers(listOf(english, other, loading), false, "mine"))
        assertTrue(ReplyVoices.offers(listOf(other, voice("mine", "ar-SA")), false, "mine"))
        assertTrue("the automatic choice needs any voice", ReplyVoices.offers(listOf(other), false, ""))
    }

    @Test fun noVoiceAtAllIsNotAnError() {
        assertNull(automatic())
        assertNull(automatic(voice("en", "en-US")))
        assertNull(ReplyVoices.pick(emptyList(), "x", false, "x"))
    }

    @Test fun tiesGoToTheEnginesDefaultThenToLowerLatency() {
        val slow = voice("a", "ar-SA", latency = 400)
        val quick = voice("b", "ar-SA", latency = 100)
        val same = voice("c", "ar-SA", latency = 100)
        assertEquals("b", automatic(slow, same, quick))
        assertEquals("c", automatic(slow, same, quick, current = "c"))
        assertEquals("a", automatic(slow, same, quick, current = "a"))
        assertEquals("b", automatic(slow, quick, voice("low", "ar-SA", 200), current = "low"))
    }

    @Test fun theListIsStableAndHidesWhatCannotBeUsed() {
        val all = listOf(voice("cloud", "ar-SA", 500, online = true), voice("b", "ar-SA"), voice("a", "ar-SA"),
            voice("none", "ar-SA", installed = false), voice("en", "en-US"), voice("eg", "ar-EG", 500))
        val names = listOf("a", "b", "cloud", "eg")
        assertEquals(names, ReplyVoices.choices(all, false).map { it.name })
        assertEquals(names, ReplyVoices.choices(all.reversed(), false).map { it.name })
    }

    @Test fun onlyRealCountriesAreShown() {
        assertEquals("Egypt", voice("eg", "ar-EG").country(english = true))
        assertEquals("", voice("xa", "ar-XA").country(english = true))
        assertEquals("", voice("ar", "ar").country(english = true))
    }

    @Test fun settingsAreSavedForEachLanguage() {
        val store = mutableMapOf<String, String>()
        assertEquals(ReplyVoice("", ReplySpeed.Normal), ReplyVoice.saved(false, store::get))
        val arabic = ReplyVoice("ar-voice", ReplySpeed.Slow)
        val english = ReplyVoice("en-voice", ReplySpeed.Faster)
        arabic.save(false, store::set)
        assertEquals(ReplyVoice(), ReplyVoice.saved(true, store::get))
        english.save(true, store::set)
        assertEquals(arabic, ReplyVoice.saved(false, store::get))
        assertEquals(english, ReplyVoice.saved(true, store::get))
        ReplyVoice().save(false, store::set)
        assertEquals(ReplyVoice(), ReplyVoice.saved(false, store::get))
    }

    @Test fun anUnknownSpeedIsNormal() {
        for (speed in ReplySpeed.entries) assertEquals(speed, ReplySpeed.from(speed.saved))
        assertEquals(ReplySpeed.Normal, ReplySpeed.from("warp"))
    }

    @Test fun aSlowReplyGetsMoreTimeToFinish() {
        assertEquals(120_000L, ReplyVoices.limit(1f))
        assertEquals(120_000L, ReplyVoices.limit(3f))
        assertEquals(240_000L, ReplyVoices.limit(0.5f))
        assertEquals(600_000L, ReplyVoices.limit(0.01f))
    }

    @Test fun onlyRepliesThePhoneReadsHaveThisSetting() {
        val live = Profile("voice", reply = Reply.Voice)
        assertFalse(live.readByPhone)
        assertTrue(live.copy(text = true).readByPhone)
        assertTrue(live.copy(provider = CHATGPT).readByPhone)
        assertFalse(live.copy(provider = CHATGPT, reply = Reply.Captions).readByPhone)
    }
}
