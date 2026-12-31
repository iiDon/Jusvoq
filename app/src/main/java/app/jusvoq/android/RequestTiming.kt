package app.jusvoq.android

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Which way a request was answered: by the phone, by a model asked before the final words, or by a model asked after them. */
internal enum class AnswerRoute { PHONE, EARLY, NORMAL }

/**
 * Where the time of one voice request went. All times are milliseconds since [lastSound], or since the first one known.
 * Numbers only: nothing here may ever hold words, labels, app names or a screen.
 */
internal data class RequestNumbers(
    val route: AnswerRoute = AnswerRoute.PHONE,
    /** The model runs on the user's ChatGPT plan. */
    val plan: Boolean = false,
    val lastSound: Long? = null,
    val soundEnd: Long? = null,
    val finalWords: Long = 0,
    /** Before [finalWords] for an early request. */
    val sent: Long? = null,
    /** The first text or tool call, where the provider sends its answer in pieces. */
    val firstOutput: Long? = null,
    val answered: Long? = null,
    val actionStart: Long? = null,
    val actionDone: Long? = null,
    val replyStart: Long? = null,
    /** The first sound of the reply. */
    val replyHeard: Long? = null,
    val modelSteps: Int = 0,
    val input: Int? = null,
    val cached: Int? = null,
    val output: Int? = null,
    /** Model steps answered over the open connection. Null when the provider has no such connection. */
    val socketSteps: Int? = null,
) {
    /** Until the user could notice a result: the first finished action or the first sound of a reply, else the answer. */
    val total: Long? get() = listOfNotNull(actionDone, replyHeard).minOrNull() ?: answered
}

/** Travels with one model request, so a transport can add its times without knowing who asked. */
internal class ModelClock(private val now: () -> Long) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ModelClock>

    @Volatile var sent: Long? = null
        private set
    @Volatile var first: Long? = null
        private set
    @Volatile var answered: Long? = null
        private set
    @Volatile var usage: TokenUsage? = null
        private set

    /** The request that was answered went over the open connection. Null when the transport did not say. */
    @Volatile var socket: Boolean? = null
        private set

    /** Again for a repeated request: only the one that was answered counts. */
    fun sent(socket: Boolean? = null) {
        if (first == null) sent = now()
        if (socket != null) this.socket = socket
    }

    /** [type] of one streamed event. */
    fun event(type: String) {
        if (first == null && (type == "response.output_text.delta" || type == "response.function_call_arguments.delta")) first = now()
    }

    fun answered() { answered = now() }
    fun used(tokens: TokenUsage) { usage = tokens }
}

/** Collects the numbers of one request while it runs. Any thread may call it. */
internal class RequestTiming(private val now: () -> Long, sound: VoiceGate.Sound?, private val changed: () -> Unit) {
    private val final = now()
    private val zero = sound?.last ?: sound?.ended ?: final

    @Volatile var numbers = RequestNumbers(lastSound = sound?.last?.let { it - zero }, soundEnd = sound?.ended?.let { it - zero }, finalWords = final - zero)
        private set

    private fun since(at: Long?) = at?.let { it - zero }

    private fun set(change: (RequestNumbers) -> RequestNumbers) {
        synchronized(this) { numbers = change(numbers) }
        changed()
    }

    /** One model request is over, also when it failed. Times are those of the first one, tokens of all together. */
    fun model(clock: ModelClock, early: Boolean, plan: Boolean) = set {
        val used = clock.usage
        fun sum(a: Int?, b: Int?) = if (a == null) b else a + (b ?: 0)
        val first = it.modelSteps == 0
        it.copy(
            route = if (!first) it.route else if (early) AnswerRoute.EARLY else AnswerRoute.NORMAL,
            plan = plan,
            sent = if (first) since(clock.sent) else it.sent,
            firstOutput = if (first) since(clock.first) else it.firstOutput,
            answered = if (first) since(clock.answered) else it.answered,
            modelSteps = it.modelSteps + 1,
            input = sum(it.input, used?.input), cached = sum(it.cached, used?.cached), output = sum(it.output, used?.output),
            socketSteps = sum(it.socketSteps, clock.socket?.let { over -> if (over) 1 else 0 }),
        )
    }

    /** The phone knew the answer itself. */
    fun answered() = set { it.copy(answered = since(now())) }
    fun acting() = set { if (it.actionDone == null) it.copy(actionStart = since(now())) else it }
    fun acted() = set { if (it.actionDone == null) it.copy(actionDone = since(now())) else it }
    fun replying() = set { if (it.replyHeard == null) it.copy(replyStart = since(now())) else it }
    fun heard() = set { if (it.replyHeard == null) it.copy(replyHeard = since(now())) else it }
}

