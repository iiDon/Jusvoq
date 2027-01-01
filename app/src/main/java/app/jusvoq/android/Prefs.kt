package app.jusvoq.android

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.core.content.edit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private const val PREVIEW = ":preview"

/** Settings. The API key is encrypted with a key that never leaves the Android Keystore. */
class Prefs(context: Context) {
    private val p = context.applicationContext.getSharedPreferences("jusvoq", Context.MODE_PRIVATE)

    init {
        // Once: a built-in profile that still has the old default models gets the new ones.
        if (!p.getBoolean("geminiDefaults", false)) p.edit {
            oldDefaults(p.getString("model", null), p.getString("planner", null), provider, activeProfile, customProfiles())
                .forEach { remove(it) }
            putBoolean("geminiDefaults", true)
        }
    }

    /** One per process, so a token is never refreshed twice at the same time. */
    internal val chatGpt: ChatGptSession get() = synchronized(Prefs) {
        shared ?: ChatGptSession(planVault(), okhttp3.OkHttpClient(),
            CoroutineScope(SupervisorJob() + Dispatchers.IO)).also { shared = it }
    }

    /** One encrypted value, so a new access token is never stored without its new refresh token. */
    @android.annotation.SuppressLint("UseKtx") // The KTX edit drops commit's result, and a failed save must be noticed.
    private fun planVault() = object : PlanVault {
        override var record: String?
            get() = p.getString("chatgpt", null)?.let { runCatching { decrypt(it) }.getOrNull() }
            set(v) {
                val edit = p.edit()
                if (v == null) edit.remove("chatgpt") else edit.putString("chatgpt", encrypt(v))
                // Wait for the disk: OpenAI has already cancelled the previous refresh token.
                check(edit.commit()) { "Not saved" }
            }
        override var models: String?
            get() = p.getString("chatgptModels", null)
            set(v) = p.edit { putString("chatgptModels", v) }
        override val hostId: String
            get() = p.getString("chatgptHost", null) ?: "urn:uuid:${java.util.UUID.randomUUID()}".also { id ->
                check(p.edit().putString("chatgptHost", id).commit()) { "Not saved" }
            }
    }

    /** The "You're using your ChatGPT plan" message was shown. */
    var planWelcomed: Boolean
        get() = p.getBoolean("chatgptWelcomed", false)
        set(v) = p.edit { putBoolean("chatgptWelcomed", v) }

    // One value prevents mixed modes even when the process is killed during a save.
    private val sessionMode get() = p.getString("sessionMode", null)
    val preview get() = sessionMode == PREVIEW
    val restrictedPackage: String? get() = sessionMode?.takeUnless { it == PREVIEW }

    fun setSessionMode(preview: Boolean, restrictedPackage: String?) {
        require(!preview || restrictedPackage == null)
        p.edit { putString("sessionMode", if (preview) PREVIEW else restrictedPackage) }
    }

    var apiKey: String
        get() = p.getString("key", null)?.let { runCatching { decrypt(it) }.getOrNull() }.orEmpty()
        set(v) = p.edit { if (v.isBlank()) remove("key") else putString("key", encrypt(v.trim())) }
    var model: String
        get() = p.getString("model", null) ?: DEFAULT_MODEL
        set(v) = p.edit { putString("model", v.trim().ifEmpty { DEFAULT_MODEL }) }
    var plannerModel: String
        get() = p.getString("planner", null) ?: DEFAULT_PLANNER
        set(v) = p.edit { putString("planner", v.trim().ifEmpty { DEFAULT_PLANNER }) }
    var fastModel: String
        get() = p.getString("fast", null) ?: DEFAULT_FAST
        set(v) = p.edit { putString("fast", v.trim().ifEmpty { DEFAULT_FAST }) }

    /** Explain and draw only, never act. */
    var guide: Boolean
        get() = p.getBoolean("guide", false)
        set(v) = p.edit { putBoolean("guide", v) }
    var deepThinking: Boolean
        get() = p.getBoolean("deep", false)
        set(v) = p.edit { putBoolean("deep", v) }
    /** The agent's words are shown, not played. */
    var quiet: Boolean
        get() = p.getBoolean("quiet", true)
        set(v) = p.edit { putBoolean("quiet", v) }

    /** Work with the planner model instead of the live one. Needs a paid key: the free limit is a few requests a day. */
    var textMode: Boolean
        get() = p.getBoolean("text", false)
        set(v) = p.edit { putBoolean("text", v) }
    /** Who plans long tasks during a Gemini Live call. */
    var longTasks: LongTasks
        get() = LongTasks.from(p.getString("longTasks", null))
        set(v) = p.edit { putString("longTasks", v.saved) }
    var longTaskModel: String
        get() = p.getString("longTaskModel", null) ?: ProviderPreset.ChatGPT.planner
        set(v) = p.edit { putString("longTaskModel", v.trim().ifEmpty { ProviderPreset.ChatGPT.planner }) }

