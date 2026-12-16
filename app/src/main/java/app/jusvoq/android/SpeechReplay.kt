package app.jusvoq.android

/** Fixed synthetic callbacks for the debug emulator. No recognition service or microphone. */
internal class SpeechReplay(private val chat: Chat) {
    private val cycles = RecognitionCycles({ Unit }, {}, android.os.SystemClock::elapsedRealtime)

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
            "cancel" -> {
                val cycle = cycles.draft ?: return false
                cycles.interrupt()
                // Simulate a recognizer delivering a stale final after interruption.
                if (cycles.complete(cycle)) return false
            }
            "final-ar", "final-en", "hesitate-ar", "hesitate-en", "correct-ar", "correct-en",
            "plain-ar", "plain-en", "network-en", "network-ar", "keyboard-en", "keyboard-ar",
            "revised-en", "revised-ar", "saver-en", "saver-ar" -> {
                val cycle = cycles.draft ?: return false
                if (!cycles.complete(cycle)) return false
                val suffix = when (event) {
                    "hesitate-en" -> "..."
                    "hesitate-ar" -> "…"
                    "correct-en" -> ", no, I meant…"
                    "correct-ar" -> "، لا، قصدي…"
                    "plain-en" -> " no I meant"
                    "plain-ar" -> " لا قصدي"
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
