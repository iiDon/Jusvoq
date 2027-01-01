package app.jusvoq.android

/**
 * Words the speech recognizer should expect, for `RecognizerIntent.EXTRA_BIASING_STRINGS`. The recognizer may send them over the
 * internet, so this is a fixed list from our own requests, and the names of well-known apps in [AppNames] that are installed. Never a
 * contact, another app, or anything from the screen or the conversation. Android's documentation gives no limit for the number or the
 * length, so the list is short and the most useful words come first.
 */
internal object SpeechHints {
    const val MOST = 130

    val ARABIC = words("""
        وقف|طف الواي فاي|شغل الواي فاي|افتح|شغل|طف|طفي|اقفل|سكر|الواي فاي|البلوتوث|كم الساعة|خلاص وقف|ارجع|إعدادات الواي فاي|افتح الإعدادات
        خل الجوال على الوضع الليلي|حط الجوال على الصامت|الوضع الليلي|الوضع الداكن|وضع الطيران|عدم الإزعاج|توفير الطاقة|بيانات الجوال|تدوير الشاشة|راحة العين
        طف الموقع|شغل الموقع|الكشاف|شغل الكشاف|طف الكشاف|هزاز|صامت|السطوع|ارفع السطوع|نزل السطوع|ارفع الصوت|قصر الصوت|نزل الصوت|وطي الصوت|اكتم الصوت|الصوت على النص
        وقف الأغنية|شغل الموسيقى|الأغنية اللي بعدها|الأغنية اللي قبلها|الإشعارات|الشاشة الرئيسية|انزل تحت|اطلع فوق|ارجع ورا
        حط مؤقت|عشر دقايق|نص ساعة|ربع ساعة|حط منبه|صحني الساعة|إلا ربع|ونص|الصبح|كم البطارية|كم التاريخ|اتصل على|افتح محادثة|في الواتساب|ابحث في اليوتيوب عن|ودني
        ممكن تفتح لي|ابيك تشغل|يا ليت تطفي|الله يعافيك|لو سمحت|مرة ثانية""")
    val ENGLISH = words("""
        stop|open|turn on|turn off|Wi-Fi|Bluetooth|turn off Wi-Fi|what time is it|go back|go home|open settings|Wi-Fi settings|Bluetooth settings
        dark mode|airplane mode|do not disturb|battery saver|mobile data|auto-rotate|night light|location|flashlight|turn on the flashlight|vibrate|silent mode
        brightness|turn up the volume|turn down the volume|mute the sound|volume fifty percent|pause the music|next song|previous song|notifications|recent apps|scroll down|scroll up
        set a timer for|ten minutes|half an hour|set an alarm for|wake me up at|battery level|call|WhatsApp chat with|search YouTube for|navigate to|could you|please|again""")

    private fun words(list: String) = list.trimIndent().split('|', '\n').map { it.trim() }.filter { it.isNotEmpty() }

    /** [apps] is not used in a private session: which apps are installed is nobody's business there. */
    fun of(english: Boolean, apps: AppNames, private: Boolean): ArrayList<String> {
        val fixed = if (english) ENGLISH else ARABIC
        return ArrayList((fixed + if (private) emptyList() else apps.spoken(english)).distinct().take(MOST))
    }
}
