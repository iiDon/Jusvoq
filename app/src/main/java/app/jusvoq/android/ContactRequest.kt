package app.jusvoq.android

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.telephony.PhoneNumberUtils
import android.telephony.TelephonyManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * "Call Mohammed" or "open my WhatsApp chat with Mohammed" as the whole sentence. This only reads the words.
 * [name] is what the user said, folded. A number, a second task or a correction gives null, and the model decides.
 */
internal class ContactRequest private constructor(val name: String, val chat: Boolean) {
    companion object {
        private const val NAME = "([\\p{L}\\p{M}][\\p{L}\\p{M}' -]*?)"
        private const val WHATSAPP_AR = "(?:ال)?(?:واتساب|واتس اب|واتس)"
        private const val CHAT_AR = "(?:محادثه|محادثتي|دردشه|شات)"
        // "كلم محمد" can also ask for a message, so it is not here.
        private val call = Regex("(?:(?:اتصلي?|دقي?)(?: لي)? علي|اتصلي?(?: لي)? ب|call) $NAME")
        /** "اتصل بمحمد". Shorter rests are pronouns: بي، به، بنا. */
        private val joined = Regex("اتصلي? ب([\\p{L}\\p{M}]{3}[\\p{L}\\p{M}' -]*)")
        private val chats = listOf(
            "(?:افتح|افتحي|افتحلي)(?: لي)? $CHAT_AR (?:مع )?$NAME (?:(?:في|علي) |ب)$WHATSAPP_AR",
            "(?:افتح|افتحي|افتحلي)(?: لي)? $CHAT_AR (?:(?:في|علي) )?$WHATSAPP_AR مع $NAME",
            "open (?:my |the |a )?whatsapp (?:chat|conversation) with $NAME",
            "open (?:my |the |a )?(?:chat|conversation) with $NAME (?:on|in) whatsapp",
        ).map(::Regex)

        private val chatWord = Regex(" (?:$CHAT_AR|chat|conversation)(?= |$)")

        /** Folding would read "محمد علي الواتساب" as "محمد على الواتساب", which is somebody else. */
        private val ali = Regex(" علي (?:ال)?واتس")

        /** None of these is part of a name. They start a second task, a correction or a condition, or point at no one by name. */
        private val others = ("و او ثم بعدين لا مو مب بل قصدي اقصد في عن اذا لما له لها لهم مع " +
            "and or then no not actually mean meant wait on at in to from with via using for if when about " +
            // a time, or a number of the call list
            "بعد قبل بكره بكرا الساعه لين لما الليله اخر اول ثاني رقم الرقم نفس اللي حق after before later tomorrow tonight last first next number again every someone " +
            "me him her them it us back a an the my واتساب الواتساب واتس الواتس whatsapp").split(' ').toSet()
        private val secondTask = Regex("و(?:قل|قول|ارسل|رسل|كلم|خبر|اسال|اطلب|افتح|شغل|اتصل|دق|حط|بعد)\\p{L}*")
        private val politeEnd = Regex("[,،]? (?:please|لو سمحت|من فضلك)$")

        /** One spelling for names as people say, type and save them. */
        fun fold(text: String) = Rules.norm(text.replace('’', '\''))

        private fun sentence(key: String) = fold(PlainRequest.of(key)).replace(politeEnd, "")

        /** [key] is already normalized by [QuickRequest]. */
        fun from(key: String): ContactRequest? {
            if (key.length > 128 || ali.containsMatchIn(key)) return null
            val text = sentence(key)
            chats.firstNotNullOfOrNull { it.matchEntire(text) }?.let { return named(it.groupValues[1], chat = true) }
            return (call.matchEntire(text) ?: joined.matchEntire(text))?.let { named(it.groupValues[1], chat = false) }
        }

        private fun named(name: String, chat: Boolean): ContactRequest? {
            val words = name.trim().split(' ')
            if (name.trim().length < 2 || words.size > 5 || !single(words) || words.all(NumberRequest::isNumber)) return null
            return ContactRequest(name.trim(), chat)
        }

        private fun single(words: List<String>) = words.none { it in others || secondTask.matches(it) }

        /** Partial words that are such a request or can still become one. Nothing about them goes to a provider early. */
        fun expected(words: String): Boolean {
            val key = QuickRequest.normalized(words).trimEnd('.', '…', ' ')
            // The last word can be cut short: "محمد و" may become "محمد وليد".
            if (from(key) != null || from(key.substringBeforeLast(' ')) != null) return true
            val text = sentence(key)
            // Before the word "chat" no name was said yet.
            return chatWord.containsMatchIn(text) && chats.any { it.toPattern().matcher(text).run { !matches() && hitEnd() } }
        }
    }
}

/** One saved number. [normalized] is Android's own international form, when it has one. */
internal class PhoneEntry(
    val contact: Long, val name: String, val number: String, val normalized: String? = null,
    val mobile: Boolean = false, val default: Boolean = false,
)

/** What a lookup may ask the phone. */
internal interface PhoneBook {
    val allowed: Boolean
    val whatsApp: Boolean
    suspend fun entries(): List<PhoneEntry>
    fun emergency(number: String): Boolean
    /** The valid international form, or null when the country is not certain. */
    fun international(number: String): String?
}

