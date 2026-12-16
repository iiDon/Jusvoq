package app.jusvoq.android

/** Pure decision logic with no Android types, so it is unit tested. */
object Rules {
    private val diacritics = Regex("[\\u064B-\\u065F\\u0670\\u0640\\u200E\\u200F\\u202A-\\u202E\\u2066-\\u2069]")

    /** Lower-case and fold Arabic spelling variants, so "إلغاء" matches "الغاء". */
    fun norm(s: String): String = s.lowercase()
        .replace(diacritics, "")
        .replace(Regex("[أإآ]"), "ا").replace('ى', 'ي').replace('ة', 'ه')
        .replace(Regex("\\s+"), " ").trim()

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

    fun needsConfirm(label: String, screenText: String): Boolean {
        val l = norm(label)
        if (l.isEmpty()) return false
        return risky.containsMatchIn(l) || (generic.containsMatchIn(l) && moneyScreen.containsMatchIn(norm(screenText)))
    }

    private val sends = words("send", "post", "publish", "reply", "ارسال", "ارسل", "نشر", "انشر", "رد")

    /** Goes out to other people: requires a positive user decision. */
    fun isSend(label: String) = norm(label).let { sends.containsMatchIn(it) }

    private val schemes =
        setOf("http", "https", "tel", "sms", "smsto", "mailto", "geo", "whatsapp", "market", "tg", "google.navigation")

    /** intent:, file:, content: and javascript: links could reach private parts of apps. */
    fun urlAllowed(url: String) = url.substringBefore(':', "").lowercase() in schemes

    /**
     * Index of the one label meant by [wanted], -1 when nothing matches, or
     * null when several different labels match equally well (caller must ask).
     * With [loose] off, words in the middle of a label do not count.
     */
    fun pick(wanted: String, labels: List<String>, loose: Boolean = true): Int? {
        val w = norm(wanted)
        if (w.isEmpty()) return -1
        val n = labels.map(::norm)
        val tiers: List<(String) -> Boolean> = listOfNotNull({ it == w }, { it.startsWith(w) }, if (loose) ({ it.contains(w) }) else null)
        for (tier in tiers) {
            val hits = n.indices.filter { tier(n[it]) }
            if (hits.isEmpty()) continue
            return hits.singleOrNull()
        }
        return -1
    }
}
