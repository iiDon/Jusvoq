package app.jusvoq.android

import kotlinx.coroutines.delay

/** What the phone tells every app about sound, without a permission. It never says which app makes it. */
internal interface Player {
    /** Something plays on the media stream. Our own spoken replies count too. */
    val active: Boolean
    val ownVoice: Boolean
    /** The media volume is above zero. */
    val audible: Boolean
    /** [app] is made for music or video. */
    fun media(app: String): Boolean
}

/**
 * Proof that a press started playback: nothing could be heard right before it, and now something steadily can. Android does not name the app,
 * so callers also check that the same media app is in front. It proves that something plays, never that it is the right thing.
 */
internal class PlayProof private constructor(private val player: Player) {
    /** Waits until the sound has held for a moment. Ends early when [goOn] no longer holds. */
    suspend fun started(goOn: () -> Boolean): Boolean {
        var steady = 0
        repeat(LOOKS) {
            delay(STEP_MS)
            if (!goOn()) return false
            // A short sound or the gap between two is no answer.
            steady = if (player.active && !player.ownVoice && player.audible) steady + 1 else 0
            if (steady == STEADY) return true
        }
        return false
    }

    companion object {
        private const val STEP_MS = 150L
        private const val STEADY = 5
        private const val LOOKS = 20

        /** Null when a later sound would prove nothing: something plays already, we are talking, or the volume is off. */
        fun before(player: Player?): PlayProof? = player?.takeIf { !it.active && !it.ownVoice && it.audible }?.let(::PlayProof)

        fun app(screen: String) = screen.lineSequence().first().takeIf { it.startsWith("app: ") }?.removePrefix("app: ")?.trim().orEmpty()

        private val shown = Regex("\"([^\"]*)\"")
        // Whole labels or their start, so that a video about ads is no ad. Folded with [Rules.norm].
        private val ad = Regex("(?:ad|ads|sponsored|advertisement|اعلان|اعلان ممول|ممول|برعايه)(?:$| ?[·•:(].*| \\d.*)|" +
            "skip (?:the )?ads?(?: .*)?|visit advertiser(?: .*)?|(?:your )?video will (?:play|begin|start) after .*|" +
            "(?:تخطي|تخط) (?:ال)?اعلان(?:ات)?(?: .*)?|(?:زياره|الانتقال الي) (?:موقع )?المعلن(?: .*)?|سيبدا الفيديو بعد .*")

        private fun ads(screen: String) = shown.findAll(screen).map { Rules.norm(it.groupValues[1]) }.filter(ad::matches).toSet()

        /** [page] shows an ad that the list of results [before] did not have. */
        fun ad(page: String, before: String) = (ads(page) - ads(before)).isNotEmpty()

        private val pressed = Regex("pressed \"(.*)\"")
        // What a video list reads out after the title: " - 3 minutes, 20 seconds - Go to channel …".
        private val rest = Regex(" [-–·] (?:\\d+ (?:hours?|minutes?|seconds?|ساع|دقيق|دقائق|دقايق|ثان|ثوان)|(?:ساعة|ساعتان|دقيقة|دقيقتان)(?=[ ،,]|$)).*")
        private const val CUT = 60

        /** What was pressed, from its receipt. Null when the press is not known to have done anything, empty without a usable title. */
        fun title(receipt: String): String? {
            val name = pressed.matchEntire(receipt)?.groupValues?.get(1) ?: return null
            val title = name.replace(rest, "")
            // A receipt holds only the start of a long title. The last word may be a part of one.
            val whole = if (title == name && name.length >= CUT && ' ' in name) name.substringBeforeLast(' ') + "…" else title
            return whole.trim(' ', ',', '،', '-').takeUnless { WayWords.never(it) }.orEmpty()
        }

        fun said(title: String, english: Boolean) =
            if (title.isEmpty()) LocalReply.playing(english) else if (english) "Playing \"$title\"." else "شغّلت «$title»."
    }
}
