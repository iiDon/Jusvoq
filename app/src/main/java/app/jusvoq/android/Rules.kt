package app.jusvoq.android

/** Pure decision logic with no Android types, so it is unit tested. */
object Rules {
    private val alefVariants = Regex("[أإآ]")
    private val whitespace = Regex("\\s+")
    private val diacritics = Regex("[\\u064B-\\u065F\\u0670\\u0640\\u200E\\u200F\\u202A-\\u202E\\u2066-\\u2069]")

    /** Lower-case and fold Arabic spelling variants, so "إلغاء" matches "الغاء". */
    fun norm(s: String): String = s.lowercase()
        .replace(diacritics, "")
        .replace(alefVariants, "ا").replace('ى', 'ي').replace('ة', 'ه')
        .replace(whitespace, " ").trim()

    /** A miss is -1. Multiple matching rows require clarification, even with identical labels. */
    internal fun exactLabel(wanted: String, labels: List<String>): Int? {
        val key = norm(wanted)
        if (key.isEmpty()) return -1
        var match = -1
        for ((index, label) in labels.withIndex()) {
            if (norm(label) != key) continue
            if (match >= 0) return null
            match = index
        }
        return match
    }

    /** Like [exactLabel], but the title of a row is enough. A chat row also holds its last message. */
    internal fun exactRow(wanted: String, labels: List<String>): Int? {
        val whole = exactLabel(wanted, labels)
        return if (whole == null || whole >= 0) whole else exactLabel(wanted, labels.map(Titles::of))
    }

    private fun words(vararg w: String) =
        Regex("(?<![\\p{L}\\p{N}])(?:ال)?(?:${w.joinToString("|") { Regex.escape(norm(it)) }})(?![\\p{L}\\p{N}])")

    /** Buttons that spend money or destroy something. */
    private val risky = words(
        "pay", "buy", "purchase", "place order", "order now", "checkout", "transfer", "send money", "donate",
        "allow", "grant", "install", "always allow", "سماح", "السماح", "تثبيت", "subscribe", "delete", "erase", "uninstall", "remove", "factory reset", "reset", "wipe", "empty trash",
        "ادفع", "دفع", "شراء", "اشتر", "اشتري", "تحويل", "حوّل الآن", "اتمام الطلب", "تاكيد الطلب", "اطلب الان",
        "تبرع", "اشتراك", "اشترك", "حذف", "احذف", "مسح", "امسح", "ازاله", "الغاء التثبيت", "اعاده ضبط", "تهيئه",
    )
    private val generic = words(
        "confirm", "continue", "ok", "yes", "next", "submit", "done", "proceed", "send",
        "تاكيد", "متابعه", "موافق", "نعم", "التالي", "ارسال", "تم", "استمرار",
    )
    private val moneyScreen = words(
        "total", "amount", "iban", "card number", "cvv", "transfer", "payment", "beneficiary", "checkout",
        "المبلغ", "الاجمالي", "ايبان", "رقم البطاقه", "تحويل", "مدفوعات", "مستفيد", "المستفيد", "دفع",
    )

    /** Whole labels that only say no or only open a page, though they hold a word from [risky]. Android writes both apostrophes. */
    private val harmless = setOf(
        "don't allow", "don’t allow", "deny", "عدم السماح", "رفض", "لا تسمح", "payment methods", "طرق الدفع",
    ).mapTo(HashSet(), ::norm)

    fun needsConfirm(label: String, screenText: String): Boolean {
        val l = norm(label)
        if (l.isEmpty()) return false
        return (l !in harmless && risky.containsMatchIn(l)) || (generic.containsMatchIn(l) && moneyScreen.containsMatchIn(norm(screenText)))
    }

    private val sends = words("send", "post", "publish", "reply", "ارسال", "ارسل", "نشر", "انشر", "رد")

    /** Goes out to other people: requires a positive user decision. */
    fun isSend(label: String) = norm(label).let { sends.containsMatchIn(it) }

    internal enum class Ask { NOTHING, CONFIRM, SEND }

    /** The strictest answer for any of the names an action goes by: the element's, and the action's own. */
    internal fun ask(names: List<String>, screenText: String): Ask = when {
        names.any { needsConfirm(it, screenText) } -> Ask.CONFIRM
        names.any(::isSend) -> Ask.SEND
        else -> Ask.NOTHING
    }

    private val schemes =
        setOf("http", "https", "tel", "sms", "smsto", "mailto", "geo", "whatsapp", "market", "tg", "google.navigation")

    /** intent:, file:, content: and javascript: links could reach private parts of apps. */
    fun urlAllowed(url: String) = url.substringBefore(':', "").lowercase() in schemes

    /**
     * Index of the one label meant by [wanted], -1 when nothing matches, or
     * null when several different labels match equally well (caller must ask).
     * For looking something up. A press needs the exact name, see [ScreenText.meant].
     */
    fun pick(wanted: String, labels: List<String>): Int? {
        val w = norm(wanted)
        if (w.isEmpty()) return -1
        var best = 0
        var match: Int? = -1
        for ((index, label) in labels.withIndex()) {
            val text = norm(label)
            val rank = when {
                text == w -> 3
                text.startsWith(w) -> 2
                text.contains(w) -> 1
                else -> continue
            }
            // A stronger match later in the list can resolve an earlier tie.
            if (rank > best) {
                best = rank
                match = index
            } else if (rank == best) {
                if (rank == 3) return null
                match = null
            }
        }
        return match
    }
}
