package app.jusvoq.android

/**
 * The request inside a polite sentence: "الله يعافيك ممكن تفتحين لي الواتساب" becomes "افتح الواتساب" and "could you turn it off for me"
 * becomes "turn it off". It only takes away what never changes the meaning, and every router still has to understand all of the rest.
 * A negation, a condition, somebody else's words or an unknown verb stay, so those sentences still go to the model.
 */
internal object PlainRequest {
    private const val BLESSING = "(?:و ?)?(?:الله|ربي) (?:يعافيك|يخليك|يسعدك|يحفظك|يوفقك|يسلمك|يرضى عليك|يرضي عليك|يجزاك خير|يعطيك العافي[ةه])"
    private const val PLEASE = "لو ?سمحت(?:ي|وا|ي لي)?|لو تكرمت(?:ي)?|من فضلك|بليز|تكفى|تكفين|ما علي?ك امر|اذا ما علي?ك امر|بعد اذنك|please|pls"
    private val start = Regex("^(?:$BLESSING|$PLEASE|طيب|يلا|يالله|يلله|بالله(?: عليك)?|خلاص|اسمع|اسمعي|هلا|معليش|hey|hi|ok|okay|so|well|alright)(?:[,،] ?| )(?=.)")
    private val end = Regex("(?:[,،] ?| )(?:$BLESSING|$PLEASE|لو ?سمح|لا ?هنت(?:ي)?|اذا ممكن|اذا تقدر(?:ين)?|for me|if you can|if possible|if you don['’]?t mind)$")
    /** These can also be the last words of a name or of a search, so a router with free text keeps them. */
    private val soft = Regex("(?:[,،] ?| )(?:الحين|الان|ذحين|دحين|هالحين|حالا|بسرع[ةه]|على طول|خلاص|شكرا|مشكور(?:[ةه])?|" +
        "يا ?(?:ال)?(?:غالي|غاليه|حبيبي|قلبي|عسل|بعدي|عمري|شيخ|حلو|اخوي|خوي)|right now|now|quickly|real quick|thanks|thank you)$")

    /** "ممكن تشغل", "ابيك تشغلين": a request to the phone. */
    private val askArabic = Regex("^(?:هل )?(?:ممكن|تقدر|تقدري|تقدرين|بامكانك|ابيك|ابغاك|ابغيك|ودي انك|اريدك|يا ?ليت(?:ك)?|ليتك)(?: ان(?:ك)?)? (.+)$")
    private val wantArabic = Regex("^(?:ابي|ابغى|ابغي|ابغا|ودي|اريد|احتاج|محتاج|محتاج[ةه]|حاب|حاب[ةه])(?: ان(?:ي)?)? (.+)$")
    private val askEnglish = Regex("^(?:(?:can|could|would|will) you(?: please| kindly| just)? |i(?: want|['’]?d like| would like| need) you to )(.+)$")
    private val wantEnglish = Regex("^(?:i(?: want|['’]?d like| would like| need) to (?!go |come |get )|let['’]?s (?!go |come |get )|go ahead and |just |i(?: want|['’]?d like| need) (?=the .+ (?:on|off)$))(.+)$")
    /** "الاضاءة حقت الشاشة" is "اضاءة الشاشة". */
    private val belongs = Regex("(?<= )ال(\\p{L}+) (?:حق|حقت|حق[ةه]|تبع) (?=ال\\p{L}|جوالي)")