    /** Preview and one-app sessions never delegate, so they never reach OpenAI this way. */
    internal val longTasksOnChatGpt get() = !preview && restrictedPackage == null && Profile.current(this).longTasksOnChatGpt
    /** Lets a chat on the ChatGPT plan look things up with OpenAI's web search. */
    var webSearch: Boolean
        get() = p.getBoolean("webSearch", true)
        set(v) = p.edit { putBoolean("webSearch", v) }
    var speaker: Boolean
        get() = p.getBoolean("speaker", true)
        set(v) = p.edit { putBoolean("speaker", v) }
    var confirmRisky: Boolean
        get() = p.getBoolean("confirm", true)
        set(v) = p.edit { putBoolean("confirm", v) }
    var autoAllowNotifications: Boolean
        get() = p.getBoolean("autoAllowNotifications", false)
        set(v) = p.edit { putBoolean("autoAllowNotifications", v) }

    var english: Boolean
        get() = p.getBoolean("english", java.util.Locale.getDefault().language != "ar")
        set(v) = p.edit { putBoolean("english", v) }
    /** The phone's voice and speed for replies, kept for each app language. */
    internal var replyVoice: ReplyVoice
        get() = ReplyVoice.saved(english) { p.getString(it, null) }
        set(v) = p.edit { v.save(english) { key, value -> putString(key, value) } }
    var remember: Boolean
        get() = p.getBoolean("remember", false)
        set(v) = p.edit { putBoolean("remember", v) }
    /** Keep how the user's own tasks were done and repeat them without a model. */
    var rememberWays: Boolean
        get() = p.getBoolean("rememberWays", false)
        set(v) = p.edit { putBoolean("rememberWays", v) }
    /** [WaysHint] was shown once. */
    var rememberWaysHinted: Boolean
        get() = p.getBoolean("rememberWaysHinted", false)
        set(v) = p.edit { putBoolean("rememberWaysHinted", v) }
    var vision: Boolean
        get() = p.getBoolean("vision", true)
        set(v) = p.edit { putBoolean("vision", v) }
    var drawing: Boolean
        get() = p.getBoolean("drawing", true)
        set(v) = p.edit { putBoolean("drawing", v) }
    var silent: Boolean
        get() = p.getBoolean("silent", false)
        set(v) = p.edit { putBoolean("silent", v) }
    var provider: String
        get() = p.getString("provider", null) ?: "gemini"
        set(v) = p.edit { putString("provider", v) }
    var endpoint: String
        get() = p.getString("endpoint.$provider", null) ?: defaultEndpoint(provider)
        set(v) = p.edit { putString("endpoint.$provider", v.trim().trimEnd('/')) }
    var providerKey: String
        get() = keyFor(provider, endpoint)
        set(v) = setKeyFor(provider, endpoint, v)

    private fun keySlot(type: String, url: String) =
        if (type == "gemini") "key" else "credential.$type.${url.trim().trimEnd('/')}"

    fun keyFor(type: String, url: String): String =
        p.getString(keySlot(type, url), null)?.let { runCatching { decrypt(it) }.getOrNull() }.orEmpty()

    fun setKeyFor(type: String, url: String, key: String) {
        val slot = keySlot(type, url)
        p.edit { if (key.isBlank()) remove(slot) else putString(slot, encrypt(key.trim())) }
    }

    var activeProfile: String
        get() = p.getString("activeProfile", null) ?: "everyday"
        set(v) = p.edit { putString("activeProfile", v) }

    fun customProfiles() = runCatching {
        val profiles = org.json.JSONArray(p.getString("profiles", "[]"))
        List(profiles.length()) { Profile.fromJson(profiles.getJSONObject(it)) }
    }.getOrDefault(emptyList())

    fun saveProfiles(profiles: List<Profile>) {
        val json = org.json.JSONArray()
        profiles.forEach { json.put(it.toJson()) }
        p.edit { putString("profiles", json.toString()) }
    }

    private fun secret(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build()
            )
            generateKey()
        }
    }

    internal fun encrypt(s: String): String {
        val c = Cipher.getInstance(AES).apply { init(Cipher.ENCRYPT_MODE, secret()) }
        return Base64.encodeToString(c.iv + c.doFinal(s.toByteArray()), Base64.NO_WRAP)
    }

    internal fun decrypt(s: String): String {
        val b = Base64.decode(s, Base64.NO_WRAP)
        val c = Cipher.getInstance(AES).apply { init(Cipher.DECRYPT_MODE, secret(), GCMParameterSpec(128, b, 0, 12)) }
        return String(c.doFinal(b, 12, b.size - 12))
    }

    companion object {
        private var shared: ChatGptSession? = null

        fun defaultEndpoint(provider: String) = when (provider) {
            "openai", CHATGPT -> "https://api.openai.com/v1"
            "anthropic" -> "https://api.anthropic.com/v1"
            else -> ""
        }
        const val DEFAULT_MODEL = "gemini-live-1"
        internal const val OLD_MODEL = "gemini-4-live"
        const val DEFAULT_PLANNER = "gemini-helium"
        internal const val OLD_PLANNER = "gemini-3.8-flash"
        /** The saved settings that only repeat an old default. */
        internal fun oldDefaults(model: String?, planner: String?, provider: String, active: String, custom: List<Profile>) =
            if (custom.any { it.id == active }) emptyList() else listOfNotNull(
                "model".takeIf { model == OLD_MODEL },
                "planner".takeIf { planner == OLD_PLANNER && provider == "gemini" },
            )
        const val DEFAULT_FAST = "gemini-3.5-flash-lite"
        private const val ALIAS = "jusvoq-keystore"
        private const val AES = "AES/GCM/NoPadding"
    }
}
