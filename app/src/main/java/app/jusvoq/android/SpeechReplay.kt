package app.jusvoq.android

/** Fixed synthetic callbacks for the debug emulator. No recognition service or microphone. */
internal class SpeechReplay(private val chat: Chat) {
    private val cycles = RecognitionCycles({ Unit }, {}, android.os.SystemClock::elapsedRealtime)

    private var retired: SpeechDraft? = null

    // Wired like SystemSpeech, so partial words reach the real early request.
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private val cue = EarlyCue({ ms, run ->
        val task = Runnable(run)
        main.postDelayed(task, ms)
        val cancel: () -> Unit = { main.removeCallbacks(task) }
        cancel
    }, { cycle, words, _ ->
        StepTrace.mark("offered")
        chat.prepare(cycle, words)
    }, chat::dropEarly)

    fun interrupt() {
        cue.discard()
        cycles.interrupt()
    }

    /** One recognizer callback with synthetic [words]. Unlike [accept] it may arrive while a request is running. */
    fun speech(event: String, words: String): Boolean {
        when (event) {
            "heard" -> {
                if (Call.state.value.muted) return false
                cycles.start { _, _ -> }
                val cycle = cycles.draft ?: return false
                cycle.partial(words)
                cue.partial(cycle, words)
            }
            "final" -> {
                val cycle = cycles.draft ?: return false
                if (!cycles.complete(cycle)) return false
                StepTrace.mark("final")
                val final = cycle.finish(words)
                final?.let(chat::ask)
                cue.discard()
                return final != null
            }
            else -> return false
        }
        return true
    }

    fun accept(event: String): Boolean {
        if (chat.busy || Call.state.value.muted) return false
        if (event == "idle") return cycles.draft == null
        if (event == "silence") {
            if (cycles.draft != null) return false
            chat.hear(ByteArray(3200)) // 100 ms of synthetic 16 kHz mono PCM16
            return true
        }
        val arabic = event.endsWith("-ar")
        val target = when (event) {
            "saver-en" -> "Open battery saver settings"
            "saver-ar" -> "افتح إعدادات توفير الطاقة"
            "network-en" -> "Open network settings"
            "network-ar" -> "افتح إعدادات الشبكة والإنترنت"
            "keyboard-en" -> "Open on-screen keyboard settings"
            "keyboard-ar" -> "افتح إعدادات لوحة المفاتيح على الشاشة"
            else -> if (arabic) "افتح إعدادات الشاشة" else "Open display settings"
        }
        when (event) {
            "partial-ar", "partial-en", "stable-ar", "stable-en" -> {
                if (cycles.draft != null) return false
                cycles.start { _, cycle ->
                    cycle.partial(when {
                        event.startsWith("stable") -> target
                        arabic -> "افتح حول الهاتف"
                        else -> "Open about phone"
                    })
                }
            }
            "mute-cycle" -> {
                val previous = cycles.draft ?: return false
                val before = Call.state.value
                // Both transitions run on main before a conflated observer can resume.
                CallService.mute(true)
                val muted = Call.state.value.muted
                CallService.mute(false)
                val after = Call.state.value
                if (!muted || after.muted || after.micGeneration != before.micGeneration + 2 ||
                    cycles.draft != null) return false
                retired = previous
            }
            "late-final-en", "late-final-ar" -> {
                val previous = retired ?: return false
                val current = cycles.draft ?: return false
                retired = null
                val stale = if (arabic) "افتح حول الهاتف" else "Open about phone"
                return !cycles.complete(previous) && previous.finish(stale) == null &&
                    cycles.draft === current
            }
            "cancel" -> {
                val cycle = cycles.draft ?: return false
                cycles.interrupt()
                // Simulate a recognizer delivering a stale final after interruption.
                if (cycles.complete(cycle)) return false
            }
            "final-ar", "final-en", "hesitate-ar", "hesitate-en", "correct-ar", "correct-en",
            "plain-ar", "plain-en", "network-en", "network-ar", "keyboard-en", "keyboard-ar",
            "revised-en", "revised-ar", "reopen-en", "reopen-ar", "saver-en", "saver-ar" -> {
                val cycle = cycles.draft ?: return false
                if (!cycles.complete(cycle)) return false
                val suffix = when (event) {
                    "hesitate-en" -> "..."
                    "hesitate-ar" -> "…"
                    "correct-en" -> ", no, I meant…"
                    "correct-ar" -> "، لا، قصدي…"
                    "plain-en" -> " no I meant"
                    "plain-ar" -> " لا قصدي"
                    "reopen-en" -> ", no, I mean open network settings"
                    "reopen-ar" -> "، لا، قصدي افتح لي إعدادات الشبكة"
                    "revised-en" -> ", no, I meant network settings"
                    "revised-ar" -> "، لا، قصدي إعدادات الشبكة"
                    else -> ""
                }
                chat.ask(cycle.finish(target + suffix) ?: return false)
            }
            else -> return false
        }
        return true
    }
}