    /** Forms of one verb. [name]: the one the routers know. */
    private class Verb(val name: String, val present: String, val others: Set<String>)
    // name:present without its first letter:other imperatives
    private val verbs = """
        افتح:فتح شغل:شغل فعل:فعل طف:طفي:طفي,اطفي,اطف,اطفء اقفل:قفل:قفل سكر:سكر اغلق:غلق وقف:وقف:اوقف عطل:عطل الغ:لغي:الغي افصل:فصل شيل:شيل ولع:ولع
        ارفع:رفع عل:علي:علي زد:زيد:زيد,زود نزل:نزل قصر:قصر اخفض:خفض:خفض وطي:وطي:وط خفف:خفف قلل:قلل هدي:هدي:هد نور:نور حط:حط خل:خلي:خلي حول:حول اضبط:ضبط سو:سوي:سوي اكتم:كتم:كتم فك:فك
        ارجع:رجع رجع:رجع رجعني:رجعني:رجعيني دخلني:دخلني:دخليني ابحث:بحث دور:دور اتصل:تصل دق:دق عطني:عطيني:عطيني ودني:وديني:وديني ورني:وريني:وريني صحني:صحيني:صحيني قومني:قومني:قوميني نبهني:نبهني:نبهيني
        قل:قول:قول كمل:كمل ادخل:دخل انزل:نزل اطلع:طلع روح:روح مرر:مرر ابدا:بدا احسب:حسب دلني:دلني:دليني اعرض:عرض رد:رد
    """.trim().split(Regex("\\s+")).map { it.split(':') }.map { Verb(it[0], it[1], it.getOrNull(2)?.split(',').orEmpty().toSet()) }

    private fun forms(of: (Verb) -> List<String>) = buildMap { for (v in verbs) for (form in of(v)) if (form !in this) put(form, v.name) }
    private val imperative = forms { v -> listOf(v.name) + v.others } + forms { v -> (listOf(v.name) + v.others).filter { !it.endsWith('ي') }.map { it + "ي" } }.filterKeys { form -> verbs.none { form == it.name || form in it.others } }
    private val second = forms { v -> v.present.removeSuffix("ي").let { listOf("ت" + v.present, "ت${it}ي", "ت${it}ين", "ت$it", "ت${it}ون") } } +
        mapOf("تشوف" to "ورني", "توريني" to "ورني", "تعطيني" to "عطني", "تعطيني اياها" to "عطني")
    /** "ابي ارجع" and "ابي انزل" are about the person, not the page. */
    private val moves = setOf("ارجع", "رجع", "رجعني", "روح", "انزل", "نزل", "اطلع", "وقف")
    private val first = forms { v -> if (v.name in moves) emptyList() else listOf("ا" + v.present) } + mapOf("اشوف" to "ورني", "اشيك على" to "ورني")

    private fun fold(word: String) = word.replace('ى', 'ي').replace('ئ', 'ي').replace('ة', 'ه')

    /** [text] with its first word as the plain imperative of [forms]. Null when that is no verb we know. */
    private fun verb(text: String, forms: Map<String, String>): String? {
        val word = fold(text.substringBefore(' '))
        val rest = text.substringAfter(' ', "")
        val joined = if (word.endsWith("لي")) word.dropLast(2) else null
        val name = forms[word] ?: joined?.let(forms::get) ?: return null
        // "حط لي" and "حط" ask for the same. "قل لي" does not.
        val bare = if (name == "قل") rest else rest.removePrefix("لي ")
        return if (bare.isEmpty()) name else "$name $bare"
    }

    /** [key] is normalized by [QuickRequest]. [free]: the sentence may end in somebody's own words, such as a search. */
    fun of(key: String, free: Boolean = false): String {
        if (key.length > 200) return key
        var text = key
        var asked = false
        val mark = text.trimEnd('?', '؟', ' ')
        val marked = mark.length != text.length
        text = mark
        while (true) {
            val before = text
            text = text.replace(start, "").replace(end, "")
            if (!free) text = text.replace(soft, "")
            (askArabic.find(text)?.let { verb(it.groupValues[1], second) } ?: askEnglish.find(text)?.groupValues?.get(1))?.let { text = it; asked = true }
            (wantArabic.find(text)?.let { verb(it.groupValues[1], first) } ?: wantEnglish.find(text)?.groupValues?.get(1))?.let { text = it }
            if (text == before) break
        }
        text = (verb(text, imperative) ?: text).replace(belongs, "$1 ")
        // "Could you open WhatsApp?" is a request. Without such words a question mark still means a question.
        return if (marked && !asked) "$text?" else text
    }
}