/** From a spoken name to one number, without a guess. Every doubt gives null, and the model gets the request. */
internal object ContactLookup {
    private val kunya = setOf("ابو", "بو", "ام", "ابن", "بن", "بنت", "عبد", "abu", "bu", "umm", "um", "abd", "bin", "ibn")
    private val titles = setOf("د", "د.", "دكتور", "الدكتور", "دكتوره", "الدكتوره", "استاذ", "الاستاذ", "مهندس", "المهندس",
        "dr", "dr.", "doctor", "mr", "mr.", "mrs", "mrs.", "ms", "ms.", "prof", "prof.")
    private val separators = Regex("[\\s()./\\-\\u2010-\\u2015\\u200E\\u200F\\u202A-\\u202E\\u2066-\\u2069]")
    private val dialable = Regex("\\+?[0-9]{7,15}")

    /** The messages of [ActionFailed] and the callers' notes never hold the number. Only this command does. */
    suspend fun command(request: ContactRequest, book: PhoneBook): Command? {
        try {
            if (!book.allowed || request.chat && !book.whatsApp) return null
            val all = book.entries()
            currentCoroutineContext().ensureActive() // the user may have said stop meanwhile
            val entry = number(person(request.name, all) ?: return null) ?: return null
            // Codes, extensions and short numbers are not plain phone numbers.
            val number = plain(entry.number) ?: return null
            if (book.emergency(number)) return null
            if (!request.chat) return Command("dial", text = number)
            val full = book.international(number) ?: return null
            if (entry.normalized != null && entry.normalized != full) return null
            return Command("chat", text = full.removePrefix("+"))
        } catch (e: CancellationException) {
            throw e
        } catch (_: RuntimeException) {
            return null // the contacts or phone service failed
        }
    }

    /** All rows of the one contact meant. A complete name comes before the first name of somebody else. */
    private fun person(name: String, all: List<PhoneEntry>): List<PhoneEntry>? {
        val named = all.groupBy { ContactRequest.fold(it.name) }
        val found = named[name] ?: named.filterKeys { firstName(it) == name }.values.flatten()
        return found.takeIf { rows -> rows.distinctBy { it.contact }.size == 1 }
    }

    /** "ابو فهد" and "عبد الله" are one name. A title is nobody's name. */
    private fun firstName(full: String): String? {
        val words = full.split(' ')
        return when {
            words[0] in titles -> null
            words[0] in kunya -> words.take(2).joinToString(" ").takeIf { words.size > 1 }
            else -> words[0]
        }
    }

    /** The default number, the only number or the only mobile. The same number is often saved by several apps. */
    private fun number(rows: List<PhoneEntry>): PhoneEntry? {
        val numbers = rows.groupBy { it.normalized ?: plain(it.number) ?: it.number }.values
        val defaults = numbers.filter { same -> same.any { it.default } }
        val chosen = if (defaults.isNotEmpty()) defaults.singleOrNull()
            else numbers.singleOrNull() ?: numbers.singleOrNull { same -> same.any { it.mobile } }
        return chosen?.first()
    }

    private fun plain(number: String): String? = number.replace(separators, "")
        .map { if (it.isDigit()) '0' + it.digitToInt() else it }.joinToString("").takeIf(dialable::matches)
}

/** The phone's side of [PhoneBook]. Each request reads the contacts again, and nothing is kept. */
internal class DevicePhoneBook(private val context: Context) : PhoneBook {
    private val telephony get() = context.getSystemService(TelephonyManager::class.java)

    override val allowed get() = context.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
    override val whatsApp get() = context.packageManager.getLaunchIntentForPackage(WHATSAPP) != null

    override suspend fun entries(): List<PhoneEntry> = withContext(Dispatchers.IO) {
        val columns = arrayOf(Phone.DISPLAY_NAME, Phone.NUMBER, Phone.NORMALIZED_NUMBER, Phone.CONTACT_ID, Phone.TYPE, Phone.IS_SUPER_PRIMARY)
        val found = ArrayList<PhoneEntry>()
        context.contentResolver.query(Phone.CONTENT_URI, columns, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val name = c.getString(0) ?: continue
                val normalized = c.getString(2)
                val number = c.getString(1) ?: normalized ?: continue
                val type = c.getInt(4)
                found += PhoneEntry(c.getLong(3), name, number, normalized,
                    mobile = type == Phone.TYPE_MOBILE || type == Phone.TYPE_WORK_MOBILE, default = c.getInt(5) != 0)
            }
        }
        found
    }

    override fun emergency(number: String) = try {
        telephony.isEmergencyNumber(number)
    } catch (_: IllegalStateException) {
        false // no phone service. Short numbers never get here.
    } catch (_: UnsupportedOperationException) {
        false
    }

    /** A local number needs its country. While roaming the SIM and the network disagree, so nothing is assumed. */
    override fun international(number: String): String? {
        val country = if (number.startsWith("+")) "" else
            listOf(telephony.simCountryIso, telephony.networkCountryIso).filterNot { it.isNullOrBlank() }
                .map { it.uppercase(java.util.Locale.ROOT) }.distinct().singleOrNull() ?: return null
        return PhoneNumberUtils.formatNumberToE164(number, country)
    }

    companion object { const val WHATSAPP = "com.whatsapp" }
}
