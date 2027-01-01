package app.jusvoq.android

import org.json.JSONArray
import org.json.JSONObject

/** The model transport a chat session talks to. [Brain] is the real one. */
internal interface ChatModel {
    /** Past screens of the same request stay in place, so the provider can reuse what it already read. Never in a private session. */
    val keepsScreens: Boolean get() = false
    /** Requests run on the user's ChatGPT plan. */
    val onPlan: Boolean get() = false
    suspend fun chat(system: String, turns: List<Turn>, tools: JSONArray, jpeg: String?, guard: ReadOnlyTurn?): Turn
    suspend fun transcribe(wav: String): String
}

/** Everything a chat session may do to the phone. [Agent] is the real one. */
internal interface ChatHands {
    val readOnly: Boolean
    fun readOnlyGuard(): ReadOnlyTurn?
    /** The same token means this session is still on and the phone was never locked or off in between. Null otherwise. */
    fun presence(): Any? = null
    /** Names a complete "open" request may use without a model. Read from memory, so partial words may ask too. */
    val appNames: AppNames get() = AppNames.NONE
    /** For a chat it holds nothing that changes with every request. That part is [now]. */
    fun systemPrompt(text: Boolean = false): String
    /** The time, as the app's own line for one user request. Null in a read-only session. */
    fun now(): String? = null
    fun tools(text: Boolean = false): JSONArray
    suspend fun seen(): String
    suspend fun picture(): String?
    /** Equal values mean the same window stayed in front. Null when that cannot be proven. */
    fun window(): Any? = null
    suspend fun run(call: ToolCall): JSONObject
    suspend fun shortcut(attempt: ScrollContext.Attempt, beforeDispatch: () -> Unit): JSONObject
    /**
     * Fills in the dialer or opens the chat of the one contact meant. False: nothing happened and the model decides.
     * Throws [ActionFailed] when the step was refused or could not be confirmed. Its message never holds a number.
     */
    suspend fun reach(request: ContactRequest, beforeDispatch: () -> Unit): Boolean = false
    /** The user's own ways. Null when this session never learns or repeats one. */
    val ways: OwnWays? get() = null
    /** Null when this session presses nothing. */
    val player: Player? get() = null
    suspend fun write(answer: String)
    /** The answer to a question about the phone itself. Reads only and never waits for an action. Null: ask the model. */
    fun answer(question: PhoneQuestion, english: Boolean): String? = null
    fun stop()
}

/** The user choices a chat session reads. */
internal interface ChatSettings {
    val guide: Boolean
    val english: Boolean
    val quiet: Boolean
    val silent: Boolean
    val drawing: Boolean
}

internal fun Prefs.chatSettings() = object : ChatSettings {
    override val guide get() = this@chatSettings.guide
    override val english get() = this@chatSettings.english
    override val quiet get() = this@chatSettings.quiet
    override val silent get() = this@chatSettings.silent
    override val drawing get() = this@chatSettings.drawing
}

/** What a finished exchange is kept in. Never called by a read-only session. */
internal fun interface ChatMemory {
    fun add(lines: List<Line>)
}

/** The only form of agent event that may reach the system log: a length, never the words. */
internal fun agentEventLog(event: String) = "Agent event (${event.length} chars)"
