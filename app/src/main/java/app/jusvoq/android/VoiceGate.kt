package app.jusvoq.android

/**
 * Sits between our own microphone and the speech recognizer. While nobody talks it only remembers the last moment, so
 * silence never starts a recognizer. When someone talks it asks for one and hands over their first words too.
 * Sound stays in memory, at most [WAITING] pieces of it. The microphone thread calls [hear], the main thread the rest.
 */
internal class VoiceGate(
    private val now: () -> Long,
    private val onVoice: () -> Unit,
    private val onIgnored: () -> Unit,
    private val onFinished: () -> Unit,
    private val onLevel: (Float) -> Unit,
) : Listening {
    /** Where the recognizer reads our sound. No call may block. */
    interface Sink {
        /** Takes all of [pcm] or nothing. */
        fun offer(pcm: ByteArray): Boolean
        /** Bytes the recognizer has not read yet. */
        fun unread(): Int
        /** No more sound will come. What was offered can still be read. */
        fun finish()
        fun close()
    }

    /** [taken] is null when there was no sound to read yet. */
    class Ended(val taken: Boolean?, val voiced: Boolean)

    /** Times of one sentence: its last loud moment, and when its sound ended. Null when not known. */
    class Sound(val last: Long?, val ended: Long?)

    /** How much voice one sentence had: its loud pieces, and how much their loudness varied, in parts of the average [level]. */
    class Voice(val loud: Int, val variation: Double, val level: Double = 0.0)

    /** Changes each time listening starts again. Sound recorded before that is never used. */
    @Volatile var epoch = 0L
        private set
    private var open = false
    private var armed = false
    private var talking = false
    private var loud = 0
    private var quiet = 0
    private var floor = 120.0 // how loud this room is when nobody talks
    private var recent = 0.0
    private var ear: ReplyEar? = null
    private val waiting = ArrayDeque<ByteArray>()

    private var sink: Sink? = null
    private var feeding = false
    private var voiced = false
    private var taken = false
    private var reported = false
    private var written = 0L
    private var pieces = 0
    private var firstAt = 0L
    private var movedAt = 0L
    private var readyAt: Long? = null
    /** The recognizer ended while a voice had only just begun. One that is started before anybody speaks gives up after a few seconds. */
    private var tooEarly = false
    /** What this cycle's recognizer got. When it fails, the next one needs it. */
    private val handed = ArrayDeque<ByteArray>()

    private var enough = SENTENCE_END // silence that ends this sentence, see [SentenceEnd]
    private var changedAt: Long? = null // when its partial words last changed
    private var voiceAt: Long? = null
    private var sound: Sound? = null

    // Handed over since a voice came back after a pause. A recognizer that ends the sentence in that pause skips it.
    private val back = ArrayDeque<ByteArray>()
    private var backLoud = 0
    private var beforeBack: Long? = null // the last loud moment before the pause

    // After a sentence ends, a voice within [SENTENCE_END] of its last word is the same person going on.
    private var gap = false
    private var more = 0
    private var next = false // someone goes on, and no recognizer listens to it yet
    private var going = false // the running cycle has the rest of the sentence before it
    private var judged = SENTENCE_END // silence after which a reply to the final words may be read
    private var spoken = 0.0 // loudness of this sentence, summed over its loud pieces
    private var squares = 0.0
    private var loudPieces = 0

    /** True from the first sound of such a continuation until its words are known, or known to be none. */
    @get:Synchronized override val goesOn get() = next || going
    /** Also true while it is too early to say. */
    @get:Synchronized override val mayGoOn get() = next || going || gap
    /** Any sound after the sentence takes the judgement back. */
    @get:Synchronized override val tooSoon get() = next || going || gap && (more > 0 || quiet < judged)

    /** Someone talked while a reply was read. True until a recognizer gets the words. */
    @get:Synchronized var talkedOver = false
        private set

    /** True while a recognizer cycle runs on our sound. */
    @get:Synchronized val attached get() = sink != null

    /** [goingOn]: the same microphone only changes from a sentence to the reply, so the piece it is recording right now still counts. */
    @Synchronized
    fun open(goingOn: Boolean = false) {
        if (open) return
        open = true
        if (!goingOn) epoch++
    }

    /** Stops at once and forgets everything heard so far. */
    @Synchronized
    fun pause() {
        open = false
        armed = false
        talking = false
        loud = 0
        ear = null
        talkedOver = false
        waiting.clear()
        handed.clear()
        voiceAt = null
        gap = false
        next = false
        going = false
        forgetBack()
        detach()
    }

    /** The last moment of sound, for a reply that starts now. Someone who goes on in just this moment would lose their first word. */
    @Synchronized
    fun moment(): List<ByteArray> = if (open && ear == null) waiting.takeLast(BEFORE) else emptyList()

    /** A reply is read now. Until [ear] hears a person in it, sound is only remembered for a moment. [before]: see [moment]. */
    @Synchronized
    fun guard(ear: ReplyEar, before: List<ByteArray> = emptyList()) {
        if (!open) return
        this.ear = ear
        armed = false
        talking = false
        loud = 0
        talkedOver = false
        waiting.clear()
        waiting.addAll(before)
    }

    /** The reply is over. A voice that started during it is not lost. */
    @Synchronized
    fun replyOver() { ear = null }

    /** True when someone is already talking. Otherwise [onVoice] tells when they start. */
    @Synchronized
    fun arm(): Boolean {
        armed = !talking
        return talking
    }

    /** A recognizer cycle starts. It gets the waiting sound first. */
    @Synchronized
    fun attach(to: Sink) {
        detach()
        if (!open) return to.close()
        talkedOver = false
        sink = to
        feeding = true
        armed = false
        voiced = false
        taken = false
        reported = false
        written = 0
        pieces = 0
        movedAt = now()
        readyAt = null
        handed.clear()
        enough = SENTENCE_END
        changedAt = null
        sound = null
        judged = SENTENCE_END
        spoken = 0.0
        squares = 0.0
        loudPieces = 0
        for (pcm in waiting) CallAudio.loudness(pcm).let { if (it > threshold()) count(it) }
        going = next
        forgetBack()
        next = false
    }

    /** The running cycle's recognizer really reads our sound. */
    @get:Synchronized val read get() = sink != null && taken

    /** The words are final. A reply to them may be read after [silence] pieces, see [Listening.tooSoon]. */
    @Synchronized
    fun judged(silence: Int) { if (sink != null) judged = silence }

    /** Until then someone may still go on, so a reply must listen from its first moment. Null when no voice was heard. */
    @Synchronized
    fun goOnUntil(): Long? = voiceAt?.plus(MAY_GO_ON_MS)

    /** This sentence was so loud that the same voice would clearly be heard over a sound of [level]. */
    @Synchronized
    fun louderThan(level: Double) = loudPieces > 0 && spoken / loudPieces >= 2 * maxOf(ReplyEar.room(floor), level)

    /**
     * The user has been silent for [HEARD_OUT] and the recognizer has read all of it, so hardly any new words will come.
     * Null when this is not known because the recognizer uses its own microphone.
     */
    @Synchronized
    fun heardOut(): Boolean? {
        val from = sink ?: return null
        return !feeding || voiced && quiet >= HEARD_OUT && waiting.isEmpty() && from.unread() <= PIECE
    }

    /** The partial words of this sentence changed. [silence] pieces are enough to end it while they stay the same. */
    @Synchronized
    fun words(silence: Int) {
        if (!feeding) return
        enough = silence
        changedAt = now()
    }

    /** The times of the running cycle's sentence. */
    @Synchronized
    fun sound(): Sound? = if (sink == null) null else sound ?: Sound(voiceAt, null)

    /** The recognizer says it is listening. */
    @Synchronized
    fun ready() { if (sink != null && readyAt == null) readyAt = now() }

    /** The recognizer listens but reads nothing: it must be using the microphone itself. */
    @Synchronized
    fun ignored(): Boolean {
        val since = readyAt ?: return false
        return sink != null && !taken && written > 0 && now() - maxOf(since, firstAt) >= IGNORED_MS
    }

    /** The recognizer says that the sentence is over. Later sound waits for the next cycle. */
    @Synchronized
    fun finish() = over(itself = true)

    private fun over(itself: Boolean) {
        if (!feeding) return
        feeding = false
        sentenceOver(itself)
        sink?.finish()
        onFinished()
    }

    /**
     * The cycle is over. Null when it did not run on our sound. [failed]: the recognizer broke down, which says nothing about the sound.
     * Somebody who still talks, or did a moment ago, would lose their first words with it, so the next recognizer gets all of it again.
     * The same when it stopped waiting just as somebody began, see [tooEarly].
     */
    @Synchronized
    fun end(words: Boolean, failed: Boolean = false): Ended? {
        val last = sink ?: return null
        checkTaken(last)
        val result = Ended(if (written == 0L) null else taken, voiced)
        if (feeding) sentenceOver(itself = true)
        val again = failed || !words && tooEarly
        // Steady noise is not a voice. Without this it would start one cycle after another.
        if (!words && !again && recent > floor) floor = recent
        if (again && voiced && voiceAt.let { it != null && now() - it <= AGAIN_MS }) {
            // Without the silence before the voice: a recognizer that gets seconds of it ends after the first word.
            val from = handed.indexOfFirst { CallAudio.loudness(it) > threshold() } - BEFORE
            waiting.addAll(0, handed.drop(maxOf(0, from)).filter { piece -> waiting.none { it === piece } })
            while (waiting.size > WAITING) waiting.removeFirst()
            talking = true
        }
        handed.clear()
        going = false
        detach()
        return result
    }

    /** [itself]: the recognizer noticed the end, so a voice that had just come back belongs to the next cycle. */
    private fun sentenceOver(itself: Boolean) {
        tooEarly = itself && quiet <= 2 && loudPieces in 1..BEGINS
        val goesOn = itself && backLoud >= 2
        if (goesOn) waiting.addAll(0, back.filter { piece -> waiting.none { it === piece } })
        talking = goesOn || waiting.size > BEFORE
        loud = 0
        sound = Sound(if (goesOn) beforeBack else voiceAt, now())
        gap = voiced && quiet < SENTENCE_END
        more = if (goesOn) backLoud else 0
        forgetBack()
    }

    private fun forgetBack() {
        back.clear()
        backLoud = 0
    }

    private fun threshold() = (floor * 2).coerceIn(150.0, 1200.0)

    private fun count(level: Double) {
        spoken += level
        squares += level * level
        loudPieces++
    }

    /** The voice of the running or just finished cycle. Null when it did not run on our sound. */
    @Synchronized
    fun voice(): Voice? = if (sink == null) null else if (loudPieces == 0) Voice(0, 0.0) else (spoken / loudPieces).let { mean ->
        Voice(loudPieces, kotlin.math.sqrt(maxOf(0.0, squares / loudPieces - mean * mean)) / mean, mean)
    }

    /** Nobody waits for the sentence that was kept for the next recognizer. */
    @Synchronized
    fun forget() {
        waiting.clear()
        talking = false
        loud = 0
    }

    /** [pcm] is 40 ms of 16 kHz sound, recorded after [at] was read from [epoch]. */
    @Synchronized
    fun hear(pcm: ByteArray, at: Long) {
        if (!open || at != epoch) return
        val level = CallAudio.loudness(pcm)
        ear?.let {
            waiting.addLast(pcm)
            val person = it.hear(level, floor, now())
            while (waiting.size > it.needs) waiting.removeFirst()
            if (!person) return
            // The recognizer would take the end of our own reply for the first words of the user.
            for (back in it.own) if (back <= waiting.size) waiting[waiting.size - back] = ByteArray(pcm.size)
            ear = null
            talking = true
            quiet = 0
            talkedOver = true
            onVoice()
            return
        }
        onLevel((level / 4000).toFloat().coerceIn(0f, 1f))
        // More sensitive than Ears: a wrong guess here costs one silent cycle, a missed voice costs a request.
        val voice = level > threshold()
        recent += (level - recent) * 0.1
        if (!talking) floor += (level - floor) * (if (level < floor) 0.1 else 0.01)
        loud = if (voice) loud + 1 else 0
        if (feeding && voiced && voice && quiet >= PAUSE) {
            forgetBack()
            beforeBack = voiceAt
            back.add(pcm)
            backLoud = 1
        } else if (backLoud > 0) {
            if (!voice && quiet + 1 >= PAUSE || back.size >= BACK) forgetBack() else {
                back.add(pcm)
                if (voice) backLoud++
            }
        }
        quiet = if (voice) 0 else quiet + 1
        if (voice) voiceAt = now()
        if (voice && feeding) count(level)
        if (gap) {
            if (voice) more++
            if (more >= GOES_ON && talking) {
                if (feeding) going = true else next = true
                gap = false
            } else if (quiet >= SENTENCE_END) gap = false
        }
        if (loud >= 2) talking = true
        waiting.addLast(pcm)
        if (feeding) feed()
        val keep = if (talking || feeding) WAITING else BEFORE
        while (waiting.size > keep) waiting.removeFirst()
        if (talking && armed && !feeding) {
            armed = false
            onVoice()
        }
    }

    private fun feed() {
        val to = sink ?: return
        val time = now()
        pieces++
        if (talking) voiced = true
        while (waiting.isNotEmpty() && to.offer(waiting.first())) {
            if (written == 0L) firstAt = time
            handed.addLast(waiting.removeFirst())
            written += handed.last().size
            if (handed.size > WAITING) handed.removeFirst()
            movedAt = time
        }
        checkTaken(to)
        if (!reported && ignored()) {
            reported = true
            onIgnored()
            return
        }
        val done = when {
            pieces >= LONGEST -> true
            waiting.isNotEmpty() -> time - movedAt >= STUCK_MS
            talking -> quiet >= SENTENCE_END || quiet >= enough && settled(to, time)
            else -> pieces >= SILENCE
        }
        if (done) over(itself = false)
    }

    /** The partial words stopped changing, and the recognizer has heard everything they should contain. */
    private fun settled(to: Sink, time: Long): Boolean {
        val changed = changedAt ?: return false
        val voice = voiceAt ?: return false
        return time - changed >= EarlyCue.STABLE_MS && voice - changed <= UNHEARD_MS && to.unread() <= quiet * PIECE
    }

    private fun checkTaken(from: Sink) { if (!taken && written > 0) taken = from.unread() < written }

    private fun detach() {
        feeding = false
        sink?.close()
        sink = null
    }

    companion object {
        // In pieces of 40 ms.
        const val BEFORE = 12 // the moment before the voice, so the first letter is not lost
        const val WAITING = 250
        const val SENTENCE_END = 38 // without words that allow less. The recognizer can also notice the end before this
        const val PAUSE = 10 // silence after which a recognizer may already have ended the sentence
        const val BACK = 25 // a recognizer that still listens after this did not end in the pause
        const val GOES_ON = 5 // loud pieces after a sentence that count as more of it, not as a knock
        const val HEARD_OUT = 12 // 0.48 s: the last partial words came at most 0.5 s after the voice, see docs/speed-and-accuracy.md
        const val SILENCE = 200
        const val LONGEST = 1500
        /** Longer than [SENTENCE_END], because opening the microphone for a reply on a speaker can miss a very short word. */
        const val MAY_GO_ON_MS = 2000L
        const val IGNORED_MS = 2000L
        const val STUCK_MS = 3000L
        /** One second of voice. A recognizer that listened to more of it and wrote nothing understood nothing. */
        const val BEGINS = 25
        /** A sentence that ended longer ago is not tried again: nobody expects it any more. */
        const val AGAIN_MS = 3000L
        /** Someone spoke this long after the words last changed, so words are still missing. */
        const val UNHEARD_MS = 600L
        private const val PIECE = 1280 // bytes
    }
}

/** What the microphone knows about a sentence whose sound has ended. */
internal interface Listening {
    /** The user is still talking after a short pause. Their next words belong to the request before. */
    val goesOn: Boolean get() = false
    /** The user goes on, or paused so briefly that they still might. */
    val mayGoOn: Boolean get() = false
    /** A reply read aloud must not start yet. Shorter than [mayGoOn] when the final words sound complete. */
    val tooSoon: Boolean get() = mayGoOn

    companion object { val NONE = object : Listening {} }
}
