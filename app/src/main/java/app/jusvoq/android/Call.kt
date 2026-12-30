package app.jusvoq.android

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

enum class Phase { Idle, Connecting, Listening, Speaking, Acting }

/** [sources] are for the screen during this call only: never spoken, saved or sent to a model. */
data class Line(val fromUser: Boolean, val text: String, val closed: Boolean = false, val sources: List<Source> = emptyList())

/** A message kept in both app languages, so it follows a language switch made after it appeared. */
data class Said(val en: String, val ar: String) {
    fun isNotBlank() = en.isNotBlank() || ar.isNotBlank()

    companion object {
        val NONE = Said("", "")
    }
}

/** A new session is required to change the data or action boundary. */
internal data class SessionAccess(
    val preview: Boolean = false,
    val restrictedPackage: String? = null,
) {
    fun canCaptureFor(current: SessionAccess, active: Boolean) = active && this === current && !readOnly

    val readOnly get() = preview || restrictedPackage != null
}

data class CallState(
    val phase: Phase = Phase.Idle,
    val muted: Boolean = false,
    val micGeneration: Long = 0,
    /** Android hands our recording only silence, because a call or another app has the microphone. */
    val silenced: Boolean = false,
    /** The user is on a phone or video call. What they say there is not meant for the assistant. */
    val onPhone: Boolean = false,
    /** Loudspeaker, or the earpiece / headset. */
    val speaker: Boolean = true,
    /** The agent answers in writing, so there is no voice to hear. */
    val silent: Boolean = false,
    val written: Boolean = false,
    val controlReady: Boolean = false,
    val startedAt: Long = 0,
    val lines: List<Line> = emptyList(),
    /** What the assistant is saying, for the line over other apps. Never the user's words. */
    val caption: String = "",
    val error: Said = Said.NONE,
) {
    /** The sites behind [caption]. */
    val captionSites get() = lines.lastOrNull()?.takeIf { !it.fromUser }?.sources.orEmpty().map { it.host }.distinct()

    /** Nothing the user says arrives now, although they did not mute. */
    val micBusy get() = silenced || onPhone

    /** A new generation, so that sound recorded during the call is dropped. */
    internal fun withPhone(value: Boolean) =
        if (onPhone == value) this else copy(onPhone = value, micGeneration = micGeneration + 1)

    internal fun withMute(value: Boolean) =
        if (muted == value) this else copy(muted = value, micGeneration = micGeneration + 1)

    internal fun acceptsAudioFrom(start: CallState) =
        !muted && !start.muted && !onPhone && !start.onPhone && start.micGeneration == micGeneration && start.startedAt == startedAt
}

/** The one call this app can have, shared by the screen, the service and the overlay. */
object Call {
    @Volatile internal var access = SessionAccess()
    val preview get() = access.preview
    val restrictedPackage get() = access.restrictedPackage
    private val _state = MutableStateFlow(CallState())
    val state: StateFlow<CallState> = _state

    /** Loudness of the microphone, 0..1. Separate from [state] because it changes many times a second. */
    val level = MutableStateFlow(0f)

    /** Loudness of the agent's own voice, 0..1. */
    val voice = MutableStateFlow(0f)
    val active get() = _state.value.phase != Phase.Idle

    fun update(f: (CallState) -> CallState) = _state.update(f)

    /** Loudspeaker on or off, remembered for the next call. */
    fun flipSpeaker(context: android.content.Context) {
        update { it.copy(speaker = !it.speaker) }
        if (!access.readOnly) Prefs(context).speaker = state.value.speaker
    }

    /** Transcripts arrive in pieces: extend the last line while the same side is talking. */
    fun transcript(fromUser: Boolean, piece: String, sources: List<Source> = emptyList()) = update { s ->
        val last = s.lines.lastOrNull()?.takeIf { it.fromUser == fromUser && !it.closed }
        val line = last?.copy(text = last.text + piece, sources = last.sources + sources) ?: Line(fromUser, piece.trimStart(), sources = sources)
        val before = if (last != null) s.lines.dropLast(1) else s.lines
        s.copy(lines = (before + line).takeLast(60), caption = if (s.silent || fromUser) "" else plain(line.text))
    }

    /** The speaker finished: what comes next is a new line. */
    fun endLine() = update { s -> s.copy(lines = s.lines.mapIndexed { i, l -> if (i == s.lines.lastIndex) l.copy(closed = true) else l }) }

    private val tags = Regex("<[^<>]{0,200}(>|$)")

    /** Models sometimes leak markup into what they say; people should never see it. */
    fun plain(t: String) = t.replace(tags, " ").replace(Regex("\\s+"), " ").trim()
}