/** The last requests of this app run. They live in memory only and are never sent or saved. */
internal class RequestTimes {
    private val timings = ArrayDeque<RequestTiming>()
    private val shown = MutableStateFlow(emptyList<RequestNumbers>())
    /** Newest first. */
    val list: StateFlow<List<RequestNumbers>> get() = shown

    fun start(now: () -> Long, sound: VoiceGate.Sound?): RequestTiming {
        val timing = RequestTiming(now, sound, ::publish)
        synchronized(timings) {
            timings.addFirst(timing)
            while (timings.size > KEPT) timings.removeLast()
        }
        publish()
        return timing
    }

    private fun publish() = synchronized(timings) { shown.value = timings.map { it.numbers } }

    companion object {
        const val KEPT = 20
        val shared = RequestTimes()
    }
}

/** The numbers in plain words. */
internal object RequestTimesText {
    fun seconds(ms: Long, english: Boolean): String {
        val tenths = (ms.coerceAtLeast(0) + 50) / 100
        return "${tenths / 10}.${tenths % 10} ${if (english) "s" else "ث"}"
    }

    /** The mark after an Arabic row's label keeps "ChatGPT 2.1" from being read as one Latin word. */
    private fun part(en: String, ar: String, from: Long?, to: Long?, english: Boolean): String? {
        if (from == null || to == null) return null
        return (if (english) en else "$ar\u200F") + " " + seconds(to - from, english)
    }

    private fun joined(vararg parts: String?) = parts.filterNotNull().joinToString(" · ")

    /** "Hearing you 0.8 s · ChatGPT 2.1 s · Action 0.4 s". The parts are what the user waited for, one after the other. */
    fun summary(n: RequestNumbers, english: Boolean): String {
        val asked = n.sent?.let { maxOf(it, n.finalWords) }
        val model = if (n.plan) "ChatGPT" else null
        return joined(
            part("Hearing you", "سماع كلامك", n.lastSound ?: n.soundEnd, n.finalWords, english),
            part("Preparing", "التجهيز", n.finalWords, asked, english).takeIf { asked != null && asked - n.finalWords >= 50 },
            part(model ?: "Model", model ?: "النموذج", asked, 
                // A reply that is read while it arrives ends the wait before its last word is there.
                n.answered?.let { maxOf(minOf(it, n.replyStart ?: it), n.finalWords) }, english),
            part("Action", "التنفيذ", n.actionStart, n.actionDone, english),
            part("Starting the voice", "بدء الصوت", n.replyStart, n.replyHeard, english),
            transport(n),
        )
    }

    /** How the plan's model steps travelled: "HTTP", "WebSocket", or "WebSocket 3/4" when some went over HTTP. */
    private fun transport(n: RequestNumbers): String? = when (n.socketSteps.takeIf { n.plan }) {
        null -> null
        0 -> "HTTP"
        n.modelSteps -> "WebSocket"
        else -> "WebSocket ${n.socketSteps}/${n.modelSteps}"
    }

    fun route(n: RequestNumbers, english: Boolean) = when (n.route) {
        AnswerRoute.PHONE -> if (english) "Answered by the phone" else "جاوب الجوال بنفسه"
        AnswerRoute.EARLY -> if (english) "Prepared while you spoke" else "تجهّز وأنت تتكلم"
        AnswerRoute.NORMAL -> if (english) "Asked after you spoke" else "انطلب بعد كلامك"
    }

    fun details(n: RequestNumbers, english: Boolean): List<String> = listOf(
        joined(
            part("Silence after your last word", "السكوت بعد آخر كلمة", n.lastSound, n.soundEnd, english),
            part("Final words", "النص النهائي", n.soundEnd, n.finalWords, english),
            part("First sign of an answer", "أول رد من النموذج", n.sent, n.firstOutput, english),
        ),
        if (n.modelSteps == 0) "" else joined(
            if (english) "Model steps ${n.modelSteps}" else "خطوات النموذج ${n.modelSteps}",
            n.input?.let { if (english) "Tokens in $it" else "الرموز المرسلة $it" },
            n.cached?.let { if (english) "reused $it" else "منها محفوظة $it" },
            n.output?.let { if (english) "out $it" else "المستلمة $it" },
        ),
    ).filter { it.isNotEmpty() }

    fun title(index: Int, n: RequestNumbers, english: Boolean) = joined("${index + 1}", n.total?.let { part("Total", "المجموع", 0, it, english) }, route(n, english))

    fun all(list: List<RequestNumbers>, english: Boolean) = list.withIndex().joinToString("\n\n") { (i, n) ->
        (listOf(title(i, n, english), summary(n, english)) + details(n, english)).filter { it.isNotEmpty() }.joinToString("\n")
    }
}
